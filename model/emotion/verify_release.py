import argparse
import json
from http.server import HTTPServer
from pathlib import Path
from threading import Thread
from urllib.error import HTTPError
from urllib.request import Request, urlopen

import torch

from emotion import EmotionPredictor, NO_CLEAR, UNCERTAIN, decode, score_texts, write_json
from serve import create_handler
from train import LONG_CONTEXT, read_scenarios


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--source", type=Path, required=True)
    parser.add_argument("--out-model", type=Path, required=True)
    args = parser.parse_args()

    predictor = EmotionPredictor(args.source, "cuda")
    test = read_scenarios(Path("scenarios.txt"))["test"]
    texts = [row["text"] for row in test] + [LONG_CONTEXT + row["text"] for row in test]
    full = score_texts(predictor.model, predictor.tokenizer, texts, predictor.config)

    args.out_model.mkdir(parents=True, exist_ok=False)
    predictor.model.half().save_pretrained(args.out_model)
    predictor.tokenizer.save_pretrained(args.out_model)
    for filename in ("labels.json", "inference.json"):
        (args.out_model / filename).write_bytes((args.source / filename).read_bytes())
    del predictor

    compact = EmotionPredictor(args.out_model, "cuda")
    scores = score_texts(compact.model, compact.tokenizer, texts, compact.config)
    expected = [decode(score, compact.config)[0] for score in full]
    actual = [decode(score, compact.config)[0] for score in scores]
    if expected != actual:
        raise RuntimeError("FP16 storage changed a final decision on the release verification set")
    if not torch.isfinite(scores).all():
        raise RuntimeError("Nonfinite output in release verification")

    cpu = EmotionPredictor(args.out_model, "cpu")
    samples = {}
    for row, decision in zip(test, actual[:len(test)], strict=True):
        if decision == row["label"]:
            status = decision if decision in (NO_CLEAR, UNCERTAIN) else "predicted"
            samples.setdefault(status, row["text"])
    results = []
    with HTTPServer(("127.0.0.1", 0), create_handler(cpu)) as server:
        thread = Thread(target=server.serve_forever, daemon=True)
        thread.start()
        try:
            endpoint = f"http://127.0.0.1:{server.server_port}/v1/emotion/predict"
            for status, text in samples.items():
                request = Request(endpoint, data=json.dumps({"text": text}).encode(), method="POST",
                                  headers={"Content-Type": "application/json"})
                with urlopen(request, timeout=30) as response:
                    payload = json.load(response)
                if payload["status"] != status or payload != cpu.predict(text):
                    raise RuntimeError("HTTP or CPU inference disagreed with the GPU output")
                results.append({"text": text, **payload})
            try:
                urlopen(Request(endpoint, data=b'{"text":""}', method="POST"), timeout=10)
            except HTTPError as error:
                if error.code != 400:
                    raise
            else:
                raise RuntimeError("The HTTP endpoint accepted empty text")
        finally:
            server.shutdown()
            thread.join()
    report = {
        "verified_original_test_and_long_cases": len(texts),
        "same_final_decisions": expected == actual,
        "max_absolute_score_difference": (full - scores).abs().max().item(),
        "cpu_http_examples": results,
    }
    write_json(args.out_model.parent.parent / "release_verification.json", report)
    print(json.dumps(report, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
