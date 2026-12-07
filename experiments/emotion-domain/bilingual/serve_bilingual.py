"""Serve the existing Chinese checkpoint and the new bilingual checkpoint through one API."""

import argparse
from http.server import HTTPServer
import json
from pathlib import Path
import re

from emotion import DISPLAY_NAMES, LABELS, NO_CLEAR, UNCERTAIN, EmotionPredictor, decode, score_texts
from emotion_knowledge import EmotionKnowledge, GraphSettings, reweight
from serve import create_handler


VERSION = "emotion_diary_router_en_zh_v1"
KNOWLEDGE_VERSION = "emotion_diary_router_en_zh_kg_v1"
HAN = re.compile(r"[\u3400-\u4dbf\u4e00-\u9fff\uf900-\ufaff\U00020000-\U000323af]")
ENGLISH_WORD = re.compile(r"[a-zA-Z]+(?:['’][a-zA-Z]+)*")


def uses_bilingual_checkpoint(text):
    words = ENGLISH_WORD.findall(text)
    return bool(words) and (not HAN.search(text) or len(words) >= 4)


class BilingualDiaryPredictor:
    def __init__(self, chinese_model, bilingual_model, device, knowledge=None, settings=None):
        self.config = {"model_version": KNOWLEDGE_VERSION if knowledge else VERSION}
        self.chinese = EmotionPredictor(chinese_model, device)
        self.bilingual = EmotionPredictor(bilingual_model, device)
        self.knowledge = knowledge
        self.settings = settings or {}

    def predict(self, text):
        use_bilingual = uses_bilingual_checkpoint(text)
        predictor = self.bilingual if use_bilingual else self.chinese
        settings = self.settings.get("bilingual" if use_bilingual else "chinese")
        evidence = self.knowledge.evidence(text) if self.knowledge and settings and settings.weight else None
        if evidence is None:
            return predictor.predict(text)
        scores = score_texts(predictor.model, predictor.tokenizer, [text], predictor.config)[0]
        baseline, original_confidence = decode(scores, predictor.config)
        raw = scores.tolist()
        revised = reweight(raw, LABELS, baseline, evidence, settings)
        label, confidence = decode(scores.new_tensor(revised), predictor.config) if revised is not raw else (baseline, original_confidence)
        if label == baseline:
            confidence = original_confidence
        status = label if label in (NO_CLEAR, UNCERTAIN) else "predicted"
        version = predictor.config["model_version"]
        return {
            "model_version": version if label == baseline else version + "_kg",
            "status": status,
            "primary_emotion": label if status == "predicted" else None,
            "display_name": DISPLAY_NAMES.get(label, "暂时无法判断"),
            "confidence": round(confidence, 6),
        }


def main():
    resources = Path(__file__).resolve().parent
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--chinese-model", type=Path, default=resources / "chinese-model")
    parser.add_argument("--bilingual-model", type=Path, default=resources / "bilingual-model")
    parser.add_argument("--device", choices=("cpu", "cuda"), default="cpu")
    parser.add_argument("--port", type=int, default=8000)
    parser.add_argument("--knowledge-graph", type=Path, default=resources / "emotion-graph.json")
    parser.add_argument("--knowledge-profile", type=Path, help="Enable appraisal evidence using this calibrated profile")
    args = parser.parse_args()
    settings = None
    if args.knowledge_profile:
        profile = json.loads(args.knowledge_profile.read_text(encoding="utf-8"))
        settings = {name: GraphSettings(**profile[name]) for name in ("chinese", "bilingual")}
    knowledge = EmotionKnowledge(args.knowledge_graph, LABELS) if settings else None
    predictor = BilingualDiaryPredictor(args.chinese_model, args.bilingual_model, args.device, knowledge, settings)
    with HTTPServer(("127.0.0.1", args.port), create_handler(predictor)) as server:
        print(f"http://127.0.0.1:{server.server_port}/health", flush=True)
        server.serve_forever()


if __name__ == "__main__":
    main()
