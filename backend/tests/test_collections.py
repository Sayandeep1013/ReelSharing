"""Name matching, command checking and the summary retry (docs/collections.md), without a database."""
import asyncio
import json
import os
import unittest
from types import SimpleNamespace as NS
from unittest.mock import patch

for name in ("SUPABASE_URL", "SUPABASE_ANON_KEY", "SUPABASE_SERVICE_ROLE_KEY", "GROQ_TEXT_API_KEY",
             "GROQ_VISION_API_KEY", "JINA_API_KEY", "TAVILY_API_KEY"):
    os.environ.setdefault(name, "https://fixtures.invalid" if name == "SUPABASE_URL" else "fixture")

from services import ai_keys, summarizer  # noqa: E402
from services.collections import (  # noqa: E402
    MAX_OPS, clean_description, clean_emoji, clean_names, clean_operations, find, normalize_name, prompt_rule,
    same_name,
)
from services.content_details import CATEGORY_BY_KIND, SCHEMAS, normalize_category, normalize_details  # noqa: E402


class NameTests(unittest.TestCase):
    def test_normalize(self):
        self.assertEqual(normalize_name('  "#goa    trip"  '), "Goa trip")
        self.assertEqual(normalize_name("#recipes"), "Recipes")
        self.assertEqual(normalize_name("iPhone tips"), "iPhone tips")  # mixed case is kept as written
        self.assertEqual(normalize_name("BBQ"), "BBQ")
        self.assertEqual(normalize_name("3d printing"), "3d printing")
        self.assertEqual(len(normalize_name("x" * 90)), 40)
        self.assertEqual(normalize_name("  \"  \" "), "")
        self.assertEqual(normalize_name(None), "")
        # Control characters and lone surrogates would make Postgres or the JSON encoder fail the
        # same way on every resend of a sync op; whitespace of any kind is a space.
        self.assertEqual(normalize_name("goa\x00 trip\ud800"), "Goa trip")
        self.assertEqual(normalize_name(" goa trip\t\n"), "Goa trip")
        self.assertEqual(normalize_name("\x00\x07"), "")
        self.assertEqual(clean_emoji("\U0001F334\x00"), "\U0001F334")
        self.assertEqual(clean_description("a\x00b\n c  "), "ab c")
        # The phone's CollectionRulesTest checks the same cases.
        self.assertEqual(normalize_name("«Goa» trip"), "Goa» trip")
        self.assertEqual(normalize_name("\U0001F334" * 45), "\U0001F334" * 40)

    def test_same_name(self):
        for a, b in [("Recipe", "Recipes"), ("Recipe", "recipes "), ("Dish", "dishes"), ("Goa trip", "goa  trip"),
                     ("Weeknight dinners", "Weeknight dinner"), ("Blender tricks", "Blendr tricks"), ("#Recipes", "recipe")]:
            with self.subTest(a=a, b=b):
                self.assertTrue(same_name(a, b))
                self.assertTrue(same_name(b, a))
        # Also checked by the phone's CollectionRulesTest, so the phone reuses a collection exactly
        # when the server would merge into it.
        for a, b in [("Movies", "Movie"), ("Bus", "Buses"), ("Wildlife", "Wild life"), ("Blender tips", "Blender trips")]:
            with self.subTest(a=a, b=b):
                self.assertTrue(same_name(a, b))
        for a, b in [("Cooking", "Coding"), ("Goa trip 2025", "Goa trip 2026"), ("Tips", "Trips"),
                     ("Recipes", "Desserts"), ("", ""), (None, "Recipes"), ("Goa trip", "Goa trlp"),
                     ("Gaming", "Games"), ("Gas", "Ga")]:
            with self.subTest(a=a, b=b):
                self.assertFalse(same_name(a, b))

    def test_clean_names_keeps_two_distinct(self):
        self.assertEqual(clean_names(["recipes ", "Recipe", "apple desserts", "Goa"]), ["Recipes", "Apple desserts"])
        self.assertEqual(clean_names("goa trip"), ["Goa trip"])
        self.assertEqual(clean_names([None, 3, " "]), [])
        self.assertEqual(clean_names(None), [])

    def test_find_prefers_an_exact_match(self):
        existing = [{"id": "1", "name": "Recipe"}, {"id": "2", "name": "Recipes"}]
        self.assertEqual(find(existing, "recipes")["id"], "2")
        self.assertEqual(find(existing, "RECIPE")["id"], "1")
        self.assertIsNone(find(existing, "Goa trip"))

    def test_prompt_rule(self):
        self.assertIn("no collections yet", prompt_rule([]))
        rule = prompt_rule([{"name": "Goa trip"}, {"name": "Recipes"}])
        self.assertIn("The user already has these collections: Goa trip, Recipes. Reuse one whenever the save fits", rule)
        self.assertIn("never one video", rule)
        many = [{"name": f"C{i}"} for i in range(80)]
        self.assertIn("Pick only from these", prompt_rule(many))
        self.assertNotIn("C60", prompt_rule(many))  # up to 60 names in the prompt


class CommandCheckTests(unittest.TestCase):
    refs = {"n0": "note-a", "n1": "note-b"}

    def test_operations_are_shape_checked(self):
        ops, skipped = clean_operations([
            {"op": "create", "name": "goa trip", "emoji": "🌴", "description": "  Beaches   and food "},
            {"op": "rename", "collection": "recipes", "name": "weeknight dinners"},
            {"op": "delete", "collection": "Old"},
            {"op": "add", "collection": "Goa trip", "notes": ["n0", "N1", 0, "n99"]},
            {"op": "remove", "collection": "Goa trip", "notes": ["n42"]},
            {"op": "teleport", "collection": "x"},
            {"op": "rename", "collection": "Old"},
            {"op": "delete"},
            "not an object",
        ], self.refs)
        self.assertEqual(ops, [
            {"op": "create", "name": "Goa trip", "emoji": "🌴", "description": "Beaches and food"},
            {"op": "rename", "collection": "Recipes", "name": "Weeknight dinners"},
            {"op": "delete", "collection": "Old"},
            {"op": "add", "collection": "Goa trip", "notes": ["note-a", "note-b"]},
        ])
        self.assertIn("unknown save n99", skipped)
        self.assertIn("unknown save n42", skipped)
        self.assertTrue(any("teleport" in s for s in skipped))
        self.assertTrue(any("without a new name" in s for s in skipped))
        self.assertTrue(any("without a collection" in s for s in skipped))

    def test_at_most_40_operations(self):
        raw = [{"op": "delete", "collection": f"C{i}"} for i in range(MAX_OPS + 5)]
        ops, skipped = clean_operations(raw, {})
        self.assertEqual(len(ops), MAX_OPS)
        self.assertIn(f"only the first {MAX_OPS} changes", skipped)

    def test_garbage(self):
        self.assertEqual(clean_operations(None, self.refs), ([], []))
        self.assertEqual(clean_operations({"op": "delete"}, self.refs), ([], []))
        ops, _ = clean_operations([{"op": "create", "name": "Trip", "emoji": "way too long emoji text"}], {})
        self.assertIsNone(ops[0]["emoji"])


class DetailKindTests(unittest.TestCase):
    def test_new_kinds(self):
        self.assertEqual(SCHEMAS["travel"], ("places", "tips", "best_time", "costs"))
        self.assertEqual(SCHEMAS["product"], ("products", "where_to_buy", "prices", "alternatives"))
        self.assertEqual(SCHEMAS["ideas"], ("ideas", "facts", "explore_next"))
        self.assertEqual(CATEGORY_BY_KIND["travel"], "Travel")
        details = normalize_details({"type": "travel", "fields": {
            "places": [{"text": "Thalassa — Vagator — sunset dinners", "timestamp_seconds": 3}],
        }}, [(3, "Thalassa")])
        self.assertEqual(details["type"], "travel")
        self.assertEqual(normalize_category("Food", details), "Travel")


def reply(text):
    return NS(choices=[NS(message=NS(content=text))])


class ProviderError(Exception):
    def __init__(self, status, message=""):
        super().__init__(message)
        self.status_code = status


class SummaryRetryTests(unittest.TestCase):
    def run_with(self, script):
        calls = []

        async def complete(**kwargs):
            step = script[len(calls)]
            calls.append(kwargs)
            if isinstance(step, Exception):
                raise step
            return step

        with patch.object(summarizer, "_complete", complete), \
                ai_keys.using(ai_keys.KeySet("own", "gsk_x", "gsk_x", None, None, "u1")):
            try:
                return asyncio.run(summarizer.complete_json(model="m", messages=[])), len(calls)
            except Exception as e:
                return e, len(calls)

    def test_bad_replies_are_asked_for_once_more(self):
        good = reply(json.dumps({"title": "ok"}))
        for label, first in [
            ("json_validate_failed", ProviderError(400, "Error code: 400 - {'error': {'code': 'json_validate_failed'}}")),
            ("empty", reply("")),
            ("cut off", reply('{"title": "Ap')),
            ("not an object", reply("[1, 2]")),
        ]:
            with self.subTest(label):
                self.assertEqual(self.run_with([first, good]), ({"title": "ok"}, 2))

    def test_second_bad_reply_fails(self):
        result, calls = self.run_with([reply(""), reply("{")])
        self.assertIsInstance(result, ValueError)
        self.assertEqual(calls, 2)

    def test_key_problems_and_other_errors_are_not_retried(self):
        for status, code in [(401, ai_keys.KEY_REJECTED), (429, ai_keys.KEY_LIMITED)]:
            with self.subTest(status=status):
                result, calls = self.run_with([ProviderError(status), reply("{}")])
                self.assertIsInstance(result, ai_keys.KeyProblem)
                self.assertEqual((result.code, calls), (code, 1))
        result, calls = self.run_with([ProviderError(500, "server error"), reply("{}")])
        self.assertEqual((type(result), calls), (ProviderError, 1))


if __name__ == "__main__":
    unittest.main()
