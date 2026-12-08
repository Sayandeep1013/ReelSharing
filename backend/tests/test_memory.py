import unittest
from datetime import datetime, timedelta, timezone

from services.memory import advance_visit, build_recap, normalize_actions, normalize_intent, summary_chunk_text

NOW = datetime(2026, 12, 8, 12, 0, tzinfo=timezone.utc)


def note(nid, days_ago, **extra):
    return {
        "id": nid, "title": nid, "category": "Cooking", "status": "done", "user_state": "new",
        "open_count": 0, "next_actions": [], "intent": "try", "remind_at": None,
        "created_at": (NOW - timedelta(days=days_ago)).isoformat(), "note_tags": [], **extra,
    }


class VisitTests(unittest.TestCase):
    def test_first_visit_has_no_since(self):
        since, row = advance_visit(None, NOW)
        self.assertIsNone(since)
        self.assertEqual(row["last_seen_at"], NOW.isoformat())

    def test_refresh_within_session_keeps_the_same_since(self):
        previous = NOW - timedelta(days=2)
        memory = {"last_seen_at": (NOW - timedelta(minutes=5)).isoformat(), "previous_visit_at": previous.isoformat()}
        since, _ = advance_visit(memory, NOW)
        self.assertEqual(since, previous)

    def test_new_visit_starts_from_last_activity(self):
        last = NOW - timedelta(hours=7)
        since, row = advance_visit({"last_seen_at": last.isoformat(), "previous_visit_at": None}, NOW)
        self.assertEqual(since, last)
        self.assertEqual(row["previous_visit_at"], last.isoformat())


class NormalizeTests(unittest.TestCase):
    def test_intent_falls_back_to_reference(self):
        self.assertEqual(normalize_intent(" TRY "), "try")
        self.assertEqual(normalize_intent("conquer"), "reference")
        self.assertEqual(normalize_intent(None), "reference")

    def test_actions_are_trimmed_deduplicated_and_capped(self):
        actions = normalize_actions(["Cook it", "  cook   IT ", {"text": "Buy oats"}, "", 3] + [f"a{i}" for i in range(9)])
        self.assertEqual([a["text"] for a in actions][:2], ["Cook it", "Buy oats"])
        self.assertEqual(len(actions), 5)
        self.assertTrue(all(a["done"] is False and a["source"] == "ai" and a["id"] for a in actions))
        self.assertEqual(normalize_actions("not a list"), [])

    def test_summary_chunk_combines_fields(self):
        text = summary_chunk_text({"title": "Pasta", "category": "Cooking", "summary": "Quick dinner", "key_points": ["Boil", 3]})
        self.assertEqual(text, "Pasta\nCooking\nQuick dinner\nBoil")


class RecapTests(unittest.TestCase):
    def test_since_last_visit_todos_resurfacing_and_reminders(self):
        since = NOW - timedelta(days=1)
        notes = [
            note("fresh", 0.2, next_actions=[{"id": "a1", "text": "Cook it", "done": False}]),
            note("old-unopened", 10),
            note("old-opened", 9, user_state="opened", open_count=2,
                 next_actions=[{"id": "a2", "text": "Done already", "done": True}]),
            note("archived", 8, user_state="archived", next_actions=[{"id": "a3", "text": "Hidden", "done": False}]),
            note("reminder", 5, user_state="opened", open_count=1, remind_at=(NOW - timedelta(hours=1)).isoformat()),
            note("processing", 0.1, status="summarizing", intent=None),
        ]
        recap = build_recap(notes, since, NOW)
        self.assertFalse(recap["first_visit"])
        self.assertEqual([n["id"] for n in recap["new_saves"]], ["processing", "fresh"])
        self.assertEqual([(a["note"]["id"], a["action"]["id"]) for a in recap["open_actions"]], [("fresh", "a1")])
        self.assertEqual([n["id"] for n in recap["resurface"]], ["old-unopened"])
        self.assertEqual([n["id"] for n in recap["due_reminders"]], ["reminder"])
        self.assertEqual(recap["totals"]["processing"], 1)
        self.assertIn("Since your last visit you saved 2 reels", recap["headline"])
        self.assertIn("1 reminder due", recap["headline"])

    def test_first_visit_and_empty_vault(self):
        self.assertTrue(build_recap([note("a", 1)], None, NOW)["first_visit"])
        self.assertIn("empty", build_recap([], None, NOW)["headline"])
        self.assertIn("Nothing new", build_recap([note("a", 3)], NOW - timedelta(hours=1), NOW)["headline"])


if __name__ == "__main__":
    unittest.main()
