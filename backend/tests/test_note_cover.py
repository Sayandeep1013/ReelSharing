import unittest

from services.note_cover import choose_note_cover


class NoteCoverTests(unittest.TestCase):
    def test_existing_source_is_preserved(self):
        self.assertEqual(
            choose_note_cover("https://source.example/cover.jpg", [{"public_url": "https://storage.example/frame.jpg"}]),
            "https://source.example/cover.jpg",
        )

    def test_choose_first_successfully_stored_frame(self):
        self.assertEqual(
            choose_note_cover("", [{"public_url": None}, {"public_url": "https://storage.example/frame.jpg"}]),
            "https://storage.example/frame.jpg",
        )

    def test_no_cover_is_created_without_media(self):
        self.assertIsNone(choose_note_cover(None, [{"public_url": None}, {"public_url": " "}]))

if __name__ == "__main__":
    unittest.main()
