"""Local Shixin App API for the published MacBERT service."""
import argparse
from collections import deque
import hashlib
import hmac
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import math
import os
import re
import threading
import time
from urllib.error import HTTPError, URLError
from urllib.parse import urlsplit
from urllib.request import ProxyHandler, Request, build_opener
import uuid

LABELS = frozenset("""
    joy satisfaction anticipation being_moved affection calm sadness anxiety
    anger hurt_unfairness loneliness guilt surprise confusion
""".split())
PATH = "/api/v1/analysis/emotion"
MODEL_ID = "emotion_diary_v1"
MAX_INNER = 128 * 1024
MAX_REQUEST = MAX_INNER + 512
MAX_RESPONSE = 16 * 1024


class ApiError(Exception):
    def __init__(self, status, code, retry_after=None):
        self.status = status
        self.code = code
        self.retry_after = retry_after


def encode(item):
    return json.dumps(item, ensure_ascii=False, separators=(",", ":"), allow_nan=False).encode("utf-8")


def identity(data):
    try:
        if not isinstance(data, dict):
            raise ValueError
        text = data["text"]
        version = data["content_version"]
        if not isinstance(text, str) or not text.strip() or type(version) is not int or version < 1 or version >= 2**63:
            raise ValueError
        for name in ("request_id", "diary_id"):
            if str(uuid.UUID(data[name])) != data[name]:
                raise ValueError
        digest = hashlib.sha256(text.encode()).hexdigest()
        if digest != data["content_hash"]:
            raise ValueError
        return {key: data[key] for key in ("request_id", "diary_id", "content_version", "content_hash")}
    except (KeyError, AttributeError, TypeError, ValueError, UnicodeError):
        raise ApiError(400, "INVALID_REQUEST") from None


def prediction(data):
    try:
        status = data["status"]
        label = data["primary_emotion"]
        version = data["model_version"]
        confidence = data["confidence"]
        title = data["display_name"]
        if not isinstance(version, str) or not 0 < len(version.strip()) <= 100:
            raise ValueError
        if type(confidence) not in (float, int) or not math.isfinite(confidence) or not 0 <= confidence <= 1:
            raise ValueError
        if not isinstance(title, str) or not 0 < len(title.strip()) <= 100:
            raise ValueError
        if status == "predicted":
            if not isinstance(label, str) or label not in LABELS:
                raise ValueError
        elif status not in ("no_clear_emotion", "uncertain") or label is not None:
            raise ValueError
    except (KeyError, TypeError, ValueError):
        raise ApiError(502, "INVALID_MODEL_RESPONSE") from None
    return dict(status=status, primary_emotion=label, display_name=title, confidence=confidence,
                model_version=version, model_id=MODEL_ID, source="emotion_model_v1")


class EmotionApi:
    def __init__(self, session_token, predict, health=None, ttl_seconds=7200, requests_per_minute=30):
        if not re.fullmatch(r"[A-Za-z0-9_-]{24,128}", session_token):
            raise ValueError("Set a fresh URL-safe SHIXIN_EMOTION_SESSION_TOKEN of 24–128 characters")
        self.token = ("Bearer " + session_token).encode()
        self.expires_at = time.monotonic() + ttl_seconds
        self.predict = predict
        self.health = health
        self.requests_per_minute = requests_per_minute
        self.recent = deque()
        self.cache = {}
        self.inflight = set()
        self.lock = threading.Lock()

    def authenticate(self, token):
        if time.monotonic() >= self.expires_at or not hmac.compare_digest(self.token, token.encode("utf-8")):
            raise ApiError(401, "AUTH_REQUIRED")

    def analyze(self, data):
        ids = identity(data)
        text = data["text"]
        if len(encode({"text": text})) > MAX_INNER:
            raise ApiError(413, "BODY_TOO_LARGE")
        key = ids["request_id"]
        fingerprint = (ids["diary_id"], ids["content_version"], ids["content_hash"])
        now = time.monotonic()
        with self.lock:
            self.cache = {k: v for k, v in self.cache.items() if v[0] > now}
            if key in self.cache:
                _, previous_fingerprint, output = self.cache[key]
                if fingerprint != previous_fingerprint:
                    raise ApiError(409, "REQUEST_ID_CONFLICT")
                return output
            while self.recent and now - self.recent[0] >= 60:
                self.recent.popleft()
            if key in self.inflight or len(self.inflight) >= 2:
                raise ApiError(503, "MODEL_BUSY", 2)
            if len(self.recent) >= self.requests_per_minute:
                raise ApiError(429, "RATE_LIMITED", math.ceil(60 - (now - self.recent[0])))
            self.recent.append(now)
            self.inflight.add(key)
        try:
            output = {**ids, **prediction(self.predict(text))}
            with self.lock:
                if len(self.cache) >= 256:
                    self.cache.pop(next(iter(self.cache)))
                self.cache[key] = (time.monotonic() + 600, fingerprint, output)
            return output
        finally:
            with self.lock:
                self.inflight.discard(key)


class ModelService:
    def __init__(self, base_url, timeout):
        url = urlsplit(base_url)
        if url.scheme != "http" or url.hostname != "127.0.0.1" or url.username or url.password or url.path not in ("", "/") or url.query or url.fragment:
            raise ValueError("The model URL must point to the host loopback")
        self.base_url = base_url.rstrip("/")
        self.timeout = timeout
        self.opener = build_opener(ProxyHandler({}))

    def call(self, path, data=None):
        request = Request(self.base_url + path, data=encode(data) if data is not None else None,
                          headers={"Content-Type": "application/json"})
        try:
            with self.opener.open(request, timeout=self.timeout) as response:
                reply = response.read(MAX_RESPONSE + 1)
                if len(reply) > MAX_RESPONSE:
                    raise ValueError
                return json.loads(reply)
        except HTTPError as error:
            if error.code == 413:
                raise ApiError(413, "BODY_TOO_LARGE") from None
            raise ApiError(502, "MODEL_UNAVAILABLE") from None
        except TimeoutError:
            raise ApiError(504, "MODEL_TIMEOUT") from None
        except (URLError, OSError, ValueError):
            raise ApiError(502, "MODEL_UNAVAILABLE") from None

    def predict(self, text):
        return self.call("/v1/emotion/predict", {"text": text})

    def health(self):
        return self.call("/health")


def make_server(host, port, api):
    class Handler(BaseHTTPRequestHandler):
        def setup(self):
            super().setup()
            self.connection.settimeout(15)

        def log_message(self, *args):
            # The standard handler logs the raw URL. It is not needed for the local service.
            pass

        def reply(self, status, body, retry_after=None):
            raw = encode(body)
            self.send_response(status)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(raw)))
            self.send_header("Cache-Control", "no-store")
            if retry_after is not None:
                self.send_header("Retry-After", str(retry_after))
            self.end_headers()
            self.wfile.write(raw)

        def do_GET(self):
            if self.path != "/api/v1/health":
                return self.reply(404, {"error": "NOT_FOUND"})
            try:
                service = api.health() if api.health else None
                version = service.get("model_version") if isinstance(service, dict) else None
                if version != MODEL_ID:
                    raise ApiError(503, "MODEL_UNAVAILABLE")
                self.reply(200, {"status": "ok", "emotion_model": version})
            except ApiError:
                self.reply(503, {"error": "MODEL_UNAVAILABLE"})

        def do_POST(self):
            try:
                if self.path != PATH:
                    raise ApiError(404, "NOT_FOUND")
                api.authenticate(self.headers.get("Authorization", ""))
                if self.headers.get_content_type() != "application/json":
                    raise ApiError(415, "UNSUPPORTED_CONTENT_TYPE")
                try:
                    length = int(self.headers.get("Content-Length", "0"))
                except ValueError:
                    raise ApiError(400, "INVALID_REQUEST") from None
                if length > MAX_REQUEST:
                    raise ApiError(413, "BODY_TOO_LARGE")
                if length <= 0:
                    raise ApiError(400, "INVALID_REQUEST")
                try:
                    data = json.loads(self.rfile.read(length).decode("utf-8"))
                except (ValueError, UnicodeError):
                    raise ApiError(400, "INVALID_REQUEST") from None
                self.reply(200, api.analyze(data))
            except ApiError as error:
                self.reply(error.status, {"error": error.code}, error.retry_after)
            except (TimeoutError, BrokenPipeError, ConnectionResetError):
                pass

    return ThreadingHTTPServer((host, port), Handler)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, default=8001)
    parser.add_argument("--model-url", default=os.environ.get("MACBERT_INTERNAL_BASE_URL", "http://127.0.0.1:8000"))
    parser.add_argument("--model-timeout", type=int, choices=range(1, 56), default=40, metavar="1–55")
    parser.add_argument("--session-seconds", type=int, choices=range(60, 86401), default=7200, metavar="60–86400")
    args = parser.parse_args()
    model = ModelService(args.model_url, args.model_timeout)
    api = EmotionApi(os.environ.get("SHIXIN_EMOTION_SESSION_TOKEN", ""), model.predict, model.health,
                     ttl_seconds=args.session_seconds)
    with make_server("127.0.0.1", args.port, api) as server:
        print(f"Shixin App API listening on 127.0.0.1:{server.server_port}", flush=True)
        server.serve_forever()


if __name__ == "__main__":
    main()
