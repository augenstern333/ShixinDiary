import argparse
import json
from pathlib import Path

import torch
from transformers import AutoModelForSequenceClassification, AutoTokenizer

DISPLAY_NAMES = {
    "joy": "喜悦",
    "satisfaction": "满足",
    "anticipation": "期待",
    "being_moved": "感动",
    "affection": "喜爱",
    "calm": "平静",
    "sadness": "悲伤",
    "anxiety": "焦虑",
    "anger": "愤怒",
    "hurt_unfairness": "委屈",
    "loneliness": "孤独",
    "guilt": "内疚",
    "surprise": "惊讶",
    "confusion": "困惑／迷茫",
    "no_clear_emotion": "未识别到明显情绪",
}
LABELS = list(DISPLAY_NAMES)
NO_CLEAR = "no_clear_emotion"
UNCERTAIN = "uncertain"
ABSTAIN_LABELS = LABELS + [UNCERTAIN]
MODEL_VERSION = "emotion_diary_v1"


def write_json(path, value):
    path.write_text(json.dumps(value, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


@torch.inference_mode()
def score_texts(model, tokenizer, texts, config, batch_size=32):
    device = next(model.parameters()).device
    width = config["window_tokens"]
    payload_width = width - tokenizer.num_special_tokens_to_add()
    step = payload_width - config["overlap_tokens"]
    windows = []
    spans = []
    for text in texts:
        ids = tokenizer(text, add_special_tokens=False, verbose=False)["input_ids"]
        start = len(windows)
        for offset in range(0, max(1, len(ids)), step):
            window = ids[offset : offset + payload_width]
            windows.append(tokenizer.build_inputs_with_special_tokens(window))
            if offset + payload_width >= len(ids):
                break
        spans.append((start, len(windows)))

    chunks = []
    for offset in range(0, len(windows), batch_size):
        features = [{"input_ids": window} for window in windows[offset : offset + batch_size]]
        batch = tokenizer.pad(features, padding=True, return_tensors="pt").to(device)
        chunks.append(model(**batch).logits.float().softmax(dim=-1).cpu())
    scores = torch.cat(chunks)
    no_clear_id = LABELS.index(NO_CLEAR)
    result = []
    for start, end in spans:
        diary = scores[start:end]
        weights = (1 - diary[:, no_clear_id]).square().clamp_min(0.01)
        result.append((diary * weights[:, None]).sum(0) / weights.sum())
    return torch.stack(result)


def decode(scores, config):
    values, indices = scores.topk(2)
    highest, runner_up = values.tolist()
    if config.get("learned_abstention"):
        # 第 16 列是模型直接预测的“无法判断”。具体情绪可选用分差保护。
        label = ABSTAIN_LABELS[indices[0].item()]
        if label not in (UNCERTAIN, NO_CLEAR) and highest - runner_up < config.get("min_margin", 0.0):
            return UNCERTAIN, highest
        return label, highest

    # 旧 15 类模型仍按原来的置信度和分差规则处理。
    label = LABELS[indices[0].item()]
    threshold = config["min_no_clear_score"] if label == NO_CLEAR else config["min_emotion_score"]
    if highest < threshold or highest - runner_up < config["min_margin"]:
        return UNCERTAIN, highest
    return label, highest


class EmotionPredictor:
    def __init__(self, model_dir, device=None):
        model_dir = Path(model_dir)
        self.config = json.loads((model_dir / "inference.json").read_text(encoding="utf-8"))
        self.device = device or ("cuda" if torch.cuda.is_available() else "cpu")
        self.tokenizer = AutoTokenizer.from_pretrained(model_dir, local_files_only=True)
        self.model = AutoModelForSequenceClassification.from_pretrained(
            model_dir, local_files_only=True
        ).to(self.device).eval()
        labels = ABSTAIN_LABELS if self.config.get("learned_abstention") else LABELS
        if (self.model.config.num_labels != len(labels)
                or [self.model.config.id2label[i] for i in range(len(labels))] != labels):
            raise ValueError("Checkpoint label order differs from the inference code")

    def predict(self, text):
        if not text.strip():
            raise ValueError("Diary text is required")
        scores = score_texts(self.model, self.tokenizer, [text], self.config)[0]
        label, score = decode(scores, self.config)
        status = label if label in (NO_CLEAR, UNCERTAIN) else "predicted"
        return {
            "model_version": self.config["model_version"],
            "status": status,
            "primary_emotion": label if status == "predicted" else None,
            "display_name": DISPLAY_NAMES.get(label, "暂时无法判断"),
            "confidence": round(score, 6),
        }


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--model", type=Path, default=Path("release/model"))
    parser.add_argument("--device", choices=["cpu", "cuda"])
    source = parser.add_mutually_exclusive_group(required=True)
    source.add_argument("--text")
    source.add_argument("--file", type=Path)
    args = parser.parse_args()
    text = args.text if args.text is not None else args.file.read_text(encoding="utf-8-sig")
    print(json.dumps(EmotionPredictor(args.model, args.device).predict(text), ensure_ascii=False))
