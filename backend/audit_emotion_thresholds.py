"""Offline comparison of MacBERT thresholds; leaves model files and API untouched."""
import argparse
from collections import Counter
import csv
from itertools import product
import json
from pathlib import Path
import sys

FIXTURES = Path(__file__).resolve().parents[1] / "app" / "src" / "test" / "resources"
BASELINE = (0.30, 0.45)


def samples(name):
    with (FIXTURES / name).open(encoding="utf-8") as fixture:
        rows = (line for line in fixture if line.strip() and not line.startswith("#"))
        return [(kind, set(labels.split("|")) - {"-"}, text)
                for kind, _, labels, text in csv.reader(rows, delimiter="\t")]


def evaluate(rows, vectors, decode, config, thresholds):
    settings = dict(config, min_emotion_score=thresholds[0], min_margin=thresholds[1])
    totals, categories = Counter(), {}
    mistaken_expectation = 0
    for (kind, expected, _), scores in zip(rows, vectors):
        label, _ = decode(scores, settings)
        outcome = "uncertain" if label == "uncertain" else "correct" if label in expected else "wrong"
        totals[outcome] += 1
        categories.setdefault(kind, Counter())[outcome] += 1
        if label == "anticipation" and "anticipation" not in expected and "joy" in expected:
            mistaken_expectation += 1
    return totals, categories, mistaken_expectation


def show(split, settings, report, details=False):
    totals, categories, mistaken_expectation = report
    accepted = totals["correct"] + totals["wrong"]
    coverage = accepted / totals.total()
    print(f"{split} minimum={settings[0]:.0%} margin={settings[1]:.0%} "
          f"correct={totals['correct']} wrong={totals['wrong']} uncertain={totals['uncertain']} "
          f"coverage={coverage:.1%} joy_to_anticipation={mistaken_expectation}")
    if details:
        for kind, counts in categories.items():
            print(f"  {kind}: correct={counts['correct']} wrong={counts['wrong']} "
                  f"uncertain={counts['uncertain']}")


def challenge_report(rows, vectors, decode, config, labels):
    outcomes = Counter()
    slices = {}
    for (kind, expected, _), scores in zip(rows, vectors, strict=True):
        predicted, _ = decode(scores, config)
        outcomes[expected, predicted] += 1
        counts = slices.setdefault(kind, Counter())
        counts["samples"] += 1
        counts["correct"] += predicted == expected
        counts["uncertain"] += predicted == "uncertain"
    per_label = {}
    for label in labels:
        true_positive = outcomes[label, label]
        support = sum(outcomes[label, predicted] for predicted in labels)
        predicted = sum(outcomes[expected, label] for expected in labels)
        per_label[label] = {
            "support": support,
            "precision": true_positive / predicted if predicted else 0,
            "recall": true_positive / support if support else 0,
            "f1": 2 * true_positive / (support + predicted) if support + predicted else 0,
        }
    accepted = sum(count for (_, predicted), count in outcomes.items() if predicted != "uncertain")
    correct_accepted = sum(outcomes[label, label] for label in labels if label != "uncertain")
    return {
        "samples": len(rows),
        "macro_f1": sum(metric["f1"] for metric in per_label.values()) / len(labels),
        "accuracy": sum(outcomes[label, label] for label in labels) / len(rows),
        "coverage": accepted / len(rows),
        "accepted_accuracy": correct_accepted / accepted if accepted else None,
        "per_label": per_label,
        "by_kind": slices,
        "confusions": [
            {"expected": expected, "predicted": predicted, "count": count}
            for (expected, predicted), count in outcomes.most_common()
            if expected != predicted
        ],
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("model_package", type=Path, help="Extracted model package containing emotion.py")
    parser.add_argument("--checkpoint", type=Path, help="Defaults to release/model or checkpoint in the package")
    parser.add_argument("--challenge-json", type=Path, help="Write the single-label challenge report to this file")
    args = parser.parse_args()
    sys.path.insert(0, str(args.model_package.resolve()))
    from emotion import LABELS, UNCERTAIN, EmotionPredictor, decode, score_texts
    import torch

    torch.set_num_threads(4)
    checkpoint = args.model_package / "release" / "model"
    if not checkpoint.is_dir():
        checkpoint = args.model_package / "checkpoint"
    model = EmotionPredictor(args.checkpoint or checkpoint, "cpu")
    dev = samples("emotion-dev.tsv")
    held = samples("emotion-holdout.tsv")
    vectors = score_texts(model.model, model.tokenizer, [row[2] for row in dev + held], model.config)
    comparisons = {}
    for pair in product((0.30, 0.45, 0.55), (0.45, 0.35, 0.30, 0.25, 0.20)):
        report = evaluate(dev, vectors[:len(dev)], decode, model.config, pair)
        comparisons[pair] = report
        show("development", pair, report)
    baseline = comparisons[BASELINE][0]
    selected = max(
        (pair for pair, result in comparisons.items() if result[0]["wrong"] <= baseline["wrong"]),
        key=lambda pair: (comparisons[pair][0]["correct"], -comparisons[pair][0]["wrong"], pair == BASELINE)
    )
    print(f"Development candidate: minimum={selected[0]:.0%}, margin={selected[1]:.0%}")
    for pair in dict.fromkeys((BASELINE, selected)):
        show("holdout", pair, evaluate(held, vectors[len(dev):], decode, model.config, pair), details=True)

    if args.challenge_json:
        with (FIXTURES / "emotion-challenge.tsv").open(encoding="utf-8") as fixture:
            challenge = list(csv.reader((line for line in fixture if not line.startswith("#")), delimiter="\t"))
        labels = [*LABELS, UNCERTAIN]
        if {label for _, label, _ in challenge} != set(labels):
            raise ValueError("The challenge must include all model outcomes")
        scores = score_texts(model.model, model.tokenizer, [row[2] for row in challenge], model.config)
        report = challenge_report(challenge, scores, decode, model.config, labels)
        report["inference"] = model.config
        args.challenge_json.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
        print(f"challenge samples={report['samples']} macro_f1={report['macro_f1']:.1%} "
              f"accuracy={report['accuracy']:.1%} coverage={report['coverage']:.1%}")


if __name__ == "__main__":
    main()
