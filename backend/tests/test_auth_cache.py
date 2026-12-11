import base64
import json
import time
import unittest
from unittest.mock import patch

from services import auth_cache


def jwt(exp):
    body = base64.urlsafe_b64encode(json.dumps({"exp": exp}).encode()).decode().rstrip("=")
    return f"header.{body}.signature"


class AuthCacheTests(unittest.TestCase):
    def setUp(self):
        auth_cache._entries.clear()

    def test_verified_token_is_remembered_briefly(self):
        token = jwt(time.time() + 3600)
        self.assertIsNone(auth_cache.lookup(token))
        auth_cache.remember(token, "user-1")
        self.assertEqual(auth_cache.lookup(token), "user-1")
        with patch.object(auth_cache.time, "time", return_value=time.time() + auth_cache.TTL_S + 1):
            self.assertIsNone(auth_cache.lookup(token))

    def test_never_outlives_the_token(self):
        soon = jwt(time.time() + 5)
        auth_cache.remember(soon, "user-1")
        with patch.object(auth_cache.time, "time", return_value=time.time() + 6):
            self.assertIsNone(auth_cache.lookup(soon))
        expired = jwt(time.time() - 1)
        auth_cache.remember(expired, "user-1")
        self.assertIsNone(auth_cache.lookup(expired))

    def test_tokens_are_not_stored_in_clear(self):
        token = jwt(time.time() + 3600)
        auth_cache.remember(token, "user-1")
        self.assertNotIn(token, auth_cache._entries)

    def test_opaque_tokens_still_work(self):
        auth_cache.remember("u1", "u1")
        self.assertEqual(auth_cache.lookup("u1"), "u1")


if __name__ == "__main__":
    unittest.main()
