"""Key handling rules from docs/byok.md that don't need the full pipeline."""
import asyncio
import os
import unittest
from types import SimpleNamespace as NS
from unittest.mock import patch

import httpx

for name in ("SUPABASE_URL", "SUPABASE_ANON_KEY", "SUPABASE_SERVICE_ROLE_KEY", "GROQ_TEXT_API_KEY",
             "GROQ_VISION_API_KEY", "JINA_API_KEY", "TAVILY_API_KEY"):
    os.environ.setdefault(name, "https://fixtures.invalid" if name == "SUPABASE_URL" else "fixture")

from services import ai_keys  # noqa: E402


class Rows:
    """Just enough of the Supabase client for ai_keys: one table read, two RPCs."""

    def __init__(self, keys=(), usage=None, key_rows=()):
        self.keys, self.usage, self.key_rows = list(keys), usage, list(key_rows)

    def rpc(self, name, params):
        return NS(execute=lambda: NS(data=self.keys if name == "get_user_ai_keys" else None))

    def table(self, name):
        rows = {"user_ai_usage": [self.usage] if self.usage else [], "user_ai_keys": self.key_rows}[name]
        query = NS()
        query.select = query.eq = query.limit = lambda *a, **k: query
        query.execute = lambda: NS(data=rows)
        return query


class HttpError(Exception):
    def __init__(self, status):
        self.status_code = status


class KeyRules(unittest.TestCase):
    def test_own_keys_need_a_working_groq_key(self):
        with patch.object(ai_keys, "supabase", Rows([{"provider": "jina", "secret": "jina_x", "status": "ok"}])):
            self.assertIsNone(ai_keys.own_keys("u1"))
        with patch.object(ai_keys, "supabase", Rows([{"provider": "groq", "secret": "gsk_x", "status": "invalid"}])):
            self.assertIsNone(ai_keys.own_keys("u1"))
        stored = [{"provider": "groq", "secret": "gsk_main", "status": "ok"},
                  {"provider": "tavily", "secret": "tvly_x", "status": "invalid"}]
        with patch.object(ai_keys, "supabase", Rows(stored)):
            keys = ai_keys.own_keys("u1")
        self.assertEqual((keys.source, keys.groq, keys.groq_vision), ("own", "gsk_main", "gsk_main"))
        self.assertIsNone(keys.tavily)
        self.assertIsNone(keys.jina)

    def test_provider_errors_become_clear_key_problems(self):
        own = ai_keys.KeySet("own", "g", "g", None, None, "u1")
        free = ai_keys.platform_keys("u1")
        with ai_keys.using(own):
            self.assertEqual(ai_keys.key_problem(HttpError(401), "groq").code, ai_keys.KEY_REJECTED)
            self.assertEqual(ai_keys.key_problem(HttpError(429), "groq").code, ai_keys.KEY_LIMITED)
            self.assertIsNone(ai_keys.key_problem(HttpError(500), "groq"))
            self.assertIsNone(ai_keys.key_problem(ValueError("bad json"), "groq"))
            ai_keys.raise_if_rejected(HttpError(429), "groq")  # a rate limit only degrades a frame
            with self.assertRaises(ai_keys.KeyProblem):
                ai_keys.raise_if_rejected(HttpError(403), "groq")
        with ai_keys.using(free):
            problem = ai_keys.key_problem(HttpError(401), "groq")
            self.assertEqual(problem.code, ai_keys.KEY_LIMITED)  # never blame the user for the app's key
            self.assertIn("free AI", str(problem))

    def test_current_refuses_to_run_without_chosen_keys(self):
        with self.assertRaises(ai_keys.KeyProblem):
            ai_keys.current()

    def test_clean_key(self):
        self.assertEqual(ai_keys.clean_key('  "gsk_abcdefghijklmnop1234"\n'), "gsk_abcdefghijklmnop1234")
        for bad in ("", "short", "gsk_abc defghijklmnop1234"):
            with self.assertRaises(ai_keys.KeyCheckFailed):
                ai_keys.clean_key(bad)

    def test_overview_shows_status_never_the_key(self):
        db = Rows(usage={"free_reels_used": 7},
                  key_rows=[{"provider": "groq", "last4": "1234", "status": "ok", "last_error": None,
                             "verified_at": None}])
        with patch.object(ai_keys, "supabase", db):
            view = ai_keys.overview("u1")
        self.assertEqual(view["mode"], "own")
        self.assertEqual(view["free_reels"], {"used": 5, "limit": 5, "left": 0})
        groq = next(k for k in view["keys"] if k["provider"] == "groq")
        self.assertEqual((groq["set"], groq["last4"], groq["required"]), (True, "1234", True))
        self.assertNotIn("secret", str(view))
        with patch.object(ai_keys, "supabase", Rows(usage={"free_reels_used": 5})):
            self.assertEqual(ai_keys.overview("u2")["mode"], "none")
        with patch.object(ai_keys, "supabase", Rows()):
            self.assertEqual(ai_keys.overview("u3")["mode"], "free")

    def check(self, provider, status, body=""):
        """What saving a key does when the provider answers like this; returns the request it got."""
        seen = []

        def answer(request):
            seen.append(request)
            return httpx.Response(status, text=body)

        real = httpx.AsyncClient
        with patch.object(ai_keys.httpx, "AsyncClient", lambda **kw: real(transport=httpx.MockTransport(answer), **kw)):
            asyncio.run(ai_keys.check_key(provider, "the-key"))
        return seen[0]

    def test_chat_keys_are_checked_against_the_model_they_will_use(self):
        for provider, header, value in (("gemini", "x-goog-api-key", "the-key"), ("anthropic", "x-api-key", "the-key"),
                                        ("openai", "authorization", "Bearer the-key"),
                                        ("openrouter", "authorization", "Bearer the-key"),
                                        ("mistral", "authorization", "Bearer the-key")):
            with self.subTest(provider=provider):
                request = self.check(provider, 200)
                self.assertEqual((request.method, request.headers[header]), ("GET", value))
                self.assertNotIn("the-key", str(request.url))
                for status, body in ((401, ""), (400, "API key not valid. Please pass a valid API key."), (404, ""), (429, ""), (500, "")):
                    with self.assertRaises(ai_keys.KeyCheckFailed):
                        self.check(provider, status, body)
        self.check("openai", 403, "Missing scopes: api.model.read")  # a key that may only chat is fine

    def test_every_provider_tells_the_app_where_it_belongs(self):
        with patch.object(ai_keys, "supabase", Rows()):
            keys = {k["provider"]: k for k in ai_keys.overview("u1")["keys"]}
        self.assertEqual({p for p, k in keys.items() if k["group"] == "chat"}, set(ai_keys._CHAT_CHECKS))
        self.assertEqual({p for p, k in keys.items() if k["paid"]}, {"openrouter", "anthropic", "openai", "mistral"})


if __name__ == "__main__":
    unittest.main()
