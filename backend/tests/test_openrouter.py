"""Muse Ember on OpenRouter first, Groq as the fallback (docs/openrouter-free.md)."""
import asyncio
import json
import os
import unittest
from datetime import datetime, timedelta, timezone
from unittest.mock import AsyncMock, patch

import httpx

for name in ("SUPABASE_URL", "SUPABASE_ANON_KEY", "SUPABASE_SERVICE_ROLE_KEY", "GROQ_TEXT_API_KEY",
             "GROQ_VISION_API_KEY", "JINA_API_KEY", "TAVILY_API_KEY"):
    os.environ.setdefault(name, "https://fixtures.invalid" if name == "SUPABASE_URL" else "fixture")

from config import settings  # noqa: E402
from services import ai_keys, openrouter, summarizer, vision  # noqa: E402

KEYS = ai_keys.KeySet("free", "gsk_fixture", "gsk_fixture", None, None, "u1")


def reply(content, status=200, finish="stop", headers=None):
    body = {"choices": [{"message": {"content": content}, "finish_reason": finish}]}
    return httpx.Response(status, json=body if status == 200 else {"error": "x"}, headers=headers or {})


class FakeClient:
    """httpx.AsyncClient that hands back queued responses and records request bodies."""

    def __init__(self, responses):
        self.responses, self.bodies = list(responses), []

    def __call__(self, **kwargs):
        return self

    async def __aenter__(self):
        return self

    async def __aexit__(self, *exc):
        return False

    async def post(self, url, json=None, headers=None):
        self.bodies.append(json)
        item = self.responses.pop(0)
        if isinstance(item, Exception):
            raise item
        return item


class OpenRouterBase(unittest.TestCase):
    def setUp(self):
        openrouter._paused_until = 0.0
        for attr, value in (("openrouter_api_key", "sk-or-fixture-key-1234"),
                            ("openrouter_until", datetime.now(timezone.utc) + timedelta(days=1))):
            p = patch.object(settings, attr, value)
            p.start()
            self.addCleanup(p.stop)

    def run_job(self, coro_fn, responses):
        fake = FakeClient(responses)

        async def go():
            with ai_keys.using(KEYS), patch.object(openrouter.httpx, "AsyncClient", fake):
                return await coro_fn()
        return asyncio.run(go()), fake


class Chat(OpenRouterBase):
    def test_off_without_a_key_outside_the_window_or_outside_a_job(self):
        msgs = [{"role": "user", "content": "hi"}]
        with patch.object(settings, "openrouter_api_key", ""):
            self.assertIsNone(self.run_job(lambda: openrouter.chat(msgs, 10), [])[0])
        with patch.object(settings, "openrouter_until", datetime.now(timezone.utc) - timedelta(minutes=1)):
            self.assertIsNone(self.run_job(lambda: openrouter.chat(msgs, 10), [])[0])
        self.assertFalse(openrouter.active())  # no job chose its keys

    def test_answers_and_leaves_room_for_reasoning(self):
        text, fake = self.run_job(lambda: openrouter.chat([{"role": "user", "content": "hi"}], 300,
                                                          temperature=0.2, reasoning_effort="low"), [reply("hello")])
        self.assertEqual(text, "hello")
        body = fake.bodies[0]
        self.assertEqual(body["model"], settings.openrouter_model)
        self.assertEqual(body["max_tokens"], 300 + openrouter.REASONING_ROOM)
        self.assertEqual(body["reasoning"], {"effort": "low"})

    def test_json_mode_unwraps_a_fenced_object_and_refuses_anything_else(self):
        msgs = [{"role": "user", "content": "hi"}]
        text, _ = self.run_job(lambda: openrouter.chat(msgs, 10, json_mode=True), [reply('```json\n{"a": 1}\n```')])
        self.assertEqual(json.loads(text), {"a": 1})
        for bad in ("not json", "[1, 2]"):
            self.assertIsNone(self.run_job(lambda: openrouter.chat(msgs, 10, json_mode=True), [reply(bad)])[0])

    def test_cut_off_errors_and_timeouts_fall_back(self):
        msgs = [{"role": "user", "content": "hi"}]
        for item in (reply("{", finish="length"), reply("", status=500), httpx.ReadTimeout("slow")):
            self.assertIsNone(self.run_job(lambda: openrouter.chat(msgs, 10), [item])[0])
        self.assertTrue(openrouter._paused_until == 0.0)  # none of those pause it

    def test_rate_limit_pauses_until_the_reset_time(self):
        reset = int((openrouter._now() + 600) * 1000)
        msgs = [{"role": "user", "content": "hi"}]
        result, _ = self.run_job(lambda: openrouter.chat(msgs, 10),
                                 [reply("", status=429, headers={"X-RateLimit-Reset": str(reset)})])
        self.assertIsNone(result)
        self.assertAlmostEqual(openrouter._paused_until, reset / 1000, delta=2)
        _, fake = self.run_job(lambda: openrouter.chat(msgs, 10), [])
        self.assertEqual(fake.bodies, [])  # paused: not asked at all


class Summaries(OpenRouterBase):
    def test_complete_json_uses_openrouter_then_groq_when_it_fails(self):
        groq = AsyncMock()
        groq.chat.completions.create.return_value = reply_obj('{"from": "groq"}')
        kwargs = dict(model="openai/gpt-oss-120b", messages=[{"role": "user", "content": "x"}],
                      response_format={"type": "json_object"}, max_tokens=100)
        with patch.object(ai_keys, "groq_text", return_value=groq):
            data, _ = self.run_job(lambda: summarizer.complete_json(**kwargs), [reply('{"from": "ember"}')])
            self.assertEqual(data, {"from": "ember"})
            groq.chat.completions.create.assert_not_called()
            data, _ = self.run_job(lambda: summarizer.complete_json(**kwargs), [reply("", status=503)])
            self.assertEqual(data, {"from": "groq"})
            self.assertEqual(groq.chat.completions.create.call_args.kwargs["model"], "openai/gpt-oss-120b")


def reply_obj(content):
    from types import SimpleNamespace as NS
    return NS(choices=[NS(message=NS(content=content))])


class Frames(OpenRouterBase):
    FRAMES = [{"index": i, "timestamp_seconds": float(i * 3), "path": f"f{i}.jpg"} for i in range(3)]

    def test_parse_together(self):
        good = json.dumps({"frames": [{"frame": n, "text": t, "scene": f"scene {n}"}
                                      for n, t in ((1, "SALE | 50%"), (2, "NONE"), (3, ""))]})
        parsed = vision.parse_together(good, self.FRAMES)
        self.assertEqual([p["description"] for p in parsed], ["scene 1", "scene 2", "scene 3"])
        self.assertEqual([p["ocr_text"] for p in parsed], ["SALE | 50%", "", ""])
        self.assertEqual(parsed[2]["timestamp_seconds"], 6.0)
        unnumbered = json.dumps({"frames": [{"text": "", "scene": "s"}] * 3})
        self.assertEqual(len(vision.parse_together(unnumbered, self.FRAMES)), 3)
        for bad in (json.dumps({"frames": [{"frame": 1, "scene": "s"}] * 2}),               # too few
                    json.dumps({"frames": [{"frame": n, "scene": "s"} for n in (2, 1, 3)]}),  # out of order
                    json.dumps({"frames": [{"frame": n, "scene": ""} for n in (1, 2, 3)]}),   # nothing seen
                    '{"other": 1}'):
            self.assertIsNone(vision.parse_together(bad, self.FRAMES))

    def test_all_frames_in_one_call_else_groq_frame_by_frame(self):
        good = json.dumps({"frames": [{"frame": n, "text": "", "scene": f"s{n}"} for n in (1, 2, 3)]})
        groq_frame = AsyncMock(side_effect=lambda f: {**f, "description": "groq", "ocr_text": ""})
        with patch.object(vision, "_encode_image", return_value="AAAA"), \
                patch.object(vision, "_groq_frame", groq_frame), \
                patch.object(vision.asyncio, "sleep", AsyncMock()):
            frames, fake = self.run_job(lambda: vision.analyze_frames(self.FRAMES), [reply(good)])
            self.assertEqual([f["description"] for f in frames], ["s1", "s2", "s3"])
            self.assertEqual(len(fake.bodies), 1)
            images = [c for c in fake.bodies[0]["messages"][0]["content"] if c["type"] == "image_url"]
            self.assertEqual(len(images), 3)
            groq_frame.assert_not_called()

            frames, _ = self.run_job(lambda: vision.analyze_frames(self.FRAMES), [reply('{"frames": []}')])
            self.assertEqual([f["description"] for f in frames], ["groq"] * 3)


if __name__ == "__main__":
    unittest.main()
