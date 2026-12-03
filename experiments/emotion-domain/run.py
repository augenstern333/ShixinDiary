"""Train a matched MacBERT baseline and a variant with additional diary examples."""

import argparse
from collections import defaultdict
import csv
import hashlib
import json
from pathlib import Path
import subprocess
import sys


HERE = Path(__file__).resolve().parent
REPO = HERE.parents[1]
FIXED_THRESHOLDS = {
    "min_emotion_score": 0.30,
    "min_margin": 0.45,
    "min_no_clear_score": 0.45,
}


def read_tsv(path):
    with path.open(encoding="utf-8") as source:
        rows = (line for line in source if line.strip() and not line.startswith("#"))
        return list(csv.reader(rows, delimiter="\t", strict=True))


def write_augmented_scenarios(original_path, output_path, additions, original_texts, evaluation_texts, labels):
    grouped = defaultdict(list)
    for label, _, text in additions:
        if label not in labels or not text or text[0] in "[|>" or text != text.strip():
            raise ValueError(f"Invalid training addition for {label}")
        if text in original_texts or text in evaluation_texts:
            raise ValueError(f"Training addition overlaps an existing example for {label}")
        grouped[label].append(text)
        original_texts.add(text)
    original = original_path.read_text(encoding="utf-8-sig")
    appended = [f"[{label}]\n" + "\n".join(texts) for label, texts in grouped.items()]
    output_path.write_text(original.rstrip() + "\n\n" + "\n\n".join(appended) + "\n", encoding="utf-8")


def train_checkpoint(package, base, scenarios, output):
    command = [
        sys.executable, "-u", str(package / "train.py"),
        "--base", str(base), "--scenarios", str(scenarios),
        "--out", str(output), "--epochs", "8",
    ]
    with output.with_suffix(".log").open("w", encoding="utf-8") as log:
        with subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True,
                              encoding="utf-8", errors="replace") as process:
            for line in process.stdout:
                print(line, end="", flush=True)
                log.write(line)
                log.flush()
            if process.wait():
                raise subprocess.CalledProcessError(process.returncode, command)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--package", type=Path, required=True, help="Extracted emotion_diary_v1 release")
    parser.add_argument("--base", type=Path, required=True, help="Unmodified chinese-macbert-base checkpoint")
    parser.add_argument("--out", type=Path, required=True, help="New experiment output directory")
    args = parser.parse_args()
    package, base, output = (path.resolve() for path in (args.package, args.base, args.out))

    sys.path[:0] = [str(package), str(REPO)]
    import torch
    from backend.audit_emotion_thresholds import FIXTURES, challenge_report
    from emotion import EmotionPredictor, LABELS, UNCERTAIN, decode, score_texts
    from train import LONG_CONTEXT, read_scenarios

    original_path = package / "scenarios.txt"
    splits = read_scenarios(original_path)
    original_texts = {row["text"] for rows in splits.values() for row in rows}
    previous_evaluation_texts = {
        row[-1]
        for name in ("emotion-dev.tsv", "emotion-holdout.tsv", "emotion-challenge.tsv")
        for row in read_tsv(FIXTURES / name)
    }
    labels = [*LABELS, UNCERTAIN]
    challenge = read_tsv(FIXTURES / "emotion-challenge.tsv")
    frozen = read_tsv(HERE / "frozen-test.tsv")
    frozen_texts = {text for _, _, text in frozen}
    if len(frozen_texts) != len(frozen) or frozen_texts & (original_texts | previous_evaluation_texts):
        raise ValueError("Frozen test contains duplicate or previously used text")
    for rows in (challenge, frozen):
        if {label for _, label, _ in rows} != set(labels):
            raise ValueError("Each diary benchmark must include all model outcomes")

    additions = read_tsv(HERE / "training-additions.tsv")
    output.mkdir(parents=True, exist_ok=False)
    augmented_path = output / "augmented-scenarios.txt"
    write_augmented_scenarios(original_path, augmented_path, additions, original_texts,
                              previous_evaluation_texts | frozen_texts, LABELS)
    augmented = read_scenarios(augmented_path)
    for name in ("validation", "test"):
        if augmented[name] != splits[name]:
            raise ValueError(f"The experiment changed the original {name} split")

    train_checkpoint(package, base, original_path, output / "baseline")
    train_checkpoint(package, base, augmented_path, output / "augmented")

    torch.set_num_threads(4)
    datasets = {
        "release_short": [("short", row["label"], row["text"]) for row in splits["test"]],
        "release_long": [("long", row["label"], LONG_CONTEXT + row["text"]) for row in splits["test"]],
        "challenge": challenge,
        "frozen": frozen,
    }
    report = {
        "fixed_thresholds": FIXED_THRESHOLDS,
        "data_sha256": {
            path.name: hashlib.sha256(path.read_bytes()).hexdigest()
            for path in (original_path, augmented_path, HERE / "frozen-test.tsv",
                         HERE / "training-additions.tsv", FIXTURES / "emotion-challenge.tsv")
        },
        "train_rows_before_expansion": {"baseline": len(splits["train"]), "augmented": len(augmented["train"])},
        "models": {},
    }
    checkpoints = {
        "published": package / "release" / "model",
        "baseline": output / "baseline" / "model",
        "augmented": output / "augmented" / "model",
    }
    for name, checkpoint in checkpoints.items():
        model = EmotionPredictor(checkpoint, "cpu")
        config = dict(model.config, **FIXED_THRESHOLDS)
        results = {}
        for split, rows in datasets.items():
            vectors = score_texts(model.model, model.tokenizer, [row[2] for row in rows], config)
            result = challenge_report(rows, vectors, decode, config, labels)
            results[split] = result
            print(f"{name} {split}: Macro-F1={result['macro_f1']:.2%} "
                  f"accuracy={result['accuracy']:.2%} coverage={result['coverage']:.2%}", flush=True)
        report["models"][name] = results
        del model
    (output / "comparison.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n",
                                            encoding="utf-8")


if __name__ == "__main__":
    main()
