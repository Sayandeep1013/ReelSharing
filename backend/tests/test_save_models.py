"""Saving on the user's own keys with the models they picked (docs/model-picking.md)."""
import asyncio
import json
import os
import unittest
from types import SimpleNamespace as NS
from unittest.mock import AsyncMock, patch

import httpx

for name in ("SUPABASE_URL", "SUPABASE_ANON_KEY", "SUPABASE_SERVICE_ROLE_KEY", "GROQ_TEXT_API_KEY",
             "GROQ_VISION_API_KEY", "JINA_API_KEY", "TAVILY_API_KEY"):
    os.environ.setdefault(name, "https://fixtures.invalid" if name == "SUPABASE_URL" else "fixture")

from services import ai_keys, save_models, summarizer, vision  # noqa: E402
from services.save_models import Trouble  # noqa: E402

OWN = ai_keys.KeySet("own", "gsk_main", "gsk_vision", None, None, "u1",
                     {"groq": "gsk_main", "openrouter": "sk-or", "anthropic": "sk-ant"})


class Db:
    """Just enough Supabase for save_models: ai_settings, ai_rests and the two spend calls."""

    def __init__(self, settings, rests=()):
        self.settings, self.rests, self.calls = settings, list(rests), []

    def table(self, name):
        db = self
        query = NS()
        query.select = query.eq = query.gt = query.limit = lambda *a, **k: query
        if name == "ai_settings":
            query.execute = lambda: NS(data=[{"settings": db.settings}])
        else:
            query.execute = lambda: NS(data=db.rests)

            def upsert(row):
                db.calls.append(("rest", row["route"], row["reason"]))
                return NS(execute=lambda: NS(data=None))
            query.upsert = upsert
        return query

    def rpc(self, name, params):
        self.calls.append((name, params))
        data = "2026-12-01" if name == "reserve_ai_spend" and params["p_amount"] <= params["p_limit"] else None
        return NS(execute=lambda: NS(data=data))


GROQ = {"provider": "groq", "model": "openai/gpt-oss-120b", "name": "GPT-OSS 120B"}
HAIKU = {"provider": "anthropic", "model": "claude-haiku-5-5", "name": "Claude Haiku 5.5", "price": {"in": 0.1, "out": 0.5}}
EMBER = {"provider": "openrouter", "model": "meta/muse-ember-1.1:free", "name": "Muse Ember 1.1"}
MSGS = [{"role": "user", "content": "x" * 300}]


def run(coro):
    async def go():
        with ai_keys.using(OWN):
            return await coro
    return asyncio.run(go())


class Rotation(unittest.TestCase):
    def setUp(self):
        self.flags = []
        p = patch.object(ai_keys, "flag_key", lambda *a: self.flags.append(a[:3]))
        p.start()
        self.addCleanup(p.stop)

    def with_db(self, settings, rests=()):
        db = Db(settings, rests)
        p = patch.object(save_models, "supabase", db)
        p.start()
        self.addCleanup(p.stop)
        return db

    def test_nothing_picked_for_summaries_asks_for_a_pick(self):
        self.with_db({})
        with self.assertRaises(ai_keys.KeyProblem) as caught:
            run(save_models.complete(MSGS, 100))
        self.assertEqual(caught.exception.code, ai_keys.NEEDS_KEY)
        self.assertIn("Pick a model for summaries", str(caught.exception))

    def test_a_limit_rests_that_pick_and_the_next_one_answers(self):
        db = self.with_db({"saving": {"text": [GROQ, EMBER]}})
        call = AsyncMock(side_effect=[Trouble(429, "slow down", 90), ('{"a": 1}', 10, 5)])
        with patch.object(save_models, "call", call):
            self.assertEqual(json.loads(run(save_models.complete(MSGS, 100, json_mode=True))), {"a": 1})
        self.assertEqual([c.args[:3] for c in call.call_args_list],
                         [("groq", "gsk_main", "openai/gpt-oss-120b"), ("openrouter", "sk-or", "meta/muse-ember-1.1:free")])
        self.assertIn(("rest", "groq:save:openai/gpt-oss-120b", "limit"), db.calls)

    def test_a_resting_pick_is_skipped_and_all_limited_says_so(self):
        far = "2999-01-01T00:00:00+00:00"
        self.with_db({"saving": {"text": [GROQ]}}, rests=[{"route": "groq:save:openai/gpt-oss-120b", "until": far}])
        call = AsyncMock()
        with patch.object(save_models, "call", call), self.assertRaises(ai_keys.KeyProblem) as caught:
            run(save_models.complete(MSGS, 100))
        call.assert_not_called()
        self.assertEqual(caught.exception.code, ai_keys.KEY_LIMITED)

    def test_paid_picks_need_a_limit_and_their_cost_is_settled(self):
        db = self.with_db({"saving": {"text": [HAIKU]}})
        with patch.object(save_models, "call", AsyncMock(return_value=("ok", 1000, 200))), \
                self.assertRaises(RuntimeError):
            run(save_models.complete(MSGS, 100))   # no monthly limit: skipped
        db.settings["limits"] = {"anthropic": 1}
        with patch.object(save_models, "call", AsyncMock(return_value=("ok", 1000, 200))):
            self.assertEqual(run(save_models.complete(MSGS, 100)), "ok")
        reserve = next(p for n, p in db.calls if n == "reserve_ai_spend")
        settle = next(p for n, p in db.calls if n == "settle_ai_spend")
        self.assertEqual(reserve["p_provider"], "anthropic")
        self.assertAlmostEqual(settle["p_actual"], (1000 * 0.1 + 200 * 0.5) / 1e6, places=6)
        self.assertEqual((settle["p_tokens_in"], settle["p_tokens_out"]), (1000, 200))

    def test_a_refused_key_is_flagged_and_bad_json_moves_on(self):
        self.with_db({"saving": {"text": [GROQ, EMBER, {**GROQ, "model": "other"}]}})
        call = AsyncMock(side_effect=[Trouble(401, "bad key"), ("not json", 5, 5), ('{"ok": true}', 5, 5)])
        with patch.object(save_models, "call", call):
            self.assertEqual(json.loads(run(save_models.complete(MSGS, 100, json_mode=True))), {"ok": True})
        self.assertEqual(self.flags, [("u1", "groq", ai_keys.KEY_REJECTED)])

    def test_summaries_on_own_keys_go_through_the_picks(self):
        self.with_db({"saving": {"text": [EMBER]}})
        groq = AsyncMock()
        with patch.object(save_models, "call", AsyncMock(return_value=('{"from": "pick"}', 1, 1))), \
                patch.object(ai_keys, "groq_text", return_value=groq):
            data = run(summarizer.complete_json(model="ignored", messages=MSGS, response_format={"type": "json_object"}))
        self.assertEqual(data, {"from": "pick"})
        groq.chat.completions.create.assert_not_called()


class Frames(unittest.TestCase):
    FRAMES = [{"index": i, "timestamp_seconds": float(i), "path": f"f{i}.jpg"} for i in range(2)]

    def setUp(self):
        for target, value in ((vision, "_encode_image"), (vision.asyncio, "sleep")):
            p = patch.object(target, value, return_value="AAAA") if value == "_encode_image" else patch.object(target, value, AsyncMock())
            p.start()
            self.addCleanup(p.stop)

    def test_groq_reads_frame_by_frame_on_the_vision_key_others_all_at_once(self):
        db = Db({"saving": {"vision": [{"provider": "groq", "model": "qwen/qwen3.8-27b", "name": "Q"}]}})
        call = AsyncMock(side_effect=[("TEXT: SALE\nSCENE: a shop", 1, 1), ("TEXT: NONE\nSCENE: a street", 1, 1)])
        with patch.object(save_models, "supabase", db), patch.object(save_models, "call", call):
            frames = run(vision.analyze_frames(self.FRAMES))
        self.assertEqual([(f["ocr_text"], f["description"]) for f in frames], [("SALE", "a shop"), ("", "a street")])
        self.assertEqual(call.call_args_list[0].args[1], "gsk_vision")

        db = Db({"saving": {"vision": [EMBER]}})
        reply = json.dumps({"frames": [{"frame": 1, "text": "", "scene": "one"}, {"frame": 2, "text": "HI", "scene": "two"}]})
        call = AsyncMock(return_value=(reply, 1, 1))
        with patch.object(save_models, "supabase", db), patch.object(save_models, "call", call):
            frames = run(vision.analyze_frames(self.FRAMES))
        self.assertEqual([f["description"] for f in frames], ["one", "two"])
        self.assertEqual(call.await_count, 1)

    def test_no_vision_pick_saves_without_reading_frames(self):
        with patch.object(save_models, "supabase", Db({"saving": {"text": [GROQ]}})):
            frames = run(vision.analyze_frames(self.FRAMES))
        self.assertEqual([f["description"] for f in frames], ["", ""])


class Calls(unittest.TestCase):
    def post(self, provider, response, **kwargs):
        sent = {}

        class Client:
            def __init__(self, **_):
                pass

            async def __aenter__(self):
                return self

            async def __aexit__(self, *exc):
                return False

            async def post(self, url, json=None, headers=None):
                sent.update(url=url, body=json, headers=headers)
                return response

        with patch.object(save_models.httpx, "AsyncClient", Client):
            result = asyncio.run(save_models.call(provider, "k", "m", kwargs.pop("messages", MSGS), 100, **kwargs))
        return result, sent

    def test_openai_gets_its_own_token_field_and_no_temperature(self):
        ok = httpx.Response(200, json={"choices": [{"message": {"content": "hi"}, "finish_reason": "stop"}],
                                       "usage": {"prompt_tokens": 3, "completion_tokens": 1}})
        result, sent = self.post("openai", ok, temperature=0.2, json_mode=True)
        self.assertEqual(result, ("hi", 3, 1))
        self.assertEqual(sent["body"]["max_completion_tokens"], 100 + save_models.REASONING_ROOM)
        self.assertNotIn("temperature", sent["body"])
        self.assertEqual(sent["body"]["response_format"], {"type": "json_object"})

    def test_claude_gets_its_system_prompt_and_images_its_way(self):
        ok = httpx.Response(200, json={"content": [{"type": "text", "text": "seen"}], "stop_reason": "end_turn",
                                       "usage": {"input_tokens": 9, "output_tokens": 2}})
        messages = [{"role": "system", "content": "be brief"},
                    {"role": "user", "content": [{"type": "image_url", "image_url": {"url": "data:image/jpeg;base64,AAAA"}},
                                                 {"type": "text", "text": "what?"}]}]
        result, sent = self.post("anthropic", ok, messages=messages)
        self.assertEqual(result, ("seen", 9, 2))
        self.assertEqual(sent["body"]["system"], "be brief")
        self.assertEqual(sent["body"]["messages"][0]["content"][0],
                         {"type": "image", "source": {"type": "base64", "media_type": "image/jpeg", "data": "AAAA"}})
        self.assertEqual(sent["headers"]["x-api-key"], "k")

    def test_limits_and_cut_off_replies_are_trouble(self):
        with self.assertRaises(Trouble) as caught:
            self.post("groq", httpx.Response(429, text="slow", headers={"retry-after": "12"}))
        self.assertEqual((caught.exception.status, caught.exception.retry_after), (429, 12.0))
        cut = httpx.Response(200, json={"choices": [{"message": {"content": "{"}, "finish_reason": "length"}]})
        with self.assertRaises(Trouble) as caught:
            self.post("mistral", cut)
        self.assertEqual(caught.exception.status, 0)


if __name__ == "__main__":
    unittest.main()
