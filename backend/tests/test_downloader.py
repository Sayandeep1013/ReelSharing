import os
import tempfile
import unittest
from unittest.mock import patch

from services import downloader
from services.downloader import NoVideoReturned, VideoTooLong, is_platform_block


class PlatformBlockTests(unittest.TestCase):
    def test_real_production_errors_are_blocks(self):
        # Messages copied from failed notes in the live database.
        self.assertTrue(is_platform_block(RuntimeError(
            "ERROR: [Instagram] DcKEtl5tuiM: Requested content is not available, rate-limit reached or login required.")))
        self.assertTrue(is_platform_block(RuntimeError(
            "ERROR: [youtube] p9FGGbALTuU: Sign in to confirm you're not a bot.")))
        self.assertTrue(is_platform_block(RuntimeError("HTTP Error 429: Too Many Requests")))
        # Metadata but no video (seen live on a retried Instagram reel, Dec 2026).
        self.assertTrue(is_platform_block(NoVideoReturned("The platform returned no video file for this link")))

    def test_real_limits_and_missing_videos_are_not_blocks(self):
        self.assertFalse(is_platform_block(VideoTooLong("This video is longer than the 3-minute limit.")))
        self.assertFalse(is_platform_block(FileNotFoundError("yt-dlp did not produce a video file")))
        self.assertFalse(is_platform_block(RuntimeError("ERROR: Unsupported URL: https://example.com/page")))
        self.assertFalse(is_platform_block(RuntimeError("ERROR: [Instagram] abc: This video has been removed")))


class DownloadOptionsTests(unittest.TestCase):
    def test_yt_dlp_is_given_the_bundled_ffmpeg_for_merging(self):
        # Instagram serves reels as separate DASH video + audio. Without an ffmpeg location
        # yt-dlp refused with "requested merging of multiple formats but ffmpeg is not
        # installed" (seen live, Dec 2026), and every retry failed the same way.
        seen = {}

        class FakeYDL:
            def __init__(self, opts): seen.update(opts)
            def __enter__(self): return self
            def __exit__(self, *exc): return False
            def extract_info(self, url, download):
                with open(os.path.join(work, "abc.mp4"), "wb") as f:
                    f.write(b"video")
                return {"id": "abc", "title": "Reel", "duration": 12}

        with tempfile.TemporaryDirectory() as work, patch.object(downloader.yt_dlp, "YoutubeDL", FakeYDL):
            path, metadata = downloader._download_sync("https://www.instagram.com/reel/abc/", work)
        self.assertTrue(path.endswith("abc.mp4"))
        self.assertEqual(metadata["title"], "Reel")
        self.assertIn("+bestaudio", seen["format"])
        self.assertTrue(seen["ffmpeg_location"])
        self.assertTrue(os.path.isfile(seen["ffmpeg_location"]))


if __name__ == "__main__":
    unittest.main()
