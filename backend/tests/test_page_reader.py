import os
import unittest

for key in ("SUPABASE_URL", "SUPABASE_ANON_KEY", "SUPABASE_SERVICE_ROLE_KEY", "GROQ_TEXT_API_KEY",
            "GROQ_VISION_API_KEY", "JINA_API_KEY", "TAVILY_API_KEY"):
    os.environ.setdefault(key, "fixture")

from services.page_reader import parse_reader_payload  # noqa: E402

# Shape of a real Jina Reader response for a public Instagram reel (trimmed).
INSTAGRAM = {
    "title": 'Keyboard Warrior on Instagram: ""Scheming Weasel" by Kevin MacLeod\n\nKeyboard: IBM Model F Reproduction\n\nPlay for free at keyboardwarrior.app"',
    "description": '215K likes, 771 comments - playkeyboardwarrior on August 17, 2026: ""Scheming Weasel" by Kevin MacLeod\n\nKeyboard: IBM Model F Reproduction"',
    "url": "https://www.instagram.com/reel/DcKEtl5tuiM/",
    "content": (
        "![Image 1: playkeyboardwarrior's profile picture](https://cdn.example/profile.jpg)\n"
        "![Image 2: Video by Keyboard Warrior on August 17, 2026.](https://cdn.example/cover.jpg)\n"
        "Lots of comments and navigation here"
    ),
    "metadata": {},
}


class PageReaderTests(unittest.TestCase):
    def test_instagram_caption_author_and_cover(self):
        page = parse_reader_payload(INSTAGRAM, "https://www.instagram.com/reel/DcKEtl5tuiM/", "instagram")
        self.assertEqual(page["uploader"], "Keyboard Warrior")
        self.assertIn("IBM Model F Reproduction", page["description"])
        self.assertNotIn("comments and navigation", page["description"])  # only the caption for reels
        self.assertEqual(page["thumbnail"], "https://cdn.example/cover.jpg")  # not the profile picture
        self.assertEqual(page["title"], '"Scheming Weasel" by Kevin MacLeod')
        self.assertEqual(page["evidence_source"], "page")

    def test_og_image_wins(self):
        data = {**INSTAGRAM, "metadata": {"og:image": "https://cdn.example/og.jpg"}}
        self.assertEqual(parse_reader_payload(data, "u", "instagram")["thumbnail"], "https://cdn.example/og.jpg")

    def test_covers_put_the_pages_own_picture_before_the_square_og_image(self):
        from services.page_reader import cover_candidates
        data = {"metadata": {"og:image": "https://cdn/og_s640x640.jpg"}, "content": (
            "![profile picture](https://cdn/me.jpg) ![x](https://cdn/me_s150x150.jpg) "
            "![Video by someone](https://cdn/frame.jpg) ![again](https://cdn/frame.jpg)")}
        self.assertEqual(cover_candidates(data), ["https://cdn/frame.jpg", "https://cdn/og_s640x640.jpg"])

    def test_title_alone_is_not_enough(self):
        data = {"title": "A very long YouTube title that says nothing about the actual content", "description": "",
                "content": "Recommended videos, sign in, subscribe " * 20}
        self.assertIsNone(parse_reader_payload(data, "https://youtu.be/x", "youtube"))

    def test_other_sites_use_page_body(self):
        data = {"title": "r/cooking", "description": "Short",
                "content": "![img](https://cdn.example/a.jpg)\nMy grandma's [dal](https://x) recipe: soak lentils overnight, then simmer."}
        page = parse_reader_payload(data, "https://www.reddit.com/r/cooking/1", "reddit")
        self.assertIn("soak lentils overnight", page["description"])
        self.assertIn("dal recipe", page["description"])  # links flattened to text

    def test_bad_payload(self):
        self.assertIsNone(parse_reader_payload(None, "u", "instagram"))


if __name__ == "__main__":
    unittest.main()
