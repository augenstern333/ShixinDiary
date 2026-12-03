"""Compare window aggregation and rejection on a frozen set of long diaries."""

import argparse
from collections import Counter
import hashlib
import json
from pathlib import Path
import sys

from run import FIXED_THRESHOLDS, HERE, REPO, read_tsv


def confidence_slack(scores, neutral_index, config):
    values, indices = scores.topk(2)
    highest, runner_up = values.tolist()
    best = int(indices[0])
    key = "min_no_clear_score" if best == neutral_index else "min_emotion_score"
    return best, min(highest - config[key], highest - runner_up - config["min_margin"])


def window_candidates(windows, original, neutral_index, config):
    base_weights = (1 - windows[:, neutral_index]).square().clamp_min(0.01)
    base_weights /= base_weights.sum()

    top = windows.topk(2, dim=1).values
    weights = base_weights * (0.25 + 0.75 * (top[:, 0] - top[:, 1]))
    reweighted = (windows * (weights / weights.sum())[:, None]).sum(0)

    # Jensen–Shannon divergence, normalized to the entropy of a uniform class distribution.
    # Penalize conflicting evidence without changing the top class for this variant.
    mean = (windows * base_weights[:, None]).sum(0)
    log_ratio = windows.clamp_min(1e-12).log() - mean.clamp_min(1e-12).log()
    divergence = ((windows * log_ratio).sum(1) * base_weights).sum()
    max_entropy = windows.new_tensor(windows.shape[1]).log()
    disagreement = max(0.0, (divergence / max_entropy).item())

    best, slack = confidence_slack(original, neutral_index, config)
    return {
        "baseline": (best, slack),
        "margin_weighted": confidence_slack(reweighted, neutral_index, config),
        "disagreement_ranked": (best, slack - disagreement),
    }, disagreement


def evaluate_candidates(rows, candidates, baseline_accepted, labels, uncertain, summarize):
    results = {}
    for name, ratings in candidates.items():
        rank = sorted(range(len(rows)), key=lambda i: (-ratings[i][1], i))
        matched = set(rank[:baseline_accepted])
        fixed = {i for i, (_, slack) in enumerate(ratings) if slack >= 0}
        for mode, accepted in (("fixed_threshold", fixed), ("matched_accept_count", matched)):
            predicted = [labels[label] if i in accepted else uncertain
                         for i, (label, _) in enumerate(ratings)]
            report = summarize(rows, predicted, lambda prediction, _: (prediction, 0), {}, labels)
            report["accepted"] = len(accepted)
            report["accepted_errors"] = sum(predicted[i] != rows[i][1] for i in accepted)
            report["predictions"] = predicted
            results.setdefault(name, {})[mode] = report
    return results


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--package", type=Path, required=True, help="Extracted emotion_diary_v1 release")
    parser.add_argument("--checkpoint", type=Path, help="Defaults to release/model in the package")
    parser.add_argument("--out", type=Path, required=True, help="Output JSON report")
    args = parser.parse_args()

    sys.path[:0] = [str(args.package.resolve()), str(REPO)]
    from backend.audit_emotion_thresholds import challenge_report
    from emotion import LABELS, NO_CLEAR, UNCERTAIN, EmotionPredictor, decode, score_texts
    import torch

    torch.set_num_threads(4)
    checkpoint = args.checkpoint or args.package / "release" / "model"
    predictor = EmotionPredictor(checkpoint, "cpu")
    config = dict(predictor.config, **FIXED_THRESHOLDS)
    labels = [*LABELS, UNCERTAIN]
    neutral_index = LABELS.index(NO_CLEAR)
    data_path = HERE / "window-conflicts.tsv"
    rows = read_tsv(data_path)
    if {label for _, label, _ in rows} != set(labels):
        raise ValueError("The test must cover all model outcomes")

    candidates = {}
    checks = []
    window_batches = []

    def capture_windows(_module, _inputs, output):
        window_batches.append(output.logits.detach().float().softmax(dim=-1).cpu())

    hook = predictor.model.register_forward_hook(capture_windows)
    try:
        for index, (kind, expected, body) in enumerate(rows, 1):
            window_batches.clear()
            original = score_texts(predictor.model, predictor.tokenizer, [body], config)[0]
            windows = torch.cat(window_batches)
            if len(windows) < 2:
                raise ValueError(f"Row {index} must produce more than one window")
            variants, disagreement = window_candidates(windows, original, neutral_index, config)
            for name, outcome in variants.items():
                candidates.setdefault(name, []).append(outcome)
            label, _ = decode(original, config)
            best, slack = variants["baseline"]
            if label != (LABELS[best] if slack >= 0 else UNCERTAIN):
                raise ValueError("Baseline decision differs from the release decoder")
            checks.append({"row": index, "kind": kind, "expected": expected, "windows": len(windows),
                           "disagreement": disagreement, "baseline": label})
    finally:
        hook.remove()

    accepted = sum(check["baseline"] != UNCERTAIN for check in checks)
    results = evaluate_candidates(rows, candidates, accepted, labels, UNCERTAIN, challenge_report)
    report = {
        "checkpoint": str(checkpoint),
        "test_sha256": hashlib.sha256(data_path.read_bytes()).hexdigest(),
        "config": config,
        "window_counts": dict(Counter(check["windows"] for check in checks)),
        "results": results,
        "rows": checks,
    }
    args.out.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    for name, modes in results.items():
        for mode, result in modes.items():
            print(f"{name} {mode}: accepted={result['accepted']}/{len(rows)} "
                  f"errors={result['accepted_errors']} accuracy={result['accuracy']:.2%} "
                  f"macro_f1={result['macro_f1']:.2%}")


if __name__ == "__main__":
    main()
