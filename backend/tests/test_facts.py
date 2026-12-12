"""What a reel's facts keep and drop (docs/reel-facts.md), without a database or an AI."""
import os
import unittest

for name in ("SUPABASE_URL", "SUPABASE_ANON_KEY", "SUPABASE_SERVICE_ROLE_KEY", "GROQ_TEXT_API_KEY",
             "GROQ_VISION_API_KEY", "JINA_API_KEY", "TAVILY_API_KEY"):
    os.environ.setdefault(name, "https://fixtures.invalid" if name == "SUPABASE_URL" else "fixture")

from services.facts import (  # noqa: E402
    MAX_FACTS, MAX_USER_TOPICS, build_prompt, clean_facts, clean_topics, topics_rule,
)
from services.vision import split_reply  # noqa: E402


def fact(kind, name, **fields):
    return {"kind": kind, "name": name, "detail": None, "source": "speech", "timestamp_seconds": None, **fields}


CHESS = {
    "title": "A brutal endgame", "summary": "A rook ending.", "duration_seconds": 45, "metadata": {"description": "wow"},
    "transcript": [{"start": 1, "end": 4, "text": "Look at this rook lift"}],
    "note_frames": [{"timestamp_seconds": 3, "description": "Two men at a board", "ocr_text": "CARLSEN 2839 | NAKAMURA 2802"}],
}
SHADOW_SLAVE = {
    "title": "Shadow Slave review", "duration_seconds": 60, "metadata": {}, "note_frames": [],
    "transcript": [{"start": 2, "text": "Sunny's flaw is that he can't lie"}, {"start": 9, "text": "Nephis burns when she uses her power"}],
}


class FactCleaning(unittest.TestCase):
    def names(self, raw, note):
        return [f["name"] for f in clean_facts(raw, note)]

    def test_players_come_from_on_screen_text_and_invented_ones_are_dropped(self):
        raw = [fact("person", "Magnus Carlsen", source="screen", timestamp_seconds=3),
               fact("person", "Hikaru Nakamura", source="screen"), fact("person", "Viswanathan Anand")]
        self.assertEqual(self.names(raw, CHESS), ["Magnus Carlsen", "Hikaru Nakamura"])
        # With no names said or shown, nobody is named: a description alone proves nothing.
        unnamed = {**CHESS, "note_frames": [{"timestamp_seconds": 3, "description": "Two men at a board", "ocr_text": ""}]}
        self.assertEqual(self.names(raw, unnamed), [])

    def test_claims_and_themes_may_be_worded_by_the_ai(self):
        raw = [fact("claim", "Flaw: honesty", detail="Sunny can't lie"), fact("claim", "Flaw: pain", detail="Nephis burns"),
               fact("theme", "Dark fantasy")]
        self.assertEqual(len(clean_facts(raw, SHADOW_SLAVE)), 3)

    def test_another_script_is_not_compared_with_latin_names(self):
        hindi = {"title": "शतरंज", "transcript": [{"start": 0, "text": "आज विश्वनाथन आनंद और मैग्नस कार्लसन का मुकाबला"}]}
        self.assertEqual(self.names([fact("person", "Viswanathan Anand")], hindi), ["Viswanathan Anand"])
        self.assertEqual(self.names([fact("person", "विश्वनाथन आनंद")], CHESS), ["विश्वनाथन आनंद"])

    def test_bad_items_are_skipped(self):
        raw = [None, "x", {"kind": "person"}, fact("villain", "Sunny"), fact("claim", "   "), fact("claim", 7),
               fact("claim", "Tip", detail="one", timestamp_seconds=999, source="dream"), fact("claim", "tip", detail="two"),
               fact("claim", "Screen text"),
               fact("claim", "a\x00b\ud800c", detail="  two \n lines ", timestamp_seconds=True)]
        self.assertEqual(clean_facts(raw, CHESS), [
            {"kind": "claim", "name": "Tip", "detail": "one", "source": "frame", "timestamp_seconds": None},
            {"kind": "claim", "name": "a bc", "detail": "two lines", "source": "speech", "timestamp_seconds": None}])
        for nothing in (None, {}, "facts", 3):
            self.assertEqual(clean_facts(nothing, CHESS), [])
        many = clean_facts([fact("claim", f"Tip {i}", detail="d" * 900) for i in range(60)], CHESS)
        self.assertEqual((len(many), len(many[0]["detail"])), (MAX_FACTS, 400))

    def test_topics(self):
        self.assertEqual(clean_topics(["web design", "Web designs", "#chess", "", None, "Anime", "Cooking"]),
                         ["Web design", "Chess", "Anime"])
        self.assertEqual(clean_topics("Chess"), [])
        self.assertIn("reuse one whenever it fits: Chess, Web design.", topics_rule(["Chess", "Web design"]))
        self.assertTrue(topics_rule(["x"] * MAX_USER_TOPICS).startswith("Pick only from these"))


class Prompt(unittest.TestCase):
    def test_holds_everything_the_reel_says_and_shows(self):
        prompt = build_prompt(CHESS, ["Chess"])
        for text in ("[1] Look at this rook lift", "[3] CARLSEN 2839 | NAKAMURA 2802", "[3] Two men at a board", "wow"):
            self.assertIn(text, prompt)

    def test_old_saves_use_the_text_kept_by_the_summary(self):
        old = {**CHESS, "visible_text": ["CARLSEN", 4, ""], "note_frames": [{"timestamp_seconds": 3, "description": "A board"}]}
        self.assertIn("[?] CARLSEN", build_prompt(old, []))

    def test_empty_and_huge_saves(self):
        self.assertIn("(none)", build_prompt({}, []))
        huge = {"title": "t" * 999, "summary": "s" * 9999, "metadata": {"description": "{c}" * 9999},
                "transcript": [{"start": i, "text": "word " * 80} for i in range(400)],
                "note_frames": [{"timestamp_seconds": i, "description": "d" * 999, "ocr_text": "o" * 999} for i in range(24)]}
        # With 2,600 tokens kept for the reply, this stays under Groq's free 8K tokens a minute.
        self.assertLess(len(build_prompt(huge, ["Topic name here"] * 80)), 17000)


class FrameReply(unittest.TestCase):
    def test_parts(self):
        self.assertEqual(split_reply("TEXT: CARLSEN 2839 | NAKAMURA\nSCENE: A chess board."),
                         ("CARLSEN 2839 | NAKAMURA", "A chess board."))
        self.assertEqual(split_reply("**TEXT:** NONE\n\n**SCENE:** A board\nwith rooks."), ("", "A board\nwith rooks."))
        self.assertEqual(split_reply("TEXT:\nStep 1\nStep 2\nSCENE:\nA kitchen"), ("Step 1\nStep 2", "A kitchen"))
        self.assertEqual(split_reply("Just a kitchen. The TEXT says hi."), ("", "Just a kitchen. The TEXT says hi."))
        self.assertEqual(split_reply(""), ("", ""))


if __name__ == "__main__":
    unittest.main()
