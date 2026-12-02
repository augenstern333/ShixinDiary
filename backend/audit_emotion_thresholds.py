"""Offline comparison of MacBERT thresholds; leaves model files and API untouched."""
import argparse
from collections import Counter
import csv
from itertools import product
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
    print(f"{split} minimum={settings[0]:.0%} margin={settings[1]:.0%} "
          f"correct={totals['correct']} wrong={totals['wrong']} uncertain={totals['uncertain']} "
          f"joy_to_anticipation={mistaken_expectation}")
    if details:
        for kind, counts in categories.items():
            print(f"  {kind}: correct={counts['correct']} wrong={counts['wrong']} "
                  f"uncertain={counts['uncertain']}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("model_package", type=Path, help="Extracted model package containing emotion.py")
    parser.add_argument("--checkpoint", type=Path, help="Defaults to checkpoint/ under the package")
    args = parser.parse_args()
    sys.path.insert(0, str(args.model_package.resolve()))
    from emotion import EmotionPredictor, decode, score_texts
    import torch

    torch.set_num_threads(4)
    model = EmotionPredictor(args.checkpoint or args.model_package / "checkpoint", "cpu")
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


if __name__ == "__main__":
    main()
