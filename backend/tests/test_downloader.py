import unittest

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


if __name__ == "__main__":
    unittest.main()
