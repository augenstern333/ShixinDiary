"""Compare targeted contrast examples with equal-sized ordinary diary additions."""

import argparse
from collections import Counter
import hashlib
import json
from pathlib import Path
import sys
from tempfile import TemporaryDirectory

from run import FIXED_THRESHOLDS, HERE, REPO, read_tsv, train_checkpoint, write_augmented_scenarios


def score_pairs(pairs, predict, neutral, uncertain):
    texts = [text for _, _, positive, negative in pairs for text in (positive, negative)]
    predictions = iter(predict(texts))
    rows = []
    totals = Counter()
    by_kind = {}
    for kind, expected, _, _ in pairs:
        positive = next(predictions)
        negative = next(predictions)
        correct_positive = positive == expected
        correct_negative = negative == neutral
        counts = Counter(
            pairs=1,
            both_correct=correct_positive and correct_negative,
            emotion_correct=correct_positive,
            neutral_correct=correct_negative,
            neutral_wrong_emotion=negative not in (neutral, uncertain),
            neutral_rejected=negative == uncertain,
            emotion_rejected=positive == uncertain,
        )
        totals.update(counts)
        by_kind.setdefault(kind, Counter()).update(counts)
        rows.append({"kind": kind, "expected": expected, "emotion_prediction": positive,
                     "neutral_prediction": negative})
    return {"totals": totals, "by_kind": by_kind, "predictions": rows}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--package", type=Path, required=True, help="Extracted emotion_diary_v1 release")
    parser.add_argument("--base", type=Path, required=True, help="Unmodified MacBERT base checkpoint")
    parser.add_argument("--out", type=Path, required=True, help="Experiment output directory")
    parser.add_argument("--evaluate-existing", action="store_true",
                        help="Evaluate completed checkpoints in --out without retraining")
    args = parser.parse_args()
    package, base, output = (path.resolve() for path in (args.package, args.base, args.out))

    sys.path[:0] = [str(package), str(REPO)]
    from backend.audit_emotion_thresholds import FIXTURES, challenge_report
    from emotion import LABELS, NO_CLEAR, UNCERTAIN, EmotionPredictor, decode, score_texts
    from train import LONG_CONTEXT, read_scenarios
    import torch

    source = package / "scenarios.txt"
    splits = read_scenarios(source)
    original_texts = {row["text"] for rows in splits.values() for row in rows}
    holdout_paths = (FIXTURES / "emotion-challenge.tsv", HERE / "frozen-test.tsv",
                     HERE / "window-conflicts.tsv", FIXTURES / "emotion-dev.tsv",
                     FIXTURES / "emotion-holdout.tsv")
    heldout_texts = {row[-1] for path in holdout_paths for row in read_tsv(path)}
    pair_path = HERE / "paired-frozen-test.tsv"
    pairs = read_tsv(pair_path)
    pair_texts = {text for _, _, positive, negative in pairs for text in (positive, negative)}
    if len(pair_texts) != 2 * len(pairs) or pair_texts & (original_texts | heldout_texts):
        raise ValueError("Paired test contains duplicate or previously used text")
    known_emotions = set(LABELS) - {NO_CLEAR}
    if {kind for kind, _, _, _ in pairs} != {"attribution", "negation"} or any(
        label not in known_emotions for _, label, _, _ in pairs
    ):
        raise ValueError("Paired test must use the two target patterns and known emotion labels")
    heldout_texts |= pair_texts

    training_path = HERE / "paired-training.tsv"
    additions_path = HERE / "training-additions.tsv"
    common_additions = read_tsv(additions_path)
    training = read_tsv(training_path)
    if any(label not in known_emotions for _, label, _, _, _ in training):
        raise ValueError("Each training pair must contain one known emotion")
    additions = {"ordinary": [], "contrast": []}
    for kind, label, positive, paired_neutral, ordinary_neutral in training:
        additions["ordinary"].extend(((label, kind, positive), (NO_CLEAR, kind, ordinary_neutral)))
        additions["contrast"].extend(((label, kind, positive), (NO_CLEAR, kind, paired_neutral)))

    output.mkdir(parents=True, exist_ok=args.evaluate_existing)
    scenarios = {name: output / f"{name}-scenarios.txt" for name in ("common", *additions)}
    with TemporaryDirectory() as staging:
        common = Path(staging) / scenarios["common"].name
        write_augmented_scenarios(source, common, common_additions, original_texts, heldout_texts, LABELS)
        for name, rows in additions.items():
            path = Path(staging) / scenarios[name].name
            write_augmented_scenarios(common, path, rows, original_texts.copy(), heldout_texts, LABELS)
        for name, path in scenarios.items():
            generated = Path(staging) / path.name
            if args.evaluate_existing:
                if generated.read_bytes() != path.read_bytes():
                    raise ValueError(f"The {name} training scenarios changed")
                if not (output / name / "evaluation.json").is_file():
                    raise ValueError(f"The {name} training run did not finish")
            else:
                path.write_bytes(generated.read_bytes())

    train_labels = {}
    for name, path in scenarios.items():
        parsed = read_scenarios(path)
        if parsed["validation"] != splits["validation"] or parsed["test"] != splits["test"]:
            raise ValueError("The original validation or test split changed")
        train_labels[name] = Counter(row["label"] for row in parsed["train"])
    if train_labels["ordinary"] != train_labels["contrast"]:
        raise ValueError("The two training arms require the same label counts")

    if not args.evaluate_existing:
        for name, path in scenarios.items():
            train_checkpoint(package, base, path, output / name)

    torch.set_num_threads(4)
    labels = [*LABELS, UNCERTAIN]
    datasets = {
        "release_short": [("short", row["label"], row["text"]) for row in splits["test"]],
        "release_long": [("long", row["label"], LONG_CONTEXT + row["text"]) for row in splits["test"]],
        "challenge": read_tsv(FIXTURES / "emotion-challenge.tsv"),
        "frozen": read_tsv(HERE / "frozen-test.tsv"),
        "window_conflicts": read_tsv(HERE / "window-conflicts.tsv"),
    }
    report = {
        "fixed_thresholds": FIXED_THRESHOLDS,
        "data_sha256": {p.name: hashlib.sha256(p.read_bytes()).hexdigest()
                        for p in (source, additions_path, training_path, pair_path, *holdout_paths)},
        "train_label_counts_before_expansion": train_labels,
        "models": {},
    }
    for name in scenarios:
        predictor = EmotionPredictor(output / name / "model", "cpu")
        config = dict(predictor.config, **FIXED_THRESHOLDS)

        def predict(texts):
            scores = score_texts(predictor.model, predictor.tokenizer, texts, config)
            return [decode(vector, config)[0] for vector in scores]

        paired = score_pairs(pairs, predict, NO_CLEAR, UNCERTAIN)
        print(f"{name} paired: {dict(paired['totals'])}", flush=True)
        comparisons = {}
        for split, rows in datasets.items():
            scores = score_texts(predictor.model, predictor.tokenizer, [row[2] for row in rows], config)
            result = challenge_report(rows, scores, decode, config, labels)
            print(f"{name} {split}: Macro-F1={result['macro_f1']:.2%} "
                  f"accuracy={result['accuracy']:.2%} coverage={result['coverage']:.2%}", flush=True)
            comparisons[split] = result
        report["models"][name] = {"paired": paired, "regression": comparisons}
        del predictor
    (output / "pair-comparison.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n",
                                                 encoding="utf-8")


if __name__ == "__main__":
    main()
