"""Calibrate a frozen checkpoint's rejection rankings and evaluate on held-out diaries."""

import argparse
from collections import Counter
import hashlib
import json
import math
from pathlib import Path
import sys

from compare_pairs import score_pairs
from compare_windows import confidence_slack
from run import FIXED_THRESHOLDS, HERE, REPO, read_tsv


METHODS = ("baseline", "top_score", "margin", "low_entropy")


def candidate_scores(vectors, neutral_index, config):
    ratings = {name: [] for name in METHODS}
    choices = []
    for vector in vectors:
        index, slack = confidence_slack(vector, neutral_index, config)
        best, runner_up = vector.topk(2).values.tolist()
        entropy = -(vector * vector.clamp_min(1e-12).log()).sum().item() / math.log(len(vector))
        choices.append(index)
        for name, score in zip(METHODS, (slack, best, best - runner_up, 1 - entropy), strict=True):
            ratings[name].append(score)
    return choices, ratings


def top_indices(scores, count):
    return set(sorted(range(len(scores)), key=lambda i: (-scores[i], i))[:count])


def cutoff_at_count(scores, count):
    ordered = sorted(scores, reverse=True)
    if not count:
        return math.nextafter(ordered[0], math.inf)
    if count == len(ordered):
        return ordered[-1]
    return (ordered[count - 1] + ordered[count]) / 2


def predictions(labels, choices, accepted, uncertain):
    return [labels[choice] if i in accepted else uncertain for i, choice in enumerate(choices)]


def summarize(rows, predicted, uncertain):
    def row_counts(expected, result):
        accepted = result != uncertain
        return Counter(samples=1, accepted=accepted, correct=result == expected,
                       accepted_errors=accepted and result != expected,
                       correct_rejections=result == expected == uncertain,
                       rejected_known=not accepted and expected != uncertain)

    totals = Counter()
    by_kind = {}
    for (kind, expected, _), result in zip(rows, predicted, strict=True):
        counts = row_counts(expected, result)
        totals.update(counts)
        by_kind.setdefault(kind, Counter()).update(counts)
    return dict(totals, by_kind=by_kind, predictions=predicted)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--package", type=Path, required=True, help="Extracted model release")
    parser.add_argument("--checkpoint", type=Path, required=True, help="Frozen model directory")
    parser.add_argument("--out", type=Path, required=True, help="Output JSON file")
    args = parser.parse_args()

    sys.path[:0] = [str(args.package.resolve()), str(REPO)]
    from emotion import LABELS, NO_CLEAR, UNCERTAIN, EmotionPredictor, decode, score_texts
    from train import read_scenarios
    import torch

    calibration_path = HERE / "rejection-calibration.tsv"
    test_path = HERE / "rejection-frozen-test.tsv"
    pairs_path = HERE / "paired-frozen-test.tsv"
    rows_by_split = {"calibration": read_tsv(calibration_path), "heldout": read_tsv(test_path)}
    pairs = read_tsv(pairs_path)
    texts = [row[2] for rows in rows_by_split.values() for row in rows]
    pair_texts = {text for _, _, positive, negative in pairs for text in (positive, negative)}
    source = read_scenarios(args.package / "scenarios.txt")
    seen_texts = {row["text"] for rows in source.values() for row in rows}
    seen_texts.update(row[-1] for row in read_tsv(HERE / "training-additions.tsv"))
    seen_texts.update(text for row in read_tsv(HERE / "paired-training.tsv") for text in row[2:])
    if len(texts) != len(set(texts)) or set(texts) & (pair_texts | seen_texts):
        raise ValueError("Evaluation datasets contain duplicate text")
    if any(label not in (*LABELS, UNCERTAIN) for rows in rows_by_split.values() for _, label, _ in rows):
        raise ValueError("Unknown evaluation label")

    torch.set_num_threads(4)
    model = EmotionPredictor(args.checkpoint, "cpu")
    config = dict(model.config, **FIXED_THRESHOLDS)
    neutral_index = LABELS.index(NO_CLEAR)

    def infer(texts):
        vectors = score_texts(model.model, model.tokenizer, texts, config)
        choices, ratings = candidate_scores(vectors, neutral_index, config)
        baseline = [decode(vector, config)[0] for vector in vectors]
        if baseline != predict_at_cutoff(choices, ratings["baseline"], 0):
            raise ValueError("Baseline ranking does not agree with the original decoder")
        return choices, ratings, baseline

    def predict_at_cutoff(choices, scores, cutoff):
        accepted = {i for i, score in enumerate(scores) if score >= cutoff}
        return predictions(LABELS, choices, accepted, UNCERTAIN)

    calibration = rows_by_split["calibration"]
    dev_choices, dev_ratings, dev_baseline = infer([row[2] for row in calibration])
    dev_count = sum(label != UNCERTAIN for label in dev_baseline)
    cutoffs = {"baseline": 0}
    dev_reports = {"baseline": summarize(calibration, dev_baseline, UNCERTAIN)}
    for method in METHODS[1:]:
        scores = dev_ratings[method]
        cutoff = cutoff_at_count(scores, dev_count)
        cutoffs[method] = cutoff
        candidate = predict_at_cutoff(dev_choices, scores, cutoff)
        dev_reports[method] = summarize(calibration, candidate, UNCERTAIN)
    comparable = [name for name in METHODS if dev_reports[name]["accepted"] == dev_count]
    selected = min(comparable, key=lambda name: dev_reports[name]["accepted_errors"])

    heldout = rows_by_split["heldout"]
    held_choices, held_ratings, held_baseline = infer([row[2] for row in heldout])
    held_count = sum(label != UNCERTAIN for label in held_baseline)
    held_reports = {}
    for name in METHODS:
        scores = held_ratings[name]
        held_reports[name] = {
            "calibrated_cutoff": summarize(
                heldout, predict_at_cutoff(held_choices, scores, cutoffs[name]), UNCERTAIN
            ),
            "matched_coverage": summarize(
                heldout, predictions(LABELS, held_choices, top_indices(scores, held_count), UNCERTAIN), UNCERTAIN
            ),
        }
    pair_inputs = [text for _, _, positive, negative in pairs for text in (positive, negative)]
    pair_choices, pair_ratings, _ = infer(pair_inputs)
    paired = {
        name: score_pairs(
            pairs,
            lambda _, name=name: predict_at_cutoff(pair_choices, pair_ratings[name], cutoffs[name]),
            NO_CLEAR, UNCERTAIN,
        )
        for name in METHODS
    }

    report = {
        "checkpoint": str(args.checkpoint),
        "config": config,
        "data_sha256": {path.name: hashlib.sha256(path.read_bytes()).hexdigest()
                        for path in (calibration_path, test_path, pairs_path)},
        "selected": selected,
        "cutoffs": cutoffs,
        "calibration": dev_reports,
        "heldout": held_reports,
        "heldout_rows": [
            {"kind": kind, "expected": expected, "top_label": LABELS[held_choices[i]],
             "baseline": held_baseline[i], "top_score": held_ratings["top_score"][i],
             "margin": held_ratings["margin"][i]}
            for i, (kind, expected, _) in enumerate(heldout)
        ],
        "pair_regression": paired,
    }
    args.out.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"Selected using calibration only: {selected}")
    for name in METHODS:
        for split, result in (("calibration", dev_reports[name]), *held_reports[name].items()):
            print(f"{name} {split}: accepted={result['accepted']}/{result['samples']} "
                  f"accepted_errors={result['accepted_errors']} correct={result['correct']} "
                  f"correct_rejections={result['correct_rejections']} rejected_known={result['rejected_known']}")
        print(f"{name} paired: {paired[name]['totals']['both_correct']}/{len(pairs)}")


if __name__ == "__main__":
    main()
