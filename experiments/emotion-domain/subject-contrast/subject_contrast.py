"""Validate, benchmark, or explicitly fine-tune the 16-label diary checkpoint."""

import argparse
from collections import Counter, defaultdict
import json
from pathlib import Path
import sys

EXPERIMENT = Path(__file__).resolve().parent
sys.path.insert(0, str(EXPERIMENT.parent))

from evaluate_robustness import (
    ABSTAIN_LABELS, HERE, NO_CLEAR, ROOT, UNCERTAIN, Case, EmotionPredictor,
    evaluate, meaning_change_cases, normalize, read_rows, sha256, summarize, write_json,
)


SUBJECTS = EXPERIMENT / "data/subject-contrast.tsv"
REHEARSAL = HERE / "training-additions.tsv"
REJECTION = EXPERIMENT / "data/subject-rejection-train.tsv"
FIXTURES = ROOT / "app/src/test/resources"
SPLITS = {"train": 2, "validation": 1, "test": 1}
VARIANTS = ("author_emotion", "other_person", "negated_only", "different_author_emotion")
EMOTIONS = set(ABSTAIN_LABELS) - {NO_CLEAR, UNCERTAIN}
SEED = 20261214


def load_cases():
    groups = {split: [] for split in SPLITS}
    group_ids = set()
    primary_labels = {split: Counter() for split in SPLITS}
    for group, split, label, other, *texts in read_rows(SUBJECTS):
        if group in group_ids or split not in SPLITS or label not in EMOTIONS or other not in EMOTIONS - {label}:
            raise ValueError(f"Invalid group or labels in {group}")
        group_ids.add(group)
        primary_labels[split][label] += 1
        for variant, expected, text in zip(VARIANTS, (label, NO_CLEAR, NO_CLEAR, other), texts, strict=True):
            groups[split].append(Case(f"{group}/{variant}", variant, expected, text))
    for split, count in SPLITS.items():
        if primary_labels[split] != Counter(dict.fromkeys(EMOTIONS, count)):
            raise ValueError(f"Unexpected primary emotion distribution in {split}")
        if {case.expected for case in groups[split] if case.domain == VARIANTS[-1]} != EMOTIONS:
            raise ValueError(f"Every emotion needs a meaning-changing example in {split}")

    rejection = [Case(f"reject-{index:02}", "rehearsal", label, text)
                 for index, (label, text) in enumerate(read_rows(REJECTION), 1)]
    replay = [Case(f"replay-{index:02}", "rehearsal", label, text)
              for index, (label, _, text) in enumerate(read_rows(REHEARSAL), 1)]
    if len(rejection) != 12 or any(case.expected != UNCERTAIN for case in rejection):
        raise ValueError("Expected 12 rejection rehearsal cases")
    new_text = {}
    for case in [*groups["train"], *groups["validation"], *groups["test"], *rejection, *replay]:
        key = normalize(case.text)
        if not key or key in new_text or case.expected not in ABSTAIN_LABELS or case.text != case.text.strip():
            raise ValueError(f"Invalid or repeated text: {case.id}")
        new_text[key] = case.id

    references = sorted(FIXTURES.glob("emotion-*.tsv"))
    references += sorted(path for path in HERE.rglob("*.tsv") if path not in (SUBJECTS, REJECTION, REHEARSAL))
    references += sorted(ROOT.glob("*/**/scenarios.txt"))
    for path in references:
        for row in read_rows(path):
            for cell in row:
                match = new_text.get(normalize(cell))
                if match:
                    raise ValueError(f"{match} duplicates a reference in {path.relative_to(ROOT)}")
    return groups, [*groups["train"], *replay, *rejection], len(references)


def subject_metrics(rows):
    by_group = defaultdict(list)
    for row in rows:
        by_group[row["id"].split("/")[0]].append(row)
    return {
        "groups": len(by_group),
        "groups_all_correct": sum(all(item["expected"] == item["predicted"] for item in group)
                                  for group in by_group.values()),
        "overall": summarize(rows),
        "by_variant": {variant: summarize([row for row in rows if row["domain"] == variant])
                       for variant in VARIANTS},
    }


def training_features(model, train_cases):
    tokens = model.tokenizer([case.text for case in train_cases], verbose=False)
    longest = max(map(len, tokens["input_ids"]))
    if longest > model.config["window_tokens"]:
        raise ValueError(f"Training would truncate a {longest}-token case")
    features = [
        {**{key: values[index] for key, values in tokens.items()},
         "labels": ABSTAIN_LABELS.index(case.expected)}
        for index, case in enumerate(train_cases)
    ]
    return features, longest


def benchmark(args, model, groups, provenance):
    from evaluate_robustness import summarize_meaning_changes

    report = dict(provenance, inference=model.config, results={})
    for split in ("validation", "test"):
        rows = evaluate(model, groups[split], args.batch_size)
        report["results"][split] = {**subject_metrics(rows), "predictions": rows}
    old_pairs = evaluate(model, list(meaning_change_cases()), args.batch_size)
    challenge = [Case(f"challenge-{index:02}", kind, label, text)
                 for index, (kind, label, text) in enumerate(read_rows(FIXTURES / "emotion-challenge.tsv"), 1)]
    report["previous_pairs"] = summarize_meaning_changes(old_pairs)
    report["challenge"] = summarize(evaluate(model, challenge, args.batch_size))
    args.output.parent.mkdir(parents=True, exist_ok=True)
    write_json(args.output, report)


def save_checkpoint(predictor, source, destination):
    predictor.model.save_pretrained(destination)
    predictor.tokenizer.save_pretrained(destination)
    write_json(destination / "inference.json",
               dict(predictor.config, model_version="emotion_diary_subject_v1"))
    (destination / "labels.json").write_bytes((source / "labels.json").read_bytes())


def train(args, model, groups, features, provenance):
    import torch
    from torch.utils.data import DataLoader
    from transformers import DataCollatorWithPadding, get_linear_schedule_with_warmup

    # This fixture was previously used as a development set, so it can guide checkpoint selection.
    dev = [(set(labels.split("|")), text) for _, _, labels, text in read_rows(FIXTURES / "emotion-dev.tsv")
           if labels != "-"]
    dev_cases = [Case(f"dev-{index:02}", "dev", "", text) for index, (_, text) in enumerate(dev, 1)]

    def dev_correct_count():
        rows = evaluate(model, dev_cases, args.batch_size)
        return sum(row["predicted"] in labels for row, (labels, _) in zip(rows, dev, strict=True))

    baseline_dev = dev_correct_count()
    loader = DataLoader(features, batch_size=args.batch_size, shuffle=True,
                        generator=torch.Generator().manual_seed(SEED),
                        collate_fn=DataCollatorWithPadding(model.tokenizer))
    optimizer = torch.optim.AdamW(model.model.parameters(), lr=args.learning_rate, weight_decay=0.01)
    steps = len(loader) * args.epochs
    schedule = get_linear_schedule_with_warmup(optimizer, steps // 10, steps)
    output = args.output
    output.mkdir(parents=True, exist_ok=False)
    checkpoint = output / "model"
    best = None
    history = []
    for epoch in range(1, args.epochs + 1):
        model.model.train()
        running_loss = 0.0
        for batch in loader:
            optimizer.zero_grad(set_to_none=True)
            loss = model.model(**batch.to(model.device)).loss
            if not torch.isfinite(loss):
                raise RuntimeError(f"Non-finite loss in epoch {epoch}")
            loss.backward()
            torch.nn.utils.clip_grad_norm_(model.model.parameters(), 1.0)
            optimizer.step()
            schedule.step()
            running_loss += loss.item()
        model.model.eval()
        validation = subject_metrics(evaluate(model, groups["validation"], args.batch_size))
        dev_correct = dev_correct_count()
        record = {"epoch": epoch, "loss": running_loss / len(loader), "dev_correct": dev_correct,
                  "validation_correct": validation["overall"]["correct"],
                  "validation_groups_all_correct": validation["groups_all_correct"]}
        history.append(record)
        print(json.dumps(record), flush=True)
        key = (dev_correct >= baseline_dev, validation["groups_all_correct"],
               validation["overall"]["correct"], dev_correct)
        if best is None or key > best:
            best = key
            best_epoch = epoch
            save_checkpoint(model, args.model, checkpoint)
        if epoch == args.epochs and best_epoch != epoch:
            save_checkpoint(model, args.model, output / "model-final")
        write_json(output / "training.json", {
            **provenance, "seed": SEED, "learning_rate": args.learning_rate, "baseline_dev_correct": baseline_dev,
            "dev_samples": len(dev), "best_epoch": best_epoch, "history": history,
        })


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("action", choices=("check", "evaluate", "train"))
    parser.add_argument("--model", type=Path, required=True, help="Local 16-label checkpoint directory")
    parser.add_argument("--output", type=Path, help="JSON benchmark path or a new training directory")
    parser.add_argument("--batch-size", type=int, default=8)
    parser.add_argument("--epochs", type=int, default=4)
    parser.add_argument("--learning-rate", type=float, default=1e-5)
    parser.add_argument("--device", choices=("cpu", "cuda"),
                        help="Defaults to CUDA for training and CPU for checks and benchmarks")
    args = parser.parse_args()
    if args.batch_size < 1 or args.epochs < 1 or not 0 < args.learning_rate < 1:
        parser.error("Batch size, epochs and learning rate must be positive and learning rate must be below 1")
    if args.action != "check" and args.output is None:
        parser.error("--output is required for evaluate and train")
    if args.action == "train" and args.output.exists():
        parser.error("Choose a new training directory")

    import torch
    import transformers
    from transformers import DataCollatorWithPadding

    training = args.action == "train"
    device = args.device or ("cuda" if training else "cpu")
    if device == "cuda" and not torch.cuda.is_available():
        parser.error("CUDA requires a CUDA-enabled PyTorch environment and a visible GPU. Use --device cpu for CPU.")
    torch.set_num_threads(4)
    torch.manual_seed(SEED)
    groups, train_cases, references = load_cases()
    model = EmotionPredictor(args.model, device)
    if not model.config.get("learned_abstention"):
        parser.error("A 16-label checkpoint with learned abstention is required")
    if not (args.model / "labels.json").is_file():
        parser.error("The source checkpoint must include labels.json")
    features, longest = training_features(model, train_cases)
    provenance = {
        "model_version": model.config["model_version"],
        "sha256": {path.name: sha256(path) for path in
                   (SUBJECTS, REHEARSAL, REJECTION, args.model / "model.safetensors")},
        "environment": {"python": sys.version.split()[0], "torch": torch.__version__,
                        "transformers": transformers.__version__, "device": model.device,
                        "batch_size": args.batch_size},
        "case_counts": {**{split: len(cases) for split, cases in groups.items()}, "training_with_rehearsal": len(train_cases)},
        "training_label_counts": Counter(case.expected for case in train_cases),
        "max_training_tokens": longest,
        "reference_files_checked_for_exact_overlap": references,
    }
    print(json.dumps(provenance, ensure_ascii=False, indent=2), flush=True)
    if args.action == "evaluate":
        benchmark(args, model, groups, provenance)
    elif training:
        train(args, model, groups, features, provenance)
    else:
        batch = DataCollatorWithPadding(model.tokenizer)([features[0], features[1], features[-1]]).to(model.device)
        with torch.inference_mode():
            result = model.model(**batch)
        if result.logits.shape != (3, len(ABSTAIN_LABELS)) or not torch.isfinite(result.loss):
            raise RuntimeError("The checkpoint could not score a labeled batch")
        print(f"Labeled {model.device.upper()} batch passed the forward and loss checks.")


if __name__ == "__main__":
    main()
