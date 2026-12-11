import os
import subprocess
import tempfile
import unittest

from services import extractor


class AudioExtractionTests(unittest.TestCase):
    def make_clip(self, folder, with_audio):
        clip = os.path.join(folder, "clip.mp4")
        cmd = [extractor.FFMPEG, "-hide_banner", "-loglevel", "error", "-y",
               "-f", "lavfi", "-i", "testsrc2=size=64x64:rate=10"]
        if with_audio:
            cmd += ["-f", "lavfi", "-i", "sine=frequency=440:sample_rate=16000", "-c:a", "aac"]
        cmd += ["-t", "2", "-c:v", "libx264", "-pix_fmt", "yuv420p", clip]
        subprocess.run(cmd, check=True)
        return clip

    def test_video_without_audio_track_gives_no_audio_instead_of_failing(self):
        with tempfile.TemporaryDirectory() as work:
            clip = self.make_clip(work, with_audio=False)
            self.assertIsNone(extractor._extract_audio_sync(clip, work))

    def test_video_with_audio_still_extracts_mp3(self):
        with tempfile.TemporaryDirectory() as work:
            clip = self.make_clip(work, with_audio=True)
            audio = extractor._extract_audio_sync(clip, work)
            self.assertTrue(audio and os.path.getsize(audio) > 0)

    def test_broken_file_is_still_an_error(self):
        with tempfile.TemporaryDirectory() as work:
            broken = os.path.join(work, "broken.mp4")
            with open(broken, "wb") as f:
                f.write(b"not a video")
            with self.assertRaises(RuntimeError):
                extractor._extract_audio_sync(broken, work)


if __name__ == "__main__":
    unittest.main()
