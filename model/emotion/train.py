import argparse
import hashlib
import json
import random
from pathlib import Path

import torch
import transformers
from torch.utils.data import DataLoader
from transformers import AutoModelForSequenceClassification, AutoTokenizer, get_linear_schedule_with_warmup

from emotion import DISPLAY_NAMES, LABELS, MODEL_VERSION, NO_CLEAR, UNCERTAIN, decode, score_texts, write_json

SEED = 20261127
BASE_SHA256 = "db0506d985574b80c33eec1cf13bd4c130585568753175871095ca13dbad9e23"
EVAL_LABELS = LABELS + [UNCERTAIN]
CONFIG = {"model_version": MODEL_VERSION, "window_tokens": 160, "overlap_tokens": 32}

FACTS = [
    "中午去了一趟便利店，回来的时候把收据放在桌角。",
    "公交车停在街口，我下来步行过了两条马路。",
    "在洗衣机上预约了三点半，出门前把窗合上。",
    "桌子上还有两张没归档的单子，拿夹子夹住了。",
    "先把水壶里的水倒掉，再把干衣服叠好放进柜子。",
    "电梯停在了七楼，我从楼梯口过去取了一个纸箱。",
    "饭后给手机充了电，然后在电脑上填了今天的表。",
    "用完菜板就冲洗了一遍，发票和零钱都放回抽屉。",
    "去门口把钥匙交给物业，回屋以后又烧了一壶水。",
    "下午从图书馆借了两本书，回程在路口买了豆腐。",
    "公交比预定时间早了两分钟，我从后门上了车。",
    "换下来的床单晾在阳台，书包放在门后的挂钩上。",
]
LONG_CONTEXT = (
    "早上七点出门，按原路线走到公交站，刷卡上车。到了中转站以后换乘，"
    "在广场旁边的窗口取了单据，把日期和编号核对了一遍。随后上楼交材料，"
    "纸质复印件装回文件袋。中午去一楼食堂吃饭，刷卡付款，回来时从北门走。"
    "下午按清单把桌上的几叠纸归档，在两个文件夹上写了月份。收工前下楼取了包裹，"
    "把外包装拆开，里面的小票和纸袋放在不同的抽屉里。傍晚坐原来的公交回去，"
    "到站时天已经黑了，沿着街边的人行道走回住处。\n"
)


def read_scenarios(path):
    splits = {"train": [], "validation": [], "test": []}
    for line in path.read_text(encoding="utf-8-sig").splitlines():
        line = line.strip()
        if not line:
            continue
        if line.startswith("["):
            label = line[1:-1]
            if label not in EVAL_LABELS:
                raise ValueError(f"Unknown label {label}")
            continue
        split = {"|": "validation", ">": "test"}.get(line[0], "train")
        text = line if split == "train" else line[1:].lstrip()
        splits[split].append({"text": text, "label": label})
    texts = [row["text"] for rows in splits.values() for row in rows]
    if len(set(texts)) != len(texts) or any(row["label"] == UNCERTAIN for row in splits["train"]):
        raise ValueError("Found duplicate or unexpected training scenarios")
    return splits


def expand_training(rows):
    rng = random.Random(SEED)
    expanded = []
    for row in rows:
        text = row["text"]
        first, second, third, fourth = rng.sample(FACTS, 4)
        variants = [
            text,
            first + "\n" + text,
            text + "\n" + second,
            third + "\n" + text + "\n" + fourth,
            fourth + "\n" + third + "\n" + text,
        ]
        expanded.extend({"text": variant, "label": row["label"]} for variant in variants)
    return expanded


def infer_all(model, tokenizer, rows, config):
    model.eval()
    return score_texts(model, tokenizer, [row["text"] for row in rows], config)


def metrics(expected, predictions, labels=EVAL_LABELS):
    indexes = {label: i for i, label in enumerate(labels)}
    matrix = [[0] * len(labels) for _ in labels]
    for target, prediction in zip(expected, predictions, strict=True):
        matrix[indexes[target]][indexes[prediction]] += 1
    by_label = {}
    for i, label in enumerate(labels):
        correct = matrix[i][i]
        actual = sum(matrix[i])
        predicted = sum(row[i] for row in matrix)
        precision = correct / predicted if predicted else 0
        recall = correct / actual if actual else 0
        f1 = 2 * precision * recall / (precision + recall) if precision + recall else 0
        by_label[label] = {"precision": precision, "recall": recall, "f1": f1, "support": actual}
    accepted = [i for i, label in enumerate(predictions) if label != UNCERTAIN]
    return {
        "samples": len(expected),
        "accuracy": sum(a == b for a, b in zip(expected, predictions)) / len(expected),
        "macro_f1": sum(row["f1"] for row in by_label.values()) / len(labels),
        "coverage": len(accepted) / len(expected),
        "accepted_accuracy": sum(expected[i] == predictions[i] for i in accepted) / len(accepted) if accepted else 0,
        "per_label": by_label,
        "confusion_labels": labels,
        "confusion_matrix": matrix,
    }


def tune(scores, rows):
    expected = [row["label"] for row in rows]
    best_key = (-1, -1, -1)
    best = None
    for min_emotion in (0.30, 0.40, 0.50, 0.60, 0.70, 0.80, 0.85, 0.90, 0.94, 0.97):
        for min_margin in (0.06, 0.12, 0.20, 0.30, 0.45, 0.60):
            for min_neutral in (0.45, 0.60, 0.75, 0.88, 0.95):
                config = dict(CONFIG, min_emotion_score=min_emotion,
                              min_margin=min_margin, min_no_clear_score=min_neutral)
                predictions = [decode(score, config)[0] for score in scores]
                result = metrics(expected, predictions)
                key = (result["macro_f1"], result["per_label"][UNCERTAIN]["f1"], result["coverage"])
                if key > best_key:
                    best_key = key
                    best = config, result
    return best


def evaluate(model, tokenizer, rows, config, output_path):
    scores = infer_all(model, tokenizer, rows, config)
    decoded = [decode(score, config) for score in scores]
    details = [
        dict(row, prediction=predicted, score=confidence)
        for row, (predicted, confidence) in zip(rows, decoded, strict=True)
    ]
    write_json(output_path, details)
    return metrics([r["label"] for r in rows], [r["prediction"] for r in details])


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--base", type=Path, default=Path("base"))
    parser.add_argument("--scenarios", type=Path, default=Path("scenarios.txt"))
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--epochs", type=int, default=8)
    args = parser.parse_args()
    base_weights = args.base / "pytorch_model.bin"
    if base_weights.is_file():
        digest = hashlib.sha256()
        with base_weights.open("rb") as file:
            for chunk in iter(lambda: file.read(1024 * 1024), b""):
                digest.update(chunk)
        if digest.hexdigest() != BASE_SHA256:
            raise ValueError("MacBERT base checkpoint SHA-256 does not match the published hash")
    args.out.mkdir(parents=True, exist_ok=False)

    torch.manual_seed(SEED)
    torch.cuda.manual_seed_all(SEED)
    torch.set_float32_matmul_precision("high")
    device = torch.device("cuda")
    splits = read_scenarios(args.scenarios)
    train = expand_training(splits["train"])
    validation = splits["validation"]
    test = splits["test"]
    tokenizer = AutoTokenizer.from_pretrained(args.base, local_files_only=True)
    model = AutoModelForSequenceClassification.from_pretrained(
        args.base,
        local_files_only=True,
        num_labels=len(LABELS),
        id2label=dict(enumerate(LABELS)),
        label2id={label: index for index, label in enumerate(LABELS)},
    ).to(device)

    encoded = tokenizer([row["text"] for row in train], truncation=True, max_length=CONFIG["window_tokens"])
    records = [
        {**{key: values[i] for key, values in encoded.items()}, "labels": LABELS.index(row["label"])}
        for i, row in enumerate(train)
    ]
    loader = DataLoader(records, batch_size=24, shuffle=True, generator=torch.Generator().manual_seed(SEED),
                        collate_fn=lambda rows: tokenizer.pad(rows, padding=True, return_tensors="pt"))
    optimizer = torch.optim.AdamW(model.parameters(), lr=3e-5, weight_decay=0.01)
    total_steps = len(loader) * args.epochs
    scheduler = get_linear_schedule_with_warmup(optimizer, int(0.1 * total_steps), total_steps)
    history = []
    best_f1 = -1
    checkpoint = args.out / "model"
    checkpoint.mkdir()
    known_validation = [row for row in validation if row["label"] != UNCERTAIN]
    for epoch in range(1, args.epochs + 1):
        model.train()
        losses = []
        for batch in loader:
            optimizer.zero_grad(set_to_none=True)
            batch = batch.to(device)
            with torch.autocast("cuda", dtype=torch.bfloat16):
                loss = model(**batch).loss
            loss.backward()
            torch.nn.utils.clip_grad_norm_(model.parameters(), 1.0)
            optimizer.step()
            scheduler.step()
            losses.append(loss.item())
        scores = infer_all(model, tokenizer, known_validation, CONFIG)
        result = metrics([row["label"] for row in known_validation],
                         [LABELS[index] for index in scores.argmax(-1).tolist()], LABELS)
        entry = {"epoch": epoch, "loss": sum(losses) / len(losses),
                 "validation_macro_f1_before_rejection": result["macro_f1"]}
        history.append(entry)
        print(json.dumps(entry), flush=True)
        if result["macro_f1"] > best_f1:
            best_f1 = result["macro_f1"]
            best_epoch = epoch
            model.save_pretrained(checkpoint)
            tokenizer.save_pretrained(checkpoint)

    model = AutoModelForSequenceClassification.from_pretrained(checkpoint, local_files_only=True).to(device)
    config, validation_results = tune(infer_all(model, tokenizer, validation, CONFIG), validation)
    write_json(checkpoint / "inference.json", config)
    write_json(checkpoint / "labels.json", [
        {"id": i, "code": label, "display_name": DISPLAY_NAMES[label]} for i, label in enumerate(LABELS)
    ])
    long_test = [{"text": LONG_CONTEXT + row["text"], "label": row["label"]} for row in test]
    report = {
        "model_version": MODEL_VERSION,
        "data_source": "synthetic hand-authored Chinese diary scenarios; train-only fact sentence augmentation",
        "split_sizes": {name: len(rows) for name, rows in splits.items()},
        "expanded_training_rows": len(train),
        "seed": SEED,
        "torch": torch.__version__,
        "transformers": transformers.__version__,
        "base_model": "hfl/chinese-macbert-base",
        "gpu": torch.cuda.get_device_name(0),
        "best_epoch": best_epoch,
        "history": history,
        "inference": config,
        "validation": validation_results,
        "test": evaluate(model, tokenizer, test, config, args.out / "test_predictions.json"),
        "long_stress_test": evaluate(model, tokenizer, long_test, config, args.out / "long_predictions.json"),
    }
    write_json(args.out / "evaluation.json", report)
    for name in ("test", "long_stress_test"):
        print(name, {key: report[name][key] for key in ("samples", "accuracy", "macro_f1", "coverage")})


if __name__ == "__main__":
    main()
