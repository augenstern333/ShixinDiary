import argparse
import json
from http.server import BaseHTTPRequestHandler, HTTPServer
from pathlib import Path
from urllib.parse import urlsplit

from emotion import EmotionPredictor

MAX_BODY_BYTES = 131_072


def create_handler(predictor):
    class Handler(BaseHTTPRequestHandler):
        def reply(self, status, result):
            body = json.dumps(result, ensure_ascii=False).encode("utf-8")
            self.send_response(status)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def do_GET(self):
            if urlsplit(self.path).path == "/health":
                self.reply(200, {"model_version": predictor.config["model_version"]})
            else:
                self.reply(404, {"error": "not_found"})

        def do_POST(self):
            if urlsplit(self.path).path != "/v1/emotion/predict":
                self.reply(404, {"error": "not_found"})
                return
            try:
                size = int(self.headers.get("Content-Length", "0"))
                if size > MAX_BODY_BYTES:
                    self.reply(413, {"error": "body_too_large"})
                    return
                if size <= 0:
                    raise ValueError("request body required")
                payload = json.loads(self.rfile.read(size))
                text = payload.get("text") if isinstance(payload, dict) else None
                if not isinstance(text, str) or not text.strip():
                    raise ValueError("nonempty text required")
            except (ValueError, UnicodeError):
                self.reply(400, {"error": "invalid_request"})
                return
            self.reply(200, predictor.predict(text))

    return Handler


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--model", type=Path, default=Path("release/model"))
    parser.add_argument("--port", type=int, default=8000)
    parser.add_argument("--device", choices=["cpu", "cuda"])
    args = parser.parse_args()
    handler = create_handler(EmotionPredictor(args.model, args.device))
    with HTTPServer(("127.0.0.1", args.port), handler) as server:
        print(f"http://127.0.0.1:{args.port}/health", flush=True)
        server.serve_forever()
