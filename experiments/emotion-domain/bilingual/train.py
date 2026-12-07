"""Fine-tune multilingual BERT against the diary model's existing label contract."""

import argparse
from collections import defaultdict
import csv
import hashlib
from itertools import product
import json
from pathlib import Path
import random
import sys


HERE = Path(__file__).resolve().parent
EXPERIMENT = HERE.parent
REPO = HERE.parents[2]
MODEL_VERSION = "emotion_diary_en_zh_v1"
SEED = 20261207
ENGLISH_FACTS = (
    "I put the grocery receipt in the inside pocket of my bag.",
    "The bus pulled in from the west entrance this morning.",
    "I set the parcel on the shelf below the telephone.",
    "I refilled my water bottle and put the glass in the sink.",
    "At noon I printed two copies of the form.",
    "Before leaving I put the keys back in the middle drawer.",
    "I checked the meter reading and wrote it on the back of the slip.",
    "I washed the board and hung the towel by the door.",
)


def read_rows(path, order):
    with path.open(encoding="utf-8") as source:
        reader = csv.reader((line for line in source if line.strip() and not line.startswith("#")), delimiter="\t")
        return [dict(zip(order, row, strict=True)) for row in reader]


def review_splits(groups, labels):
    used = {}
    for name, rows in groups.items():
        for row in rows:
            if row["label"] not in labels or not row["text"].strip():
                raise ValueError(f"Invalid example in {name}")
            text = " ".join(row["text"].casefold().split())
            if text in used:
                raise ValueError(f"Example overlap between {used[text]} and {name}")
            used[text] = name


def translate_rows(rows, path):
    import torch
    from transformers import AutoModelForSeq2SeqLM, MarianTokenizer

    tokenizer = MarianTokenizer.from_pretrained(path, local_files_only=True)
    model = AutoModelForSeq2SeqLM.from_pretrained(
        path, local_files_only=True, torch_dtype=torch.float16
    ).to("cuda").eval()
    output = []
    with torch.inference_mode():
        for start in range(0, len(rows), 24):
            group = rows[start:start + 24]
            prompt = tokenizer([row["text"] for row in group], return_tensors="pt", padding=True).to("cuda")
            tokens = model.generate(**prompt, max_new_tokens=128, num_beams=3)
            output.extend(
                {"text": text.strip(), "label": row["label"]}
                for row, text in zip(group, tokenizer.batch_decode(tokens, skip_special_tokens=True), strict=True)
            )
    return output


def filter_translations(rows, reserved):
    labels_by_text = defaultdict(set)
    entries = {}
    for row in rows:
        key = " ".join(row["text"].casefold().split())
        if key and key not in reserved:
            labels_by_text[key].add(row["label"])
            entries.setdefault(key, row)
    return [row for key, row in entries.items() if len(labels_by_text[key]) == 1]


def add_context(rows, facts, rng):
    samples = []
    for row in rows:
        before, after = rng.sample(facts, 2)
        samples.extend((row, dict(row, text=f"{before}\n{row['text']}"),
                        dict(row, text=f"{row['text']}\n{after}")))
    return samples


def calibrate(sets, metrics, decode, labels, config):
    best_key = (-1.0, -1.0)
    best = None
    for emotion, margin, neutral in product(
        (0.30, 0.40, 0.55, 0.70, 0.80, 0.90, 0.95),
        (0.06, 0.12, 0.20, 0.30, 0.45, 0.60),
        (0.45, 0.60, 0.75, 0.88, 0.95),
    ):
        settings = dict(config, min_emotion_score=emotion, min_margin=margin, min_no_clear_score=neutral)
        results = {
            name: metrics([row["label"] for row in rows], [decode(vector, settings)[0] for vector in vectors], labels)
            for name, (rows, vectors) in sets.items()
        }
        f1s = [result["macro_f1"] for result in results.values()]
        key = (sum(f1s) / len(f1s), min(f1s))
        if key > best_key:
            best_key = key
            best = settings, results
    return best


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--package", type=Path, required=True, help="Extracted emotion_diary_v1 release")
    parser.add_argument("--base", type=Path, required=True, help="Local bert-base-multilingual-cased snapshot")
    parser.add_argument("--translation", type=Path, help="Local opus-mt-zh-en snapshot")
    parser.add_argument("--out", type=Path, required=True, help="New run directory")
    parser.add_argument("--epochs", type=int, default=10)
    args = parser.parse_args()
    args.out.mkdir(parents=True, exist_ok=False)
    sys.path.insert(0, str(args.package.resolve()))

    import torch
    import transformers
    from torch.utils.data import DataLoader
    from transformers import AutoModelForSequenceClassification, AutoTokenizer, get_linear_schedule_with_warmup
    from emotion import DISPLAY_NAMES, LABELS, UNCERTAIN, EmotionPredictor, decode, score_texts, write_json
    from train import FACTS, LONG_CONTEXT, metrics, read_scenarios

    torch.manual_seed(SEED)
    torch.set_float32_matmul_precision("high")
    rng = random.Random(SEED)
    config = {"model_version": MODEL_VERSION, "window_tokens": 160, "overlap_tokens": 32}
    outcomes = [*LABELS, UNCERTAIN]
    source = args.package / "scenarios.txt"
    splits = read_scenarios(source)
    additions = read_rows(EXPERIMENT / "training-additions.tsv", ("label", "kind", "text"))
    chinese = splits["train"] + additions
    english = {part: read_rows(HERE / f"english-{part}.tsv", ("label", "text"))
               for part in ("train", "validation", "test")}
    mixed = read_rows(HERE / "mixed-test.tsv", ("label", "text"))
    challenge = REPO / "app" / "src" / "test" / "resources" / "emotion-challenge.tsv"
    frozen = EXPERIMENT / "frozen-test.tsv"
    benchmarks = {
        "zh_release": splits["test"],
        "zh_challenge": read_rows(challenge, ("kind", "label", "text")),
        "zh_frozen": read_rows(frozen, ("kind", "label", "text")),
        "en_held_out": english["test"],
        "mixed_held_out": mixed,
    }
    zh_calibration = splits["validation"]
    en_calibration = english["validation"]
    groups = {"zh_train": chinese, "en_train": english["train"],
              "zh_validation": zh_calibration, "en_validation": en_calibration, **benchmarks}
    review_splits(groups, outcomes)
    reserved = {" ".join(row["text"].casefold().split()) for rows in groups.values() for row in rows}
    translated = filter_translations(translate_rows(chinese, args.translation), reserved) if args.translation else []
    write_json(args.out / "translated-train.json", translated)
    samples = add_context(chinese, FACTS, rng) + add_context(english["train"] + translated, ENGLISH_FACTS, rng)
    write_json(args.out / "training-summary.json", {
        "zh_original": len(chinese), "en_authored": len(english["train"]),
        "en_translated": len(translated), "expanded": len(samples),
    })
    print(f"Training rows after augmentation: {len(samples)}", flush=True)

    tokenizer = AutoTokenizer.from_pretrained(args.base, local_files_only=True)
    model = AutoModelForSequenceClassification.from_pretrained(
        args.base, local_files_only=True, num_labels=len(LABELS),
        id2label=dict(enumerate(LABELS)), label2id={code: i for i, code in enumerate(LABELS)},
    ).to("cuda")
    encoded = tokenizer([row["text"] for row in samples], truncation=True, max_length=config["window_tokens"])
    training = [
        {**{name: items[i] for name, items in encoded.items()}, "labels": LABELS.index(row["label"])}
        for i, row in enumerate(samples)
    ]
    loader = DataLoader(training, batch_size=40, shuffle=True, generator=torch.Generator().manual_seed(SEED),
                        collate_fn=lambda batch: tokenizer.pad(batch, padding=True, return_tensors="pt"))
    optimizer = torch.optim.AdamW(model.parameters(), lr=3e-5, weight_decay=0.01, fused=True)
    steps = len(loader) * args.epochs
    schedule = get_linear_schedule_with_warmup(optimizer, steps // 10, steps)
    joint_validation = {
        language: [row for row in rows if row["label"] != UNCERTAIN]
        for language, rows in (("zh", zh_calibration), ("en", en_calibration))
    }
    best = -1.0
    history = []
    checkpoint = args.out / "model"
    for epoch in range(1, args.epochs + 1):
        model.train()
        losses = []
        for batch in loader:
            optimizer.zero_grad(set_to_none=True)
            with torch.autocast("cuda", dtype=torch.bfloat16):
                loss = model(**batch.to("cuda")).loss
            loss.backward()
            torch.nn.utils.clip_grad_norm_(model.parameters(), 1.0)
            optimizer.step()
            schedule.step()
            losses.append(loss.item())
        model.eval()
        by_language = {}
        for language, rows in joint_validation.items():
            vectors = score_texts(model, tokenizer, [row["text"] for row in rows], config)
            by_language[language] = metrics([row["label"] for row in rows],
                                           [LABELS[i] for i in vectors.argmax(-1).tolist()], LABELS)["macro_f1"]
        mean = sum(by_language.values()) / len(by_language)
        record = {"epoch": epoch, "loss": sum(losses) / len(losses), "validation_macro_f1": by_language}
        history.append(record)
        print(json.dumps(record), flush=True)
        if mean > best:
            best, best_epoch = mean, epoch
            weights = {
                name: value.to(device="cpu", dtype=torch.float16 if value.is_floating_point() else value.dtype)
                for name, value in model.state_dict().items()
            }
            model.save_pretrained(checkpoint, state_dict=weights)
            del weights
            tokenizer.save_pretrained(checkpoint)

    del optimizer, model
    model = AutoModelForSequenceClassification.from_pretrained(checkpoint, local_files_only=True).to("cuda").eval()
    sets = {
        language: (rows, score_texts(model, tokenizer, [row["text"] for row in rows], config))
        for language, rows in (("zh", zh_calibration), ("en", en_calibration))
    }
    settings, validation = calibrate(sets, metrics, decode, outcomes, config)
    write_json(checkpoint / "inference.json", settings)
    write_json(checkpoint / "labels.json", [
        {"id": i, "code": label, "display_name": DISPLAY_NAMES[label]} for i, label in enumerate(LABELS)
    ])
    published = EmotionPredictor(args.package / "release" / "model", "cuda")
    benchmarks["zh_long"] = [dict(row, text=LONG_CONTEXT + row["text"]) for row in splits["test"]]
    report = {
        "model_version": MODEL_VERSION, "base_model": "google-bert/bert-base-multilingual-cased",
        "translation_model": "Helsinki-NLP/opus-mt-zh-en" if args.translation else None,
        "seed": SEED, "gpu": torch.cuda.get_device_name(), "torch": torch.__version__,
        "transformers": transformers.__version__, "best_epoch": best_epoch, "training_history": history,
        "inference": settings, "validation": validation, "benchmarks": {},
        "data_sha256": {
            path.name: hashlib.sha256(path.read_bytes()).hexdigest()
            for path in [source, challenge, frozen, *HERE.glob("*.tsv"), EXPERIMENT / "training-additions.tsv"]
        },
    }
    for name, rows in benchmarks.items():
        expected = [row["label"] for row in rows]
        texts = [row["text"] for row in rows]
        result = {}
        for tag, encoder, tokens, active in (
            ("published_macbert", published.model, published.tokenizer, published.config),
            ("bilingual", model, tokenizer, settings),
        ):
            predictions = [decode(vector, active)[0] for vector in score_texts(encoder, tokens, texts, active)]
            result[tag] = metrics(expected, predictions, outcomes)
            result[tag]["predictions"] = [dict(row, prediction=prediction)
                                          for row, prediction in zip(rows, predictions, strict=True)]
            summary = {key: result[tag][key] for key in ("samples", "accuracy", "macro_f1", "coverage")}
            print(name, tag, json.dumps(summary), flush=True)
        report["benchmarks"][name] = result
    write_json(args.out / "evaluation.json", report)


if __name__ == "__main__":
    main()
