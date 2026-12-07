"""Calibrate appraisal evidence on validation data and compare it on a frozen diary set."""

import argparse
from dataclasses import asdict
import csv
import hashlib
from itertools import product
import json
import math
from pathlib import Path
import sys

from emotion_knowledge import EmotionKnowledge, GraphSettings, reweight


HERE = Path(__file__).resolve().parent
REPO = HERE.parents[2]
DISABLED = GraphSettings(0, 0, 0)


def tsv(path, keys):
    with path.open(encoding="utf-8") as source:
        reader = csv.reader((line for line in source if line.strip() and not line.startswith("#")), delimiter="\t")
        return [dict(zip(keys, row, strict=True)) for row in reader]


def model_rows(predictor, rows, use_bilingual, score_texts, decode):
    import torch

    scored = [None] * len(rows)
    for family, model in (("chinese", predictor.chinese), ("bilingual", predictor.bilingual)):
        indexes = [i for i, row in enumerate(rows) if use_bilingual(row["text"]) == (family == "bilingual")]
        if not indexes:
            continue
        vectors = score_texts(model.model, model.tokenizer, [rows[i]["text"] for i in indexes], model.config)
        for index, vector in zip(indexes, vectors, strict=True):
            scored[index] = dict(rows[index], family=family, scores=vector.tolist(), config=model.config,
                                 baseline=decode(vector, model.config)[0])
    return scored


def decisions(rows, profiles, labels, decode):
    import torch

    for row in rows:
        revised = reweight(row["scores"], labels, row["baseline"], row["evidence"], profiles[row["family"]])
        label = row["baseline"] if revised is row["scores"] else decode(torch.tensor(revised), row["config"])[0]
        yield label


def wrong_definite(rows, predictions):
    protected = {"uncertain", "no_clear_emotion"}
    return sum(row["label"] in protected and predicted not in protected
               for row, predicted in zip(rows, predictions, strict=True))


def summary(rows, predictions, metrics, all_labels):
    baseline = [row["baseline"] for row in rows]
    expected = [row["label"] for row in rows]
    before = metrics(expected, baseline, all_labels)
    after = metrics(expected, predictions, all_labels)
    improved = sum(old != answer == new for old, new, answer in zip(baseline, predictions, expected, strict=True))
    worsened = sum(old == answer != new for old, new, answer in zip(baseline, predictions, expected, strict=True))
    changed_correctness = improved + worsened
    p_value = (min(1.0, 2 * sum(math.comb(changed_correctness, i) for i in range(min(improved, worsened) + 1))
                   / 2 ** changed_correctness) if changed_correctness else 1.0)
    return {
        "samples": len(rows), "baseline": before, "with_knowledge": after,
        "improved": improved, "worsened": worsened, "mcnemar_exact_p": p_value,
        "wrong_definite_baseline": wrong_definite(rows, baseline),
        "wrong_definite_with_knowledge": wrong_definite(rows, predictions),
        "changes": [
            {"language": row.get("language"), "kind": row.get("kind"), "label": row["label"],
             "baseline": row["baseline"], "with_knowledge": predicted, "text": row["text"],
             "evidence": asdict(row["evidence"]) if row["evidence"] else None}
            for row, predicted in zip(rows, predictions, strict=True) if row["baseline"] != predicted
        ],
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--package", type=Path, required=True)
    parser.add_argument("--bilingual-model", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    args.out.mkdir(parents=True, exist_ok=False)
    sys.path.insert(0, str(args.package.resolve()))

    import torch
    from emotion import LABELS, UNCERTAIN, decode, score_texts, write_json
    from train import metrics, read_scenarios
    from serve_bilingual import BilingualDiaryPredictor, uses_bilingual_checkpoint

    torch.set_num_threads(4)
    frozen_path = HERE / "graph-frozen-test.tsv"
    graph_path = HERE / "emotion-graph.json"
    english_validation = HERE / "english-validation.tsv"
    scenarios = args.package / "scenarios.txt"
    zh = read_scenarios(scenarios)["validation"]
    en = tsv(english_validation, ("label", "text"))
    frozen = tsv(frozen_path, ("language", "label", "kind", "text"))
    reference = {
        "zh_challenge": tsv(REPO / "app" / "src" / "test" / "resources" / "emotion-challenge.tsv", ("kind", "label", "text")),
        "en_earlier_test": tsv(HERE / "english-test.tsv", ("label", "text")),
        "mixed_earlier_test": tsv(HERE / "mixed-test.tsv", ("label", "text")),
    }
    normalize = lambda text: " ".join(text.casefold().split())
    reserved = {normalize(row["text"]) for row in zh + en + [row for rows in reference.values() for row in rows]}
    held = {normalize(row["text"]) for row in frozen}
    if len(held) != len(frozen) or held & reserved:
        raise ValueError("Frozen examples appeared in a validation or prior test set")
    predictor = BilingualDiaryPredictor(args.package / "release" / "model", args.bilingual_model, "cpu")
    graph = EmotionKnowledge(graph_path, LABELS)
    labels = [*LABELS, UNCERTAIN]

    def prepare(rows):
        scored = model_rows(predictor, rows, uses_bilingual_checkpoint, score_texts, decode)
        return [dict(row, evidence=graph.evidence(row["text"])) for row in scored]

    validation = prepare(zh + en)
    profiles = {}
    diagnostics = {}
    for family in ("chinese", "bilingual"):
        rows = [row for row in validation if row["family"] == family]
        expected = [row["label"] for row in rows]
        baseline = [row["baseline"] for row in rows]
        limits = wrong_definite(rows, baseline)
        before = metrics(expected, baseline, labels)
        best_key = (before["accuracy"], before["macro_f1"], 0)
        best = DISABLED
        for weight, margin, support in product(
            (0.18, 0.28, 0.38, 0.48, 0.58), (0.15, 0.30, 0.50, 0.70, 0.85), (0.03, 0.07, 0.12, 0.18),
        ):
            candidate = GraphSettings(weight, margin, support)
            predicted = list(decisions(rows, {family: candidate}, LABELS, decode))
            if wrong_definite(rows, predicted) > limits:
                continue
            result = metrics(expected, predicted, labels)
            edits = sum(a != b for a, b in zip(baseline, predicted, strict=True))
            key = (result["accuracy"], result["macro_f1"], -edits)
            if result["accuracy"] > before["accuracy"] and key > best_key:
                best_key, best = key, candidate
        profiles[family] = best
        predicted = list(decisions(rows, profiles, LABELS, decode))
        diagnostics[family] = summary(rows, predicted, metrics, labels)
    write_json(args.out / "knowledge-profile.json", {family: asdict(profile) for family, profile in profiles.items()})
    print("calibration", json.dumps({family: asdict(profile) for family, profile in profiles.items()}), flush=True)

    report = {
        "data_sha256": {path.name: hashlib.sha256(path.read_bytes()).hexdigest()
                        for path in (frozen_path, graph_path, english_validation, scenarios)},
        "validation": diagnostics, "frozen_test": {}, "earlier_reference": {},
    }
    prepared = prepare(frozen)
    frozen_groups = {"all": prepared, **{
        lang: [row for row in prepared if row["language"] == lang] for lang in ("zh", "en", "mixed")
    }}
    frozen_groups["negation_and_reported"] = [
        row for row in prepared if row["kind"] in {"negation", "reported"}
    ]
    for name, rows in frozen_groups.items():
        predicted = list(decisions(rows, profiles, LABELS, decode))
        result = summary(rows, predicted, metrics, labels)
        report["frozen_test"][name] = result
        print("frozen", name, result["samples"], result["baseline"]["accuracy"], result["with_knowledge"]["accuracy"],
              result["improved"], result["worsened"], flush=True)
    for name, records in reference.items():
        rows = prepare(records)
        predicted = list(decisions(rows, profiles, LABELS, decode))
        report["earlier_reference"][name] = summary(rows, predicted, metrics, labels)
    write_json(args.out / "knowledge-evaluation.json", report)


if __name__ == "__main__":
    main()
