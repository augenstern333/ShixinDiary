import hashlib
import json
import secrets
import threading
import unittest
import uuid
from urllib.error import HTTPError
from urllib.request import Request, urlopen

from emotion_api import EmotionApi, make_server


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


if __name__ == "__main__":
    unittest.main()
