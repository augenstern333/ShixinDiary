"""Evaluate the deployed 16-label MacBERT model on fixed new and perturbed cases."""

import argparse
from collections import Counter
import csv
from dataclasses import dataclass, replace
import hashlib
import json
from pathlib import Path
import re
import sys
import unicodedata

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
SAMPLES = HERE / "robustness-generalization.tsv"
sys.path.insert(0, str(ROOT))

import torch
import transformers

from backend.macbert.emotion import (
    ABSTAIN_LABELS, NO_CLEAR, UNCERTAIN, EmotionPredictor, decode, score_texts, write_json,
)

LONG_CONTEXT = (
    "早上八点记下水表读数，把两张票据夹进活页本。"
    "十点在楼下取了挂号信，在收件栏填了门牌号码。"
    "中午的餐盒洗过后放在架子第二格。"
    "下午登记了纸张的规格，在表上写上日期。"
    "出门前把窗户关好，钥匙放回进门右手边的抽屉。"
    "路口今天有两班车，我搭了四点十分的那一班。"
    "回家后按标签把空盒分到三个袋子里，最后把清单放进文件夹。"
    "晚上七点，把收到的两张单据按时间先后排好。"
)


@dataclass(frozen=True)
class Case:
    id: str
    domain: str
    expected: str
    text: str


def read_rows(path):
    with path.open(encoding="utf-8-sig") as source:
        yield from csv.reader(
            (line for line in source if line.strip() and not line.startswith("#")), delimiter="\t"
        )


def normalize(text):
    return re.sub(r"\s+", "", unicodedata.normalize("NFKC", text)).casefold()


def check_samples(cases):
    if len({case.id for case in cases}) != len(cases):
        raise ValueError("Duplicate sample IDs")
    new_text = {normalize(case.text): case.id for case in cases}
    if len(new_text) != len(cases) or "" in new_text:
        raise ValueError("Duplicate or empty sample text")
    for domain in ("work", "community", "digital"):
        labels = Counter(case.expected for case in cases if case.domain == domain)
        if labels != Counter(ABSTAIN_LABELS):
            raise ValueError(f"{domain} must contain one sample per label")
    if any(case.expected not in ABSTAIN_LABELS for case in cases):
        raise ValueError("Unknown expected label")

    references = sorted(ROOT.glob("app/src/test/resources/emotion-*.tsv"))
    references += sorted(path for path in HERE.rglob("*.tsv") if path != SAMPLES)
    references += sorted(ROOT.glob("*/**/scenarios.txt"))
    for path in references:
        for row in read_rows(path):
            for cell in row:
                duplicate = new_text.get(normalize(cell))
                if duplicate:
                    raise ValueError(f"{duplicate} overlaps {path.relative_to(ROOT)}")
    return len(references)


def evaluate(model, cases, batch_size):
    texts = [case.text for case in cases]
    scores = score_texts(model.model, model.tokenizer, texts, model.config, batch_size=batch_size)
    tokens = model.tokenizer(texts, add_special_tokens=False, verbose=False)["input_ids"]
    results = []
    for case, vector, ids in zip(cases, scores, tokens, strict=True):
        predicted, confidence = decode(vector, model.config)
        results.append({
            "id": case.id, "domain": case.domain, "expected": case.expected,
            "predicted": predicted, "confidence": round(confidence, 6), "tokens": len(ids),
        })
    return results


def summarize(rows):
    counts = Counter((row["expected"], row["predicted"]) for row in rows)
    expected = Counter(row["expected"] for row in rows)
    predicted = Counter(row["predicted"] for row in rows)
    uncertain = predicted[UNCERTAIN]
    correct = sum(counts[label, label] for label in expected)
    accepted = len(rows) - uncertain
    correct_accepted = correct - counts[UNCERTAIN, UNCERTAIN]
    per_label = {
        label: {
            "support": expected[label],
            "correct": counts[label, label],
            "f1": 2 * counts[label, label] / (expected[label] + predicted[label]),
        }
        for label in ABSTAIN_LABELS if expected[label]
    }
    return {
        "samples": len(rows),
        "correct": correct,
        "accuracy": correct / len(rows),
        "macro_f1": sum(label["f1"] for label in per_label.values()) / len(per_label),
        "accepted": accepted,
        "coverage": accepted / len(rows),
        "accepted_accuracy": correct_accepted / accepted if accepted else None,
        "expected_rejects": expected[UNCERTAIN],
        "correct_rejects": counts[UNCERTAIN, UNCERTAIN],
        "false_rejects": uncertain - counts[UNCERTAIN, UNCERTAIN],
        "per_label": per_label,
        "confusions": [
            {"expected": gold, "predicted": label, "count": count}
            for (gold, label), count in counts.most_common() if gold != label
        ],
    }


def paired_summary(rows, baseline):
    pairs = [(baseline[row["id"]], row) for row in rows]
    correct_before = sum(base["predicted"] == base["expected"] for base, _ in pairs)
    changed = sum(base["predicted"] != row["predicted"] for base, row in pairs)
    lost = sum(base["predicted"] == row["expected"] != row["predicted"] for base, row in pairs)
    gained = sum(base["predicted"] != row["expected"] == row["predicted"] for base, row in pairs)
    return {
        **summarize(rows), "baseline_correct": correct_before,
        "changed": changed, "label_agreement": 1 - changed / len(rows),
        "correct_to_wrong": lost, "wrong_to_correct": gained,
        "token_range": [min(row["tokens"] for row in rows), max(row["tokens"] for row in rows)],
    }


def language_cases(filename, domain):
    return [
        Case(f"{domain}-{index:02}", domain, expected, text)
        for index, (expected, text) in enumerate(read_rows(HERE / "bilingual" / filename), 1)
    ]


def meaning_change_cases():
    for index, (kind, label, original, changed) in enumerate(read_rows(HERE / "paired-frozen-test.tsv"), 1):
        yield Case(f"P{index:02}-original", kind, label, original)
        yield Case(f"P{index:02}-changed", kind, NO_CLEAR, changed)


def summarize_meaning_changes(rows):
    results = {}
    for kind in sorted({row["domain"] for row in rows}):
        original = [row for row in rows if row["domain"] == kind and row["id"].endswith("-original")]
        changed = [row for row in rows if row["domain"] == kind and row["id"].endswith("-changed")]
        results[kind] = {
            "pairs": len(original),
            "original_correct": sum(row["predicted"] == row["expected"] for row in original),
            "changed_correct": sum(row["predicted"] == NO_CLEAR for row in changed),
            "both_correct": sum(
                base["predicted"] == base["expected"] and edit["predicted"] == NO_CLEAR
                for base, edit in zip(original, changed, strict=True)
            ),
            "retained_original_emotion": sum(
                edit["predicted"] == base["expected"] for base, edit in zip(original, changed, strict=True)
            ),
        }
    return results


def sha256(path):
    digest = hashlib.sha256()
    with path.open("rb") as source:
        for block in iter(lambda: source.read(1024 * 1024), b""):
            digest.update(block)
    return digest.hexdigest()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--model", type=Path, required=True, help="Directory containing the 16-label checkpoint")
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--device", choices=("cpu", "cuda"), default="cpu")
    parser.add_argument("--threads", type=int, default=4)
    args = parser.parse_args()
    torch.set_num_threads(args.threads)

    cases = [Case(id_, domain, label.strip(), text.strip()) for id_, domain, label, text in read_rows(SAMPLES)]
    checked_files = check_samples(cases)
    model = EmotionPredictor(args.model, args.device)
    if not model.config.get("learned_abstention"):
        parser.error("This evaluation requires a 16-label checkpoint with learned abstention")
    batch_size = 16
    clean = evaluate(model, cases, batch_size)
    baseline = {row["id"]: row for row in clean}
    domains = sorted({case.domain for case in cases})
    generalization = {
        domain: summarize([row for row in clean if row["domain"] == domain])
        for domain in domains
    }
    generalization["chinese_diary"] = summarize(
        [row for row in clean if row["domain"] in ("work", "community", "digital")]
    )
    print("Chinese samples complete", flush=True)

    # Restrict long-context variants to concrete emotions to keep the reference label meaningful.
    diary = [case for case in cases if case.domain in ("work", "community", "digital")
             and case.expected != UNCERTAIN]
    long_diary = [case for case in diary if case.domain == "digital" and case.expected != NO_CLEAR]
    variant_sets = {
        "formatting": [replace(case, text="　【日记】\n" + re.sub(r"([，。！？])", r"\1\n　", case.text))
                       for case in diary],
        "chat_noise": [replace(case, text=case.text + "……（手机随手记）📱📎") for case in diary],
        "emotion_at_start": [replace(case, text=case.text + "\n" + LONG_CONTEXT) for case in long_diary],
        "emotion_at_end": [replace(case, text=LONG_CONTEXT + "\n" + case.text) for case in long_diary],
    }
    variants = {}
    robustness = {}
    for name, inputs in variant_sets.items():
        rows = evaluate(model, inputs, batch_size)
        if name.startswith("emotion_at_") and min(row["tokens"] for row in rows) <= model.config["window_tokens"]:
            raise ValueError("Every long-context case must span more than one inference window")
        variants[name] = rows
        robustness[name] = paired_summary(rows, baseline)
        print(f"{name} complete", flush=True)

    language = {
        domain: evaluate(model, language_cases(filename, domain), batch_size)
        for filename, domain in (("english-test.tsv", "english"), ("mixed-test.tsv", "mixed"))
    }
    meaning_changes = evaluate(model, list(meaning_change_cases()), batch_size)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    write_json(args.output, {
        "environment": {"python": sys.version.split()[0], "torch": torch.__version__,
                        "transformers": transformers.__version__, "device": args.device,
                        "threads": args.threads, "batch_size": batch_size},
        "inference": model.config,
        "sha256": {"checkpoint": sha256(args.model / "model.safetensors"), "samples": sha256(SAMPLES)},
        "reference_files_checked_for_exact_overlap": checked_files,
        "generalization": generalization,
        "robustness": robustness,
        "meaning_changes": summarize_meaning_changes(meaning_changes),
        "language_boundary": {domain: summarize(rows) for domain, rows in language.items()},
        "predictions": {"clean": clean, **variants, **language, "meaning_changes": meaning_changes},
    })
    print(args.output)


if __name__ == "__main__":
    main()
