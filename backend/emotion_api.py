"""Local Shixin App API for the diary emotion model."""
import argparse
from collections import deque
from dataclasses import dataclass
import hashlib
import hmac
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import math
import os
from pathlib import Path
import re
import tempfile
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
LOCAL_SESSION_TTL_SECONDS = 30 * 24 * 60 * 60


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


@dataclass(frozen=True)
class LocalSession:
    digest: bytes
    expires_at: int


def session_digest(token):
    if not re.fullmatch(r"[A-Za-z0-9_-]{24,128}", token):
        raise ValueError("Set a fresh URL-safe SHIXIN_EMOTION_SESSION_TOKEN of 24–128 characters")
    return hashlib.sha256(("Bearer " + token).encode("ascii")).digest()


def local_session_path():
    user_state = os.environ.get("LOCALAPPDATA") or (Path.home() / ".local" / "state")
    return Path(user_state) / "ShixinDiary" / "emotion-local-session.json"


def issue_local_session(path, token):
    digest = session_digest(token)
    record = {"sha256": digest.hex(), "expires_at": int(time.time()) + LOCAL_SESSION_TTL_SECONDS}
    path.parent.mkdir(mode=0o700, parents=True, exist_ok=True)
    temporary = None
    try:
        with tempfile.NamedTemporaryFile(mode="w", encoding="utf-8", dir=path.parent,
                                         prefix=".emotion-session-", delete=False) as output:
            temporary = Path(output.name)
            json.dump(record, output)
        os.replace(temporary, path)
    finally:
        if temporary is not None:
            temporary.unlink(missing_ok=True)


def load_local_session(path):
    try:
        data = json.loads(path.read_text(encoding="utf-8"))
        digest, expiry = data["sha256"], data["expires_at"]
        if not re.fullmatch(r"[a-f0-9]{64}", digest) or type(expiry) is not int or expiry <= 0:
            raise ValueError
        return LocalSession(bytes.fromhex(digest), expiry)
    except (KeyError, TypeError, ValueError):
        raise ValueError("Invalid local credential file. Issue a new credential with --issue-local-session.") from None


class EmotionApi:
    def __init__(self, session_token, predict, health=None, ttl_seconds=7200, requests_per_minute=30,
                 model_version=MODEL_ID, max_inflight=10):
        if isinstance(session_token, LocalSession):
            self.token_digest = session_token.digest
            self.expires_at = session_token.expires_at
            self.session_clock = time.time
        else:
            self.token_digest = session_digest(session_token)
            self.expires_at = time.monotonic() + ttl_seconds
            self.session_clock = time.monotonic
        self.predict = predict
        self.health = health
        self.model_version = model_version
        self.requests_per_minute = requests_per_minute
        self.max_inflight = max_inflight
        self.recent = deque()
        self.cache = {}
        self.inflight = set()
        self.lock = threading.Lock()

    def authenticate(self, token):
        incoming = hashlib.sha256(token.encode("utf-8")).digest()
        if self.session_clock() >= self.expires_at or not hmac.compare_digest(self.token_digest, incoming):
            raise ApiError(401, "AUTH_REQUIRED")

    def check_model(self):
        service = self.health() if self.health else None
        if not isinstance(service, dict) or service.get("model_version") != self.model_version:
            raise ApiError(503, "MODEL_UNAVAILABLE")
        return {"status": "ok", "emotion_model": self.model_version}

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
            if key in self.inflight or len(self.inflight) >= self.max_inflight:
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
            if error.code == 503 and path == "/v1/emotion/predict":
                with error:
                    try:
                        failure = json.loads(error.read(MAX_RESPONSE + 1))
                    except (OSError, ValueError):
                        failure = None
                if isinstance(failure, dict) and failure.get("error") == "MODEL_BUSY":
                    raise ApiError(503, "MODEL_BUSY", 2) from None
            if error.code == 413:
                raise ApiError(413, "BODY_TOO_LARGE") from None
            raise ApiError(502, "MODEL_UNAVAILABLE") from None
        except TimeoutError:
            raise ApiError(504, "MODEL_TIMEOUT") from None
        except (URLError, OSError, ValueError):
            raise ApiError(502, "MODEL_UNAVAILABLE") from None

    def predict(self, text):
        # 将已通过项目接口校验的日记正文交给本机模型服务。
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
                self.reply(200, api.check_model())
            except ApiError:
                self.reply(503, {"error": "MODEL_UNAVAILABLE"})

        def do_POST(self):
            # EmotionClient 调用 analysis/emotion；设置页调用 analysis/connection；启动检查走 GET /api/v1/health。
            try:
                if self.path not in (PATH, "/api/v1/analysis/connection"):
                    raise ApiError(404, "NOT_FOUND")
                if self.path == "/api/v1/analysis/connection" and api.session_clock() >= api.expires_at:
                    raise ApiError(401, "SESSION_EXPIRED")
                api.authenticate(self.headers.get("Authorization", ""))
                if self.path == "/api/v1/analysis/connection":
                    self.close_connection = True
                    return self.reply(200, api.check_model())
                if self.headers.get_content_type() != "application/json":
                    raise ApiError(415, "UNSUPPORTED_CONTENT_TYPE")
                try:
                    length = int(self.headers.get("Content-Length", "0"))
                except ValueError:
                    raise ApiError(400, "INVALID_REQUEST") from None
                if length > MAX_REQUEST:
                    # Drain modest oversized requests so Windows can deliver the 413
                    # instead of resetting a socket with unread request data.
                    if length <= 1024 * 1024:
                        self.rfile.read(length)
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
    # USB 真机联调可用项目外的 D:\models\ShixinDiary\Start-ShixinEmotion.ps1 启动接口和 MacBERT。
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--port", type=int, default=8001)
    parser.add_argument("--model-url", default=os.environ.get("MACBERT_INTERNAL_BASE_URL", "http://127.0.0.1:8000"))
    parser.add_argument("--model-version", default=MODEL_ID, help="Expected model version for connection checks")
    parser.add_argument("--model-timeout", type=int, choices=range(1, 56), default=40, metavar="1–55")
    parser.add_argument("--session-seconds", type=int, choices=range(60, 86401), metavar="60–86400")
    local = parser.add_mutually_exclusive_group()
    local.add_argument("--local-session", action="store_true", help="Use the saved 30-day local credential")
    local.add_argument("--issue-local-session", action="store_true",
                       help="Save or replace the 30-day local credential using the environment token, then exit")
    args = parser.parse_args()
    if not 0 < len(args.model_version.strip()) <= 100:
        parser.error("--model-version must contain 1–100 characters")
    if args.session_seconds is not None and (args.local_session or args.issue_local_session):
        parser.error("--session-seconds applies only to the temporary session")
    token = os.environ.get("SHIXIN_EMOTION_SESSION_TOKEN", "")
    try:
        if args.issue_local_session:
            issue_local_session(local_session_path(), token)
            print("Saved the 30-day local credential.")
            return
        if args.local_session:
            try:
                token = load_local_session(local_session_path())
            except FileNotFoundError:
                parser.error("No local credential is saved. Run --issue-local-session first.")
        model = ModelService(args.model_url, args.model_timeout)
        api = EmotionApi(token, model.predict, model.health, ttl_seconds=args.session_seconds or 7200,
                         model_version=args.model_version.strip())
    except (OSError, ValueError) as error:
        parser.error(str(error))
    with make_server("127.0.0.1", args.port, api) as server:
        print(f"Shixin App API listening on 127.0.0.1:{server.server_port}", flush=True)
        server.serve_forever()


if __name__ == "__main__":
    main()
