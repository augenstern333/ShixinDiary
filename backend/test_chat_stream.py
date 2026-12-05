from io import BytesIO
import json
import secrets
import threading
import unittest
from unittest.mock import Mock
from urllib.error import HTTPError
from urllib.request import Request, urlopen
from uuid import uuid4

from chat_api import ApiError, ChatApi, DeepSeek, make_chat_server


def sse(*events, done=True):
    body = b"".join(b"data: " + json.dumps(event).encode() + b"\n\n" for event in events)
    return BytesIO(body + (b"data: [DONE]\n\n" if done else b""))


class ProviderStreamingTest(unittest.TestCase):
    def provider(self, response):
        provider = DeepSeek("test-key", "https://example.test", "test-model", 2, 64)
        provider.opener.open = Mock(return_value=response)
        return provider

    def test_utf8_deltas_complete_and_payload_uses_streaming(self):
        provider = self.provider(sse(
            {"model": "actual", "choices": [{"delta": {"content": "喵，"}, "finish_reason": None}]},
            {"model": "actual", "choices": [{"delta": {"content": "我在。"}, "finish_reason": "stop"}]}))
        received = []
        self.assertEqual(("喵，我在。", "actual"), provider.stream([], received.append))
        self.assertEqual(["喵，", "我在。"], received)
        self.assertTrue(json.loads(provider.opener.open.call_args.args[0].data)["stream"])

    def test_truncated_or_filtered_stream_never_becomes_success(self):
        for reason, done, expected in ((None, False, "STREAM_INTERRUPTED"),
                                       ("content_filter", True, "CONTENT_FILTERED")):
            provider = self.provider(sse({"model": "actual", "choices": [
                {"delta": {"content": "partial"}, "finish_reason": reason}]}, done=done))
            with self.assertRaises(ApiError) as failure:
                provider.stream([], lambda _: None)
            self.assertEqual(expected, failure.exception.code)


class StreamingHttpTest(unittest.TestCase):
    def setUp(self):
        self.token = secrets.token_urlsafe(32)
        self.provider = Mock(spec=["stream", "validate", "model_id"])
        self.provider.model_id = "fixture"
        def stream(messages, emit):
            emit("hello ")
            emit("cat")
            return "hello cat", "fixture"
        self.provider.stream.side_effect = stream
        self.api = ChatApi(self.token, self.provider)
        self.server = make_chat_server(0, self.api)
        self.worker = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.worker.start()
        self.body = dict(request_id=str(uuid4()), session_id=str(uuid4()), message="test", recent_messages=[])

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        self.worker.join()

    def post(self, path="/api/v1/agent/chat", token=None):
        request = Request(f"http://127.0.0.1:{self.server.server_port}{path}",
                          data=json.dumps(self.body).encode(), headers={"Content-Type": "application/json",
                          "Accept": "text/event-stream", "Authorization": "Bearer " + (token or self.token)})
        return urlopen(request, timeout=5)

    def test_stream_and_cached_retry_have_one_provider_call(self):
        with self.post() as response:
            events = [json.loads(line[6:]) for line in response.read().splitlines() if line.startswith(b"data: ")]
        self.assertEqual(["delta", "delta", "complete"], [e["type"] for e in events])
        self.assertEqual("hello cat", events[-1]["reply"])
        with self.post() as response:
            self.assertIn(b'"type":"complete"', response.read())
        self.assertEqual(1, self.provider.stream.call_count)

    def test_stream_error_is_not_cached_and_retry_can_succeed(self):
        original = self.provider.stream.side_effect
        self.provider.stream.side_effect = ApiError(503, "BALANCE_INSUFFICIENT")
        with self.post() as response:
            event = json.loads(response.read().split(b"data: ")[1])
        self.assertEqual("error", event["type"])
        self.assertEqual("BALANCE_INSUFFICIENT", event["error_code"])
        self.assertFalse(self.api.cache)
        self.assertFalse(self.api.inflight)
        self.provider.stream.side_effect = original
        with self.post() as response:
            self.assertIn(b'"type":"complete"', response.read())

    def test_authentication_precedes_stream_and_connection_checks_provider(self):
        with self.assertRaises(HTTPError) as rejected:
            self.post(token="invalid")
        self.assertEqual(401, rejected.exception.code)
        self.provider.stream.assert_not_called()
        with self.post(path="/api/v1/agent/connection") as response:
            self.assertEqual("ok", json.load(response)["status"])
        self.provider.validate.assert_called_once()
