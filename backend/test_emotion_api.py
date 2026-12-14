from concurrent.futures import ThreadPoolExecutor
import hashlib
import json
import secrets
from pathlib import Path
import tempfile
import threading
import unittest
import uuid
from urllib.error import HTTPError
from urllib.request import Request, urlopen

from unittest.mock import patch

from emotion_api import ApiError, EmotionApi, LOCAL_SESSION_TTL_SECONDS, issue_local_session, load_local_session, make_server


class EmotionApiTest(unittest.TestCase):
    def setUp(self):
        self.token = secrets.token_urlsafe(24)
        self.calls = []
        def predict(text):
            self.calls.append(text)
            return dict(model_version="test", status="predicted", primary_emotion="joy",
                        confidence=0.8, display_name="喜悦")
        self.api = EmotionApi(self.token, predict)
        self.server = make_server("127.0.0.1", 0, self.api)
        self.thread = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.thread.start()
        self.text = "今天好开心"
        self.data = dict(request_id=str(uuid.uuid4()), diary_id=str(uuid.uuid4()),
                         content_version=1, text=self.text,
                         content_hash=hashlib.sha256(self.text.encode()).hexdigest())

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        self.thread.join()

    def post(self, token=None, **changes):
        data = dict(self.data, **changes)
        req = Request(f"http://127.0.0.1:{self.server.server_port}/api/v1/analysis/emotion",
                      data=json.dumps(data, ensure_ascii=False).encode(), headers={
                          "Authorization": f"Bearer {token or ''}", "Content-Type": "application/json"})
        try:
            response = urlopen(req, timeout=5)
        except HTTPError as error:
            response = error
        with response:
            return response.status, json.load(response)

    def test_limits_auth_identity_and_idempotency(self):
        self.assertEqual(401, self.post()[0])
        self.assertEqual(400, self.post(self.token, text="changed")[0])
        first = self.post(self.token)
        self.assertEqual(200, first[0])
        self.assertEqual(self.data["content_hash"], first[1]["content_hash"])
        self.assertEqual("joy", first[1]["primary_emotion"])
        self.assertEqual(first, self.post(self.token))
        self.assertEqual(409, self.post(self.token, content_version=2)[0])
        self.assertEqual(1, len(self.calls))

    def test_empty_large_and_invalid_no_label(self):
        self.assertEqual(400, self.post(self.token, text=" ")[0])
        self.assertEqual(413, self.post(self.token, text="中"*50000)[0])
        self.api.predict = lambda _: dict(model_version="test", status="uncertain", primary_emotion="joy",
                                         display_name="暂时无法判断", confidence=0.2)
        self.assertEqual(502, self.post(self.token)[0])

    def test_rate_limit_uses_retry_after(self):
        self.api.requests_per_minute = 1
        self.assertEqual(200, self.post(self.token)[0])
        self.assertEqual(429, self.post(self.token, request_id=str(uuid.uuid4()))[0])

    def test_busy_request_can_retry_after_inflight_slot_is_released(self):
        started = threading.Event()
        release = threading.Event()
        predict = self.api.predict

        def slow_predict(text):
            started.set()
            if not release.wait(5):
                raise AssertionError("Test did not release the inflight request")
            return predict(text)

        self.api.predict = slow_predict
        self.api.max_inflight = 1
        waiting_id = str(uuid.uuid4())
        with ThreadPoolExecutor(max_workers=1) as executor:
            first = executor.submit(self.post, self.token)
            try:
                self.assertTrue(started.wait(5))
                self.assertEqual(
                    (503, {"error": "MODEL_BUSY"}),
                    self.post(self.token, request_id=waiting_id),
                )
            finally:
                release.set()
            self.assertEqual(200, first.result(timeout=5)[0])
        self.assertEqual(200, self.post(self.token, request_id=waiting_id)[0])
        self.assertEqual([self.text, self.text], self.calls)

    def test_connection_accepts_the_configured_bilingual_version(self):
        version = "emotion_diary_en_zh_v1"
        self.api.health = lambda: {"model_version": version}
        health = f"http://127.0.0.1:{self.server.server_port}/api/v1/health"
        with self.assertRaises(HTTPError) as wrong_version:
            urlopen(health, timeout=5)
        self.assertEqual(503, wrong_version.exception.code)
        self.api.model_version = version
        with urlopen(health, timeout=5) as response:
            self.assertEqual(version, json.load(response)["emotion_model"])
        request = Request(
            f"http://127.0.0.1:{self.server.server_port}/api/v1/analysis/connection",
            method="POST", headers={"Authorization": f"Bearer {self.token}"},
        )
        with urlopen(request, timeout=5) as response:
            self.assertEqual(version, json.load(response)["emotion_model"])


class LocalSessionTest(unittest.TestCase):
    def test_persistent_credential_survives_restart_then_expires(self):
        token = secrets.token_urlsafe(30)
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "local-session.json"
            with patch("emotion_api.time.time", return_value=100):
                issue_local_session(path, token)
            self.assertNotIn(token, path.read_text(encoding="utf-8"))
            with patch("emotion_api.time.time", return_value=100 + LOCAL_SESSION_TTL_SECONDS - 1):
                api = EmotionApi(load_local_session(path), lambda _: None)
                api.authenticate("Bearer " + token)
            with patch("emotion_api.time.time", return_value=100 + LOCAL_SESSION_TTL_SECONDS):
                api = EmotionApi(load_local_session(path), lambda _: None)
                with self.assertRaises(ApiError) as rejected:
                    api.authenticate("Bearer " + token)
                self.assertEqual(401, rejected.exception.status)

    def test_rotation_rejects_old_credential_and_invalid_file_fails_closed(self):
        old, latest = secrets.token_urlsafe(30), secrets.token_urlsafe(30)
        with tempfile.TemporaryDirectory() as directory:
            path = Path(directory) / "local-session.json"
            issue_local_session(path, old)
            issue_local_session(path, latest)
            api = EmotionApi(load_local_session(path), lambda _: None)
            with self.assertRaises(ApiError):
                api.authenticate("Bearer " + old)
            api.authenticate("Bearer " + latest)
            path.write_text('{"sha256":"not-a-digest","expires_at":0}', encoding="utf-8")
            with self.assertRaises(ValueError):
                load_local_session(path)


if __name__ == "__main__":
    unittest.main()
