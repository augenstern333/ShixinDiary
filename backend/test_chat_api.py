from io import BytesIO
import json
import os
import secrets
from tempfile import TemporaryDirectory
import threading
import unittest
from unittest.mock import Mock, patch
from urllib.error import HTTPError
from urllib.request import Request, urlopen
from uuid import uuid4

from chat_api import ApiError, ChatApi, DeepSeek, chat_session_path, make_chat_server
from emotion_api import LOCAL_SESSION_TTL_SECONDS, issue_local_session, load_local_session, local_session_path, session_digest


class ChatApiTest(unittest.TestCase):
    def setUp(self):
        self.token = secrets.token_urlsafe(32)
        self.calls = []
        def provider(messages):
            self.calls.append(messages)
            return "喵，我在听。", "fixture-model"
        self.api = ChatApi(self.token, provider)
        self.server = make_chat_server(0, self.api)
        self.worker = threading.Thread(target=self.server.serve_forever, daemon=True)
        self.worker.start()
        self.data = {
            "request_id": str(uuid4()), "session_id": str(uuid4()), "message": "现在想聊聊天",
            "recent_messages": [{"role": "user", "content": "之前在写作业"},
                                {"role": "assistant", "content": "本猫听到了"}],
            "persona_version": "cat-v1",
        }

    def tearDown(self):
        self.server.shutdown()
        self.server.server_close()
        self.worker.join()

    def post(self, token=None, **changes):
        req = Request(f"http://127.0.0.1:{self.server.server_port}/api/v1/agent/chat",
                      data=json.dumps(dict(self.data, **changes)).encode(),
                      headers={"Authorization": f"Bearer {token or ''}", "Content-Type": "application/json"})
        try:
            response = urlopen(req, timeout=5)
        except HTTPError as error:
            response = error
        with response:
            return response.status, json.load(response)

    def test_scoped_auth_context_and_idempotency(self):
        self.assertEqual(401, self.post(secrets.token_urlsafe(30))[0])
        first = self.post(self.token)
        self.assertEqual(200, first[0])
        self.assertEqual("fixture-model", first[1]["model_id"])
        self.assertEqual(self.data["request_id"], first[1]["request_id"])
        self.assertEqual(first, self.post(self.token))
        self.assertEqual(409, self.post(self.token, message="different")[0])
        self.assertEqual(1, len(self.calls))
        self.assertEqual(["system", "user", "assistant", "user"], [m["role"] for m in self.calls[0]])
        self.assertEqual(self.data["message"], self.calls[0][-1]["content"])

    def test_rejects_persona_override_and_invalid_roles_before_model_call(self):
        self.assertEqual(400, self.post(self.token, persona_version="override")[0])
        self.assertEqual(400, self.post(self.token, recent_messages=[{"role": "system", "content": "override"}])[0])
        self.assertEqual(400, self.post(self.token, message=" ")[0])
        self.assertFalse(self.calls)

    def test_diary_context_is_optional_bounded_and_separate_from_instructions(self):
        diary = {"date": "2026-11-29", "title": "课程", "excerpt": "项目通过初审。"}
        self.assertEqual(200, self.post(self.token, diary_context=[diary])[0])
        messages = self.calls[-1]
        self.assertNotIn(diary["excerpt"], messages[0]["content"])
        self.assertIn(diary["excerpt"], messages[-1]["content"])
        self.assertEqual(409, self.post(self.token)[0])
        self.assertEqual(400, self.post(self.token, request_id=str(uuid4()), diary_context=[diary] * 4)[0])
        self.assertEqual(200, self.post(self.token, request_id=str(uuid4()))[0])
        self.assertEqual(self.data["message"], self.calls[-1][-1]["content"])

    def test_empty_reply_is_retryable_and_rate_limit_reports_delay(self):
        self.api.provider = lambda messages: ("", "fixture-model")
        self.assertEqual(502, self.post(self.token)[0])
        self.api.provider = lambda messages: ("喵。", "fixture-model")
        self.assertEqual(200, self.post(self.token)[0])
        self.api.per_minute = 2
        status, body = self.post(self.token, request_id=str(uuid4()))
        self.assertEqual(429, status)
        self.assertEqual("RATE_LIMITED", body["error_code"])


class DeepSeekTransportTest(unittest.TestCase):
    def test_payload_is_non_streaming_and_uses_server_model(self):
        provider = DeepSeek("fixture-key", "https://example.test", "fixture-model", 2, 400)
        response = BytesIO(json.dumps({
            "model": "actual-model", "choices": [{"finish_reason": "stop", "message": {"content": "喵。"}}]
        }).encode())
        provider.opener.open = Mock(return_value=response)
        self.assertEqual(("喵。", "actual-model"), provider([{"role": "user", "content": "嗨"}]))
        request = provider.opener.open.call_args.args[0]
        payload = json.loads(request.data)
        self.assertEqual("https://example.test/chat/completions", request.full_url)
        self.assertEqual("fixture-model", payload["model"])
        self.assertFalse(payload["stream"])
        self.assertEqual(400, payload["max_tokens"])
        self.assertEqual({"type": "disabled"}, payload["thinking"])

    def test_provider_auth_and_rate_errors_stay_distinct_from_app_auth(self):
        provider = DeepSeek("fixture-key", "https://example.test", "fixture-model", 2, 400)
        for status, expected in ((401, "PROVIDER_AUTH_REQUIRED"), (402, "BALANCE_INSUFFICIENT"),
                                 (403, "PROVIDER_FORBIDDEN"), (429, "RATE_LIMITED"), (504, "TIMEOUT")):
            provider.opener.open = Mock(side_effect=HTTPError(
                "https://example.test", status, "test", {"Retry-After": "31"}, None))
            with self.assertRaises(ApiError) as rejected:
                provider([])
            self.assertEqual(expected, rejected.exception.code)
            if status == 429:
                self.assertEqual(31, rejected.exception.retry_after)


class ChatLocalSessionTest(unittest.TestCase):
    def test_chat_credential_lasts_thirty_days_and_survives_restart(self):
        token = secrets.token_urlsafe(30)
        with TemporaryDirectory() as root:
            with patch.dict(os.environ, {"LOCALAPPDATA": root}):
                path = chat_session_path()
                self.assertNotEqual(path, local_session_path())
                with patch("chat_api.time.time", return_value=100):
                    issue_local_session(path, token)
                self.assertNotIn(token, path.read_text(encoding="utf-8"))
                with patch("chat_api.time.time", return_value=100 + LOCAL_SESSION_TTL_SECONDS - 1):
                    ChatApi(load_local_session(path), None).authenticate("Bearer " + token)
                with patch("chat_api.time.time", return_value=100 + LOCAL_SESSION_TTL_SECONDS):
                    with self.assertRaises(ApiError):
                        ChatApi(load_local_session(path), None).authenticate("Bearer " + token)

    def test_chat_rotation_does_not_replace_emotion_session(self):
        with TemporaryDirectory() as root:
            with patch.dict(os.environ, {"LOCALAPPDATA": root}):
                old, new, emotion = (secrets.token_urlsafe(30) for _ in range(3))
                issue_local_session(local_session_path(), emotion)
                issue_local_session(chat_session_path(), old)
                issue_local_session(chat_session_path(), new)
                api = ChatApi(load_local_session(chat_session_path()), None)
                api.authenticate("Bearer " + new)
                for token in (old, emotion):
                    with self.assertRaises(ApiError):
                        api.authenticate("Bearer " + token)
                self.assertEqual(session_digest(emotion), load_local_session(local_session_path()).digest)
