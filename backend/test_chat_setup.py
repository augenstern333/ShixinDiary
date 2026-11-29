import unittest
from unittest.mock import Mock

from chat_setup import ApiError, Pairing


class ChatSetupTest(unittest.TestCase):
    def test_requires_bootstrap_and_consumes_it_only_on_success(self):
        provider = Mock(side_effect=[ApiError(401, "DEEPSEEK_KEY_REJECTED"), "chat-fixture"])
        setup = Pairing("fixture-bootstrap", provider)
        with self.assertRaises(ApiError) as access:
            setup.pair("Bearer another-token", {"api_key": "fixture-provider-key"})
        self.assertEqual("PAIRING_AUTH_REQUIRED", access.exception.code)
        self.assertEqual(0, provider.call_count)
        with self.assertRaises(ApiError):
            setup.pair("Bearer fixture-bootstrap", {"api_key": "fixture-provider-key"})
        self.assertEqual("chat-fixture", setup.pair("Bearer fixture-bootstrap", {"api_key": "fixture-provider-key"}))
        with self.assertRaises(ApiError) as duplicate:
            setup.pair("Bearer fixture-bootstrap", {"api_key": "fixture-provider-key"})
        self.assertEqual("PAIRING_EXPIRED", duplicate.exception.code)

    def test_expiry_never_calls_provider(self):
        provider = Mock()
        setup = Pairing("fixture-bootstrap", provider, lifetime=0)
        with self.assertRaises(ApiError):
            setup.pair("Bearer fixture-bootstrap", {"api_key": "fixture-provider-key"})
        provider.assert_not_called()
