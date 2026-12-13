import os
import tempfile
import unittest

for key in ("SUPABASE_URL", "SUPABASE_ANON_KEY", "SUPABASE_SERVICE_ROLE_KEY", "GROQ_TEXT_API_KEY",
            "GROQ_VISION_API_KEY", "JINA_API_KEY", "TAVILY_API_KEY"):
    os.environ.setdefault(key, "fixture")

from PIL import Image  # noqa: E402

from services import cover  # noqa: E402


class BestThumbnail(unittest.TestCase):
    def test_largest_listed_wins(self):
        info = {"thumbnail": "https://cdn/small.jpg", "thumbnails": [
            {"url": "https://cdn/small.jpg", "width": 320, "height": 568},
            {"url": "https://cdn/big.jpg", "width": 1080, "height": 1920},
            {"url": "https://cdn/mid.jpg", "width": 640, "height": 1136},
            {"width": 4000, "height": 4000},  # no url: skipped
        ]}
        self.assertEqual(cover.best_thumbnail(info), "https://cdn/big.jpg")

    def test_without_sizes_keeps_yt_dlps_pick(self):
        info = {"thumbnail": "https://cdn/pick.jpg", "thumbnails": [{"url": "https://cdn/a.jpg"}]}
        self.assertEqual(cover.best_thumbnail(info), "https://cdn/pick.jpg")
        self.assertEqual(cover.best_thumbnail({"thumbnails": None}), "")
        self.assertEqual(cover.best_thumbnail({"thumbnails": [{"url": "https://cdn/a.jpg"}]}), "https://cdn/a.jpg")


class Candidates(unittest.TestCase):
    def test_youtube_tries_maxres_then_sd_then_the_source(self):
        self.assertEqual(cover.candidates("youtube", "https://i.ytimg.com/vi/x/hqdefault.jpg", "x"), [
            "https://i.ytimg.com/vi/x/maxresdefault.jpg",
            "https://i.ytimg.com/vi/x/sddefault.jpg",
            "https://i.ytimg.com/vi/x/hqdefault.jpg",
        ])

    def test_others_use_the_source_once(self):
        self.assertEqual(cover.candidates("instagram", " https://cdn/c.jpg "), ["https://cdn/c.jpg"])
        self.assertEqual(cover.candidates("instagram", None), [])
        self.assertEqual(cover.candidates("youtube", "https://i.ytimg.com/vi/x/maxresdefault.jpg", "x"),
                         ["https://i.ytimg.com/vi/x/maxresdefault.jpg", "https://i.ytimg.com/vi/x/sddefault.jpg"])


class CoverJpeg(unittest.TestCase):
    def setUp(self):
        self.dir = tempfile.TemporaryDirectory()
        self.addCleanup(self.dir.cleanup)

    def path(self, name):
        return os.path.join(self.dir.name, name)

    def test_tiny_placeholder_is_refused(self):
        Image.new("RGB", (120, 90)).save(self.path("p.png"))
        self.assertFalse(cover.to_cover_jpeg(self.path("p.png"), self.path("out.jpg")))

    def test_huge_picture_is_scaled_to_the_cap(self):
        Image.new("RGBA", (2160, 3840)).save(self.path("big.png"))
        self.assertTrue(cover.to_cover_jpeg(self.path("big.png"), self.path("out.jpg")))
        with Image.open(self.path("out.jpg")) as img:
            self.assertEqual((img.format, img.size), ("JPEG", (1080, 1920)))

    def test_not_a_picture(self):
        with open(self.path("x.bin"), "wb") as fh:
            fh.write(b"not an image")
        self.assertFalse(cover.to_cover_jpeg(self.path("x.bin"), self.path("out.jpg")))


if __name__ == "__main__":
    unittest.main()
