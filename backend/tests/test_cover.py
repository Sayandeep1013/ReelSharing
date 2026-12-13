import os
import tempfile
import unittest

os.environ.setdefault("SUPABASE_URL", "https://fixtures.invalid")  # cover_backfill imports the client
for key in ("SUPABASE_ANON_KEY", "SUPABASE_SERVICE_ROLE_KEY", "GROQ_TEXT_API_KEY",
            "GROQ_VISION_API_KEY", "JINA_API_KEY", "TAVILY_API_KEY"):
    os.environ.setdefault(key, "fixture")

from PIL import Image  # noqa: E402

import asyncio  # noqa: E402
from unittest.mock import AsyncMock, MagicMock, patch  # noqa: E402

from services import cover, cover_backfill  # noqa: E402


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


class OldCovers(unittest.TestCase):
    KEPT = "https://x.supabase.co/storage/v1/object/public/frames/n1/cover.jpg"
    FRAME = "https://x.supabase.co/storage/v1/object/public/frames/n1/frame_000.jpg"

    def row(self, **fields):
        return {"id": "n1", "status": "done", "platform": "instagram",
                "original_url": "https://www.instagram.com/reel/ABC/", "thumbnail_url": self.FRAME,
                "metadata": {"thumbnail": "https://cdn/old.jpg", "title": "t"}, **fields}

    def test_which_saves_need_one(self):
        self.assertTrue(cover_backfill.needs_cover(self.row()))
        self.assertFalse(cover_backfill.needs_cover(self.row(thumbnail_url=self.KEPT)))
        self.assertFalse(cover_backfill.needs_cover(self.row(status="processing")))
        self.assertFalse(cover_backfill.needs_cover(self.row(original_url=None)))  # an upload
        self.assertFalse(cover_backfill.needs_cover(self.row(metadata={"cover_tried": "2026-12-14"})))

    def test_first_links_skip_our_own_frames(self):
        self.assertEqual(cover_backfill.first_links(self.row()), ["https://cdn/old.jpg"])
        yt = self.row(platform="youtube", original_url="https://youtu.be/AbCDef12345",
                      thumbnail_url="https://i.ytimg.com/vi/AbCDef12345/hqdefault.jpg", metadata={})
        self.assertEqual(cover_backfill.first_links(yt), [
            "https://i.ytimg.com/vi/AbCDef12345/maxresdefault.jpg",
            "https://i.ytimg.com/vi/AbCDef12345/sddefault.jpg",
            "https://i.ytimg.com/vi/AbCDef12345/hqdefault.jpg"])

    def run_upgrade(self, row, stores, listed="", page=None):
        db = MagicMock()
        store = AsyncMock(side_effect=stores)
        with patch.object(cover_backfill, "supabase", db), \
                patch.object(cover_backfill.cover, "store", store), \
                patch.object(cover_backfill.downloader, "fetch_thumbnail", AsyncMock(return_value=listed)), \
                patch.object(cover_backfill.page_reader, "read_page", AsyncMock(return_value=page)):
            ok = asyncio.run(cover_backfill.upgrade(row))
        update = db.table.return_value.update.call_args.args[0]
        return ok, update, store

    def test_platform_link_still_works(self):
        ok, update, store = self.run_upgrade(self.row(), [self.KEPT])
        self.assertTrue(ok)
        self.assertEqual(update["thumbnail_url"], self.KEPT)
        self.assertEqual(update["metadata"]["source_thumbnail"], "https://cdn/old.jpg")
        self.assertEqual(store.await_args.args[4], cover_backfill.MIN_WIDTH)

    def test_expired_link_then_yt_dlp_then_page(self):
        ok, update, store = self.run_upgrade(self.row(), [None, None, self.KEPT], listed="https://cdn/new.jpg",
                                             page={"thumbnail": "https://cdn/page.jpg"})
        self.assertTrue(ok)
        self.assertEqual([c.args[1] for c in store.await_args_list],
                         [["https://cdn/old.jpg"], ["https://cdn/new.jpg"], ["https://cdn/page.jpg"]])

    def test_nothing_found_is_marked_and_left_alone(self):
        ok, update, _ = self.run_upgrade(self.row(), [None, None])
        self.assertFalse(ok)
        self.assertNotIn("thumbnail_url", update)
        self.assertTrue(update["metadata"]["cover_tried"])
        self.assertEqual(update["metadata"]["title"], "t")


if __name__ == "__main__":
    unittest.main()
