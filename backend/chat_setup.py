"""One-time TLS enrollment for a local Android emulator. Never serves outside loopback."""
import argparse
import hashlib
import hmac
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
import json
import os
from pathlib import Path
import secrets
import ssl
import subprocess
import tempfile
import threading
import time
from urllib.error import HTTPError, URLError
from urllib.request import Request

from chat_api import ChatApi, DeepSeek, chat_session_path, make_chat_server
from emotion_api import ApiError, LOCAL_SESSION_TTL_SECONDS, LocalSession, encode, issue_local_session, session_digest

SETUP_PORT = 8003
CHAT_PORT = 8002
SETUP_SECONDS = 900


class Pairing:
    def __init__(self, secret, activate, lifetime=SETUP_SECONDS):
        self.secret = secret.encode("ascii")
        self.activate = activate
        self.expires = time.monotonic() + lifetime
        self.used = threading.Event()
        self.lock = threading.Lock()

    def pair(self, header, data):
        if not hmac.compare_digest(header.encode("utf-8"), b"Bearer " + self.secret):
            raise ApiError(401, "PAIRING_AUTH_REQUIRED")
        with self.lock:
            if self.used.is_set() or time.monotonic() >= self.expires:
                raise ApiError(410, "PAIRING_EXPIRED")
            key = data.get("api_key") if isinstance(data, dict) else None
            if not isinstance(key, str) or not 8 <= len(key) <= 256 or not key.isascii() or not key.isprintable() or any(c.isspace() for c in key):
                raise ApiError(400, "INVALID_KEY_FORMAT")
            token = self.activate(key)
            self.used.set()
            return token


def validate_provider(provider, base_url):
    query = Request(base_url.rstrip("/") + "/models", headers={"Authorization": "Bearer " + provider.key})
    try:
        with provider.opener.open(query, timeout=12) as response:
            result = json.loads(response.read(128 * 1024 + 1))
        if not any(item.get("id") == provider.model_id for item in result["data"]):
            raise ApiError(422, "MODEL_NOT_AVAILABLE")
    except HTTPError as error:
        if error.code in (401, 403):
            raise ApiError(401, "DEEPSEEK_KEY_REJECTED") from None
        raise ApiError(502, "DEEPSEEK_UNAVAILABLE") from None
    except (OSError, URLError, TypeError, KeyError, AttributeError, ValueError):
        raise ApiError(502, "DEEPSEEK_UNAVAILABLE") from None


def setup_server(pairing, ssl_context, port=SETUP_PORT):
    class Handler(BaseHTTPRequestHandler):
        def setup(self):
            super().setup()
            self.connection.settimeout(25)

        def log_message(self, *args):
            pass

        def do_POST(self):
            # 模拟器调试页 ChatSetupActivity 请求 /pair，配对完成后手机保存项目聊天凭据。
            try:
                if self.path != "/pair":
                    raise ApiError(404, "NOT_FOUND")
                if self.headers.get_content_type() != "application/json":
                    raise ApiError(415, "INVALID_REQUEST")
                try:
                    length = int(self.headers.get("Content-Length", "0"))
                    if not 0 < length <= 2048:
                        raise ValueError
                    data = json.loads(self.rfile.read(length).decode("utf-8"))
                except (UnicodeError, ValueError):
                    raise ApiError(400, "INVALID_REQUEST") from None
                token = pairing.pair(self.headers.get("Authorization", ""), data)
                self.reply(200, {"status": "ok", "chat_credential": token})
            except ApiError as error:
                self.reply(error.status, {"error_code": error.code})
            except (TimeoutError, BrokenPipeError, ConnectionResetError):
                pass

        def reply(self, status, value):
            data = encode(value)
            self.send_response(status)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(data)))
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            self.wfile.write(data)

    server = ThreadingHTTPServer(("127.0.0.1", port), Handler)
    try:
        server.socket = ssl_context.wrap_socket(server.socket, server_side=True)
        return server
    except Exception:
        server.server_close()
        raise


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("--openssl", required=True)
    cli.add_argument("--ready-file", required=True, type=Path)
    args = cli.parse_args()
    chat_server = None
    chat_thread = None
    base_url = os.environ.get("DEEPSEEK_BASE_URL", "https://api.deepseek.com")
    model = os.environ.get("DEEPSEEK_MODEL_ID", "deepseek-flash")

    def activate(key):
        nonlocal chat_server, chat_thread
        provider = DeepSeek(key, base_url, model, 35, 512)
        validate_provider(provider, base_url)
        token = secrets.token_urlsafe(32)
        session = LocalSession(session_digest(token), int(time.time()) + LOCAL_SESSION_TTL_SECONDS)
        try:
            server = make_chat_server(CHAT_PORT, ChatApi(session, provider))
        except OSError:
            raise ApiError(503, "CHAT_PORT_BUSY") from None
        try:
            issue_local_session(chat_session_path(), token)
        except (ValueError, OSError):
            server.server_close()
            raise ApiError(500, "SESSION_WRITE_FAILED") from None
        chat_server = server
        chat_thread = threading.Thread(target=server.serve_forever, daemon=True)
        chat_thread.start()
        print(f"Chat API ready on 127.0.0.1:{CHAT_PORT}", flush=True)
        return token

    secret = secrets.token_urlsafe(32)
    with tempfile.TemporaryDirectory(prefix="shixin-pairing-cert-") as directory:
        certificate, key = (Path(directory) / filename for filename in ("cert.pem", "key.pem"))
        subprocess.run([args.openssl, "req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "1",
                        "-subj", "/CN=127.0.0.1", "-addext", "subjectAltName=IP:127.0.0.1",
                        "-keyout", str(key), "-out", str(certificate)], check=True,
                       stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=30)
        context = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        context.minimum_version = ssl.TLSVersion.TLSv1_2
        context.load_cert_chain(certificate, key)
        pin = hashlib.sha256(ssl.PEM_cert_to_DER_cert(certificate.read_text(encoding="ascii"))).hexdigest()
        pairing = Pairing(secret, activate)
        with setup_server(pairing, context) as setup:
            thread = threading.Thread(target=setup.serve_forever, daemon=True)
            thread.start()
            file = args.ready_file.with_suffix(".new")
            file.write_bytes(encode({"secret": secret, "pin": pin}))
            file.replace(args.ready_file)
            try:
                if pairing.used.wait(SETUP_SECONDS):
                    setup.shutdown()
                    chat_thread.join()
            finally:
                setup.shutdown()
                if chat_server:
                    chat_server.shutdown()
                    chat_server.server_close()


if __name__ == "__main__":
    main()
