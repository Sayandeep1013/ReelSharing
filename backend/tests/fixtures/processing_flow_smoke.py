"""Offline FastAPI smoke test; run from the backend directory with PYTHONPATH=."""
import copy
import json
import os
import pathlib
import subprocess
import tempfile
import unittest
from types import SimpleNamespace as NS
from urllib.parse import quote
from unittest.mock import AsyncMock, patch

def setup_fixture():
    # Clear proxy variables because the client constructors read them even
    # though all external boundaries are replaced before requests are sent.
    for key in list(os.environ):
        if key.lower() in {"all_proxy", "https_proxy", "http_proxy"}:
            os.environ.pop(key)
    os.environ.update(
        SUPABASE_URL="https://fixtures.invalid", SUPABASE_ANON_KEY="fixture", SUPABASE_SERVICE_ROLE_KEY="fixture",
        GROQ_TEXT_API_KEY="fixture", GROQ_VISION_API_KEY="fixture", JINA_API_KEY="fixture", TAVILY_API_KEY="fixture",
    )

class Query:
    def __init__(self, db, name):
        self.db, self.name, self.operation, self.args = db, name, "select", None
        self.filters, self.one, self.take, self.conflict = [], False, None, None

    def insert(self, args):
        self.operation, self.args = "insert", args
        return self

    def upsert(self, args, on_conflict=None, **kwargs):
        self.operation, self.args, self.conflict = "insert", args, on_conflict
        return self

    def delete(self):
        self.operation = "delete"
        return self

    def update(self, args):
        self.operation, self.args = "update", args
        return self

    def select(self, *_): return self
    def order(self, *a, **k): return self
    def eq(self, field, value):
        self.filters.append((field, lambda v, want=value: v == want))
        return self

    def in_(self, field, values):
        self.filters.append((field, lambda v, allowed=tuple(values): v in allowed))
        return self

    def lt(self, field, value):
        self.filters.append((field, lambda v, bound=value: v is not None and v < bound))
        return self

    def single(self):
        self.one = True
        return self

    def limit(self, size):
        self.take = size
        return self

    def execute(self):
        table = self.db.tables[self.name]
        if self.operation == "insert":
            rows = [copy.deepcopy(x) for x in self.args] if isinstance(self.args, list) else [copy.deepcopy(self.args)]
            for row in rows:
                if self.conflict:  # upsert: replace the row with the same conflict key
                    keys = self.conflict.split(",")
                    table[:] = [old for old in table if any(old.get(k) != row.get(k) for k in keys)]
                if self.name == "notes":
                    row.setdefault("user_state", "new"); row.setdefault("open_count", 0)
                    row.setdefault("next_actions", []); row.setdefault("evidence", "video")
                row.setdefault("id", f"{self.name}-{len(table) + 1}")
                table.append(row)
                if self.name == "notes": self.db.transitions.setdefault(row["id"], []).append(row["status"])
            return NS(data=copy.deepcopy(rows))
        rows = [row for row in table if all(test(row.get(field)) for field, test in self.filters)]
        if self.operation == "delete":
            table[:] = [row for row in table if row not in rows]
            return NS(data=copy.deepcopy(rows))
        if self.operation == "update":
            for row in rows:
                row.update(copy.deepcopy(self.args))
                if self.name == "notes" and "status" in self.args:
                    self.db.transitions[row["id"]].append(row["status"])
            return NS(data=copy.deepcopy(rows))
        if self.name == "notes":
            rows = [{**row, "note_frames": [frame for frame in self.db.tables["note_frames"] if frame["note_id"] == row["id"]],
                "note_tags": [tag for tag in self.db.tables["note_tags"] if tag["note_id"] == row["id"]]} for row in rows]
        return NS(data=copy.deepcopy((rows[0] if rows else None) if self.one else rows[:self.take]))

class FakeSupabase:
    def __init__(self):
        self.tables = {key: [] for key in ("notes", "note_frames", "note_tags", "note_embeddings", "user_memory",
                                           "user_ai_keys", "user_ai_usage")}
        self.free_reels_left = 5   # claim_free_reel allowance in this fixture
        self.own_keys = {}         # user_id -> [{provider, secret, status}] as get_user_ai_keys returns
        self.uploaded, self.transitions = {}, {}
        self.auth, self.storage = self, self
        self.reject_images = 0

    def table(self, name): return Query(self, name)

    def rpc(self, name, params):
        if name == "get_user_ai_keys":
            return NS(execute=lambda: NS(data=copy.deepcopy(self.own_keys.get(params["p_user_id"], []))))
        if name == "claim_free_reel":
            def claim():
                note = next(n for n in self.tables["notes"] if n["id"] == params["p_note_id"])
                if note.get("ai_keys") == "free":
                    return NS(data=True)
                if self.free_reels_left <= 0:
                    return NS(data=False)
                self.free_reels_left -= 1
                note["ai_keys"] = "free"
                return NS(data=True)
            return NS(execute=claim)
        return NS(execute=lambda: NS(data=[]))

    def get_user(self, token):
        if token not in {"u1", "u2"}: raise ValueError("expired")
        return NS(user=NS(id=token))

    def from_(self, bucket):
        assert bucket == "frames"
        return self

    def upload(self, path, data, **kwargs):
        if not data.startswith(b"\xff\xd8"): raise AssertionError("Expected a real JPEG")
        if self.reject_images:
            self.reject_images -= 1
            raise OSError("fixture storage error")
        self.uploaded[path] = bytes(data)

    def get_public_url(self, path): return "https://storage.invalid/" + quote(path)

    def list(self, folder):
        return [{"name": key.split("/", 1)[1]} for key in self.uploaded if key.startswith(folder + "/")]

    def remove(self, paths):
        for path in paths:
            self.uploaded.pop(path, None)

class ReelEndToEnd(unittest.TestCase):
    def setUp(self):
        self.db = FakeSupabase()
        self.client = TestClient(app)
        self.headers = {"Authorization": "Bearer u1"}
        for module in (notes, process, processor, memory, ai_keys):
            p = patch.object(module, "supabase", self.db)
            p.start(); self.addCleanup(p.stop)
        self.work = tempfile.TemporaryDirectory()
        self.addCleanup(self.work.cleanup)
        self.clip = pathlib.Path(self.work.name) / "fixture.mp4"
        subprocess.run([processor.extractor.FFMPEG, "-hide_banner", "-loglevel", "error", "-y",
            "-f", "lavfi", "-i", "testsrc2=size=128x96:rate=15", "-f", "lavfi", "-i", "sine=frequency=450:sample_rate=16000",
            "-t", "6", "-c:v", "libx264", "-pix_fmt", "yuv420p", "-c:a", "aac", str(self.clip)], check=True)

    def fixture_providers(self):
        providers = processor
        async def transcript(path):
            assert pathlib.Path(path).stat().st_size > 1000
            return [{"text": "Add two apples.", "start": 1, "end": 2}]

        async def vision(frames):
            assert frames and all(pathlib.Path(f["path"]).read_bytes().startswith(b"\xff\xd8") for f in frames)
            return [{**frame, "description": "Apples and a mixing bowl"} for frame in frames]

        async def llm(**kwargs):
            assert "Add two apples" in kwargs["messages"][1]["content"]
            result = {"title":"Apple recipe", "category":"Other", "summary":"A test recipe.", "key_points":["Add apples"],
                "suggested_tags":["Cooking"], "content_details":{"type":"recipe","fields":{"ingredients":[
                    {"text":"Two apples","timestamp_seconds":1}],"steps":[{"text":"Add apples","timestamp_seconds":1}]}}}
            return NS(choices=[NS(message=NS(content=json.dumps(result)))])

        for obj, method, fn in [
            (providers.transcriber, "transcribe", transcript), (providers.vision, "analyze_frames", vision),
            (providers.embedder, "get_embeddings", AsyncMock(side_effect=lambda texts: [[0.0]*1024 for _ in texts])),
            (providers.researcher, "find_resources", AsyncMock(return_value=[])),
            (providers.summarizer, "_complete", llm),
        ]:
            p = patch.object(obj, method, fn)
            p.start(); self.addCleanup(p.stop)

    def assert_completed_note(self, accepted, source_thumbnail=None):
        self.assertEqual(accepted.status_code, 200, accepted.text)
        ack = accepted.json()
        self.assertEqual(ack["status"], "pending")
        nid = ack["note_id"]
        r = self.client.get(f"/notes/{nid}", headers=self.headers)
        self.assertEqual(r.status_code, 200, r.text)
        row = r.json()
        self.assertEqual(row["status"], "done")
        self.assertEqual(row["category"], "Cooking")
        self.assertEqual(row["metadata"][DETAILS_KEY]["fields"]["ingredients"][0]["timestamp_seconds"], 1)
        successful_frames = [f for f in row["note_frames"] if f["public_url"]]
        self.assertTrue(successful_frames)
        self.assertEqual(row["thumbnail_url"], source_thumbnail or successful_frames[0]["public_url"])
        self.assertTrue(self.db.tables["note_embeddings"])
        self.assertEqual(row["note_tags"][0]["tag"], "cooking")
        # Research runs after the summary so it searches with real context.
        self.assertEqual(self.db.transitions[nid], ["pending", "downloading", "extracting", "transcribing",
            "analyzing", "analyzing", "embedding", "summarizing", "researching", "done"])
        self.assertEqual(row["evidence"], "video")
        self.assertTrue(any(e["chunk_type"] == "summary" for e in self.db.tables["note_embeddings"] if e["note_id"] == nid))
        other = {"Authorization":"Bearer u2"}
        self.assertEqual(self.client.get(f"/notes/{nid}", headers=other).status_code, 404)
        self.assertEqual(self.client.get("/notes/", headers=other).json()["notes"], [])
        self.assertEqual(len(self.client.get("/notes/?search=apples", headers=self.headers).json()["notes"]), 1)
        return row

    def test_actual_upload_with_real_audio_frames_and_cover_fallback(self):
        self.fixture_providers()
        self.db.reject_images = 1
        r = self.client.post("/process/upload", headers=self.headers, files={"file": ("fixture.mp4", self.clip.read_bytes(), "video/mp4")})
        row = self.assert_completed_note(r)
        self.assertIsNone(row["note_frames"][0]["public_url"])
        self.assertEqual(row["platform"], "upload")

    def test_actual_url_submission_with_fixture_media_downstream(self):
        self.fixture_providers()
        thumb = "https://source.invalid/fixture.jpg"
        media = AsyncMock(return_value=(str(self.clip), {"title":"Fixture", "duration":6, "thumbnail":thumb, "platform":"instagram"}))
        with patch.object(processor.downloader, "download_from_url", media):
            result = self.client.post("/process/url", headers=self.headers, params={"url":"https://www.instagram.com/reel/fixture1/"})
        row = self.assert_completed_note(result, source_thumbnail=thumb)
        self.assertEqual(row["duration_seconds"], 6)
        self.assertEqual(row["platform"], "instagram")
        media.assert_awaited_once()

    def test_youtube_caption_path_skips_downloader(self):
        self.fixture_providers()
        link = "https://youtu.be/AbCDef12345"
        thumb = "https://source.invalid/youtube.jpg"
        metadata = AsyncMock(return_value={"title":"Fixture captions", "thumbnail":thumb, "platform":"youtube"})
        segments = [{"text":"Add two apples.", "start":1, "end":2}]
        with patch.object(processor.youtube, "get_metadata", metadata), \
                patch.object(processor.youtube, "YouTubeTranscriptApi") as captions, \
                patch.object(processor.downloader, "download_from_url", new_callable=AsyncMock) as download:
            captions.return_value.fetch.return_value = [NS(text="Add two apples.", start=1, duration=1)]
            r = self.client.post("/process/url", headers=self.headers, params={"url":link})
        self.assertEqual(r.status_code, 200, r.text)
        nid = r.json()["note_id"]
        self.assertEqual(r.json()["status"], "pending")
        result = self.client.get(f"/notes/{nid}", headers=self.headers).json()
        self.assertEqual(result["status"], "done")
        self.assertEqual(result["thumbnail_url"], thumb)
        self.assertEqual(result["transcript"], segments)
        self.assertEqual(result["note_frames"], [])
        self.assertEqual(result["metadata"][DETAILS_KEY]["type"], "recipe")
        metadata.assert_awaited_once_with(link, "AbCDef12345")
        captions.return_value.fetch.assert_called_once_with("AbCDef12345", languages=["en", "en-US", "en-GB"])
        download.assert_not_awaited()

    def test_youtube_missing_or_blocked_captions_never_generate_note(self):
        from youtube_transcript_api import RequestBlocked, TranscriptsDisabled
        video_id = "AbCDef12345"
        link = f"https://youtu.be/{video_id}"
        thumb = "https://source.invalid/youtube.jpg"
        for problem, expected_error in (
            (RequestBlocked(video_id), "blocked automated caption retrieval"),
            (TranscriptsDisabled(video_id), "No accessible English captions"),
            (None, "no usable captions"),
        ):
            with self.subTest(problem=type(problem).__name__), \
                    patch.object(processor.youtube, "get_metadata", new_callable=AsyncMock) as meta, \
                    patch.object(processor.youtube, "YouTubeTranscriptApi") as captions, \
                    patch.object(processor.downloader, "download_from_url", new_callable=AsyncMock) as download, \
                    patch.object(processor.summarizer, "generate_structured_note", new_callable=AsyncMock) as llm, \
                    patch.object(processor.page_reader, "read_page", new_callable=AsyncMock, return_value=None) as page:
                meta.return_value = {"title":"Fixture", "thumbnail":thumb, "platform":"youtube"}
                captions.return_value.fetch.side_effect = problem
                captions.return_value.fetch.return_value = [NS(text="  ", start=0, duration=1)]
                posted = self.client.post("/process/url", headers=self.headers, params={"url":link})
                self.assertEqual(posted.status_code, 200, posted.text)
                nid = posted.json()["note_id"]
                note = self.client.get(f"/notes/{nid}", headers=self.headers).json()
                self.assertEqual(note["status"], "failed")
                self.assertIn(expected_error, note["error_message"])
                self.assertEqual(note["thumbnail_url"], thumb)
                # A caption-less video only becomes a note if the page has a real description.
                self.assertEqual(self.db.transitions[nid], ["pending", "downloading", "transcribing", "downloading", "failed"])
                page.assert_awaited_once_with(link, "youtube")
                captions.return_value.fetch.assert_called_once()
                download.assert_not_awaited()
                llm.assert_not_awaited()

    def test_provider_block_records_failure_without_cover_or_retry(self):
        decline = AsyncMock(side_effect=RuntimeError("Instagram login required"))
        with patch.object(processor.downloader, "download_from_url", decline), \
                patch.object(processor.page_reader, "read_page", new_callable=AsyncMock, return_value=None):
            result = self.client.post("/process/url", headers=self.headers, params={"url":"https://www.instagram.com/reel/fixture2/"})
        self.assertEqual(result.status_code, 200)
        ack = result.json()
        self.assertEqual(ack["status"], "pending")
        row = self.client.get(f"/notes/{ack['note_id']}", headers=self.headers).json()
        self.assertEqual(row["status"], "failed")
        self.assertIn("login required", row["error_message"])
        self.assertFalse(row.get("thumbnail_url"))
        self.assertEqual(row["note_frames"], [])
        self.assertEqual(self.db.uploaded, {})
        self.assertEqual(self.db.transitions[ack["note_id"]], ["pending", "downloading", "downloading", "failed"])
        decline.assert_awaited_once()

    def test_blocked_reel_falls_back_to_caption_and_cover(self):
        self.fixture_providers()
        cover = pathlib.Path(self.work.name) / "cover.jpg"
        subprocess.run([processor.extractor.FFMPEG, "-hide_banner", "-loglevel", "error", "-y", "-f", "lavfi",
            "-i", "testsrc2=size=64x64", "-frames:v", "1", str(cover)], check=True)
        page = {"title": "Two-apple crumble", "description": "Add two apples. Bake 20 minutes with oats and butter.",
                "duration": None, "thumbnail": "https://cdn.invalid/cover.jpg", "platform": "instagram",
                "uploader": "chef", "evidence_source": "page"}

        async def fake_image(url, path):
            pathlib.Path(path).write_bytes(cover.read_bytes())
            return True

        async def one_frame(frame):
            return {**frame, "description": "A crumble in a dish"}

        # A block, and a plain download error (seen live: yt-dlp couldn't merge DASH
        # streams without ffmpeg): both deserve the caption fallback before failing.
        for n, problem in enumerate(("login required",
                "ERROR: You have requested merging of multiple formats but ffmpeg is not installed. Aborting")):
            with self.subTest(problem=problem), \
                    patch.object(processor.downloader, "download_from_url", AsyncMock(side_effect=RuntimeError(problem))), \
                    patch.object(processor.page_reader, "read_page", AsyncMock(return_value=page)), \
                    patch.object(processor.page_reader, "download_image", fake_image), \
                    patch.object(processor.vision, "analyze_frame", one_frame):
                posted = self.client.post("/process/url", headers=self.headers,
                                          params={"url": f"https://www.instagram.com/reel/fixture4{n}/"})
                nid = posted.json()["note_id"]
                row = self.client.get(f"/notes/{nid}", headers=self.headers).json()
                self.assertEqual(row["status"], "done", row.get("error_message"))
                self.assertEqual(row["evidence"], "page")
                self.assertEqual(len(row["note_frames"]), 1)
                self.assertTrue(row["note_frames"][0]["public_url"])
                self.assertIn(f"{nid}/frame_000.jpg", self.db.uploaded)

    def test_too_long_video_fails_without_caption_fallback(self):
        too_long = AsyncMock(side_effect=processor.downloader.VideoTooLong("longer than the 3-minute limit"))
        with patch.object(processor.downloader, "download_from_url", too_long), \
                patch.object(processor.page_reader, "read_page", new_callable=AsyncMock) as page:
            posted = self.client.post("/process/url", headers=self.headers,
                                      params={"url": "https://www.instagram.com/reel/fixture-long/"})
        row = self.client.get(f"/notes/{posted.json()['note_id']}", headers=self.headers).json()
        self.assertEqual(row["status"], "failed")
        self.assertIn("3-minute", row["error_message"])
        page.assert_not_awaited()

    def test_retry_failed_note_and_memory_endpoints(self):
        self.fixture_providers()
        decline = AsyncMock(side_effect=RuntimeError("rate-limit reached"))
        with patch.object(processor.downloader, "download_from_url", decline), \
                patch.object(processor.page_reader, "read_page", AsyncMock(return_value=None)):
            nid = self.client.post("/process/url", headers=self.headers,
                                   params={"url": "https://www.instagram.com/reel/fixture5/"}).json()["note_id"]
        self.assertEqual(self.client.get(f"/notes/{nid}", headers=self.headers).json()["status"], "failed")

        media = AsyncMock(return_value=(str(self.clip), {"title": "Fixture", "duration": 6, "platform": "instagram"}))
        with patch.object(processor.downloader, "download_from_url", media):
            self.assertEqual(self.client.post(f"/notes/{nid}/retry", headers={"Authorization": "Bearer u2"}).status_code, 404)
            self.assertEqual(self.client.post(f"/notes/{nid}/retry", headers=self.headers).status_code, 200)
        row = self.client.get(f"/notes/{nid}", headers=self.headers).json()
        self.assertEqual(row["status"], "done")
        self.assertEqual(self.client.post(f"/notes/{nid}/retry", headers=self.headers).status_code, 409)

        # First recap: welcome; the note is new and unopened.
        recap = self.client.get("/memory/recap", headers=self.headers, params={"visit": "true"}).json()
        self.assertTrue(recap["first_visit"])
        self.assertEqual(len(self.db.tables["user_memory"]), 1)
        self.client.get("/memory/recap", headers=self.headers)  # plain reads never record a visit
        self.assertEqual(len(self.db.tables["user_memory"]), 1)
        self.assertEqual(recap["totals"]["unopened"], 1)

        opened = self.client.post(f"/notes/{nid}/opened", headers=self.headers).json()
        self.assertEqual(opened, {"user_state": "opened", "open_count": 1})

        actions = self.client.post(f"/notes/{nid}/actions", headers=self.headers, json={"text": "Bake it Sunday"}).json()["next_actions"]
        self.assertEqual(actions[-1]["source"], "user")
        self.assertEqual(len(self.client.get("/memory/recap", headers=self.headers).json()["open_actions"]), len(actions))
        for action in actions:
            done = self.client.patch(f"/notes/{nid}/actions/{action['id']}", headers=self.headers, json={"done": True}).json()
        self.assertEqual(done["user_state"], "done")  # finishing every action finishes the save
        last = actions[-1]["id"]
        undone = self.client.post(f"/notes/{nid}/actions/{last}", headers=self.headers, json={"done": False}).json()
        self.assertEqual(undone["user_state"], "opened")  # unticking reopens (POST alias used by Android)
        self.client.patch(f"/notes/{nid}/actions/{last}", headers=self.headers, json={"done": True})
        self.client.patch(f"/notes/{nid}/memory", headers=self.headers, json={"user_state": "opened"})
        compact = self.client.get("/notes", headers=self.headers, params={"compact": "true"}).json()["notes"]
        self.assertTrue(compact)  # the fake DB ignores column lists; this checks the route accepts compact
        archived = self.client.post(f"/notes/{nid}/memory", headers=self.headers, json={"user_state": "archived"}).json()
        self.assertEqual(archived["user_state"], "archived")  # POST alias used by Android
        self.client.patch(f"/notes/{nid}/memory", headers=self.headers, json={"user_state": "opened"})
        edited = self.client.patch(f"/notes/{nid}/actions/{last}", headers=self.headers, json={"text": "Bake it Saturday"}).json()
        self.assertEqual(edited["user_state"], "opened")  # a text edit never closes a save

        patched = self.client.patch(f"/notes/{nid}/memory", headers=self.headers,
                                    json={"user_state": "archived", "remind_at": None}).json()
        self.assertEqual(patched["user_state"], "archived")
        self.assertEqual(self.client.patch(f"/notes/{nid}/memory", headers=self.headers, json={"user_state": "nope"}).status_code, 400)
        self.assertEqual(self.client.post(f"/notes/{nid}/opened", headers={"Authorization": "Bearer u2"}).status_code, 404)
        self.assertEqual(self.client.get(f"/notes/{nid}/related", headers=self.headers).json(), {"notes": []})
        self.assertEqual(len(self.db.tables["user_memory"]), 1)

        # Deleting a save removes it everywhere: row, frames, stored images, and the recap.
        self.db.uploaded[f"{nid}/frame_000.jpg"] = bytes([0xFF, 0xD8]) + b"x"
        self.assertEqual(self.client.delete(f"/notes/{nid}", headers={"Authorization": "Bearer u2"}).status_code, 404)
        self.assertEqual(self.client.delete(f"/notes/{nid}", headers=self.headers).json(), {"success": True})
        self.assertFalse([n for n in self.db.tables["notes"] if n["id"] == nid])
        self.assertFalse([k for k in self.db.uploaded if k.startswith(nid + "/")])
        recap = self.client.get("/memory/recap", headers=self.headers).json()
        self.assertFalse([a for a in recap["open_actions"] if a["note"]["id"] == nid])

    def test_without_free_reels_or_key_the_link_is_kept_and_waits(self):
        self.fixture_providers()
        self.db.free_reels_left = 0
        self.db.tables["user_ai_usage"].append({"user_id": "u1", "free_reels_used": 5})
        media = AsyncMock()
        with patch.object(processor.downloader, "download_from_url", media):
            r = self.client.post("/process/url", headers=self.headers,
                                 params={"url": "https://www.instagram.com/reel/fixture5/"})
        self.assertEqual(r.status_code, 200, r.text)
        self.assertEqual(r.json()["ai"], {"mode": "none", "free_left": 0})
        row = self.client.get(f"/notes/{r.json()['note_id']}", headers=self.headers).json()
        self.assertEqual(row["status"], "failed")
        self.assertEqual(row["error_code"], "needs_ai_key")
        self.assertIn("Groq key", row["error_message"])
        self.assertEqual(row["original_url"], "https://www.instagram.com/reel/fixture5/")
        media.assert_not_awaited()  # nothing is spent before keys are chosen

    def test_free_reel_is_counted_once_across_retries(self):
        self.fixture_providers()
        self.db.free_reels_left = 1
        fail_once = AsyncMock(side_effect=[RuntimeError("network down"), (str(self.clip),
                              {"title": "Fixture", "duration": 6, "thumbnail": "", "platform": "instagram"})])
        with patch.object(processor.downloader, "download_from_url", fail_once), \
                patch.object(processor.page_reader, "read_page", new_callable=AsyncMock, return_value=None):
            r = self.client.post("/process/url", headers=self.headers,
                                 params={"url": "https://www.instagram.com/reel/fixture6/"})
            nid = r.json()["note_id"]
            self.assertEqual(r.json()["ai"]["mode"], "free")
            self.assertEqual(self.client.get(f"/notes/{nid}", headers=self.headers).json()["status"], "failed")
            self.assertEqual(self.client.post(f"/notes/{nid}/retry", headers=self.headers).status_code, 200)
        row = self.client.get(f"/notes/{nid}", headers=self.headers).json()
        self.assertEqual(row["status"], "done", row.get("error_message"))
        self.assertEqual(row["ai_keys"], "free")
        self.assertEqual(self.db.free_reels_left, 0)

    def test_own_key_is_used_and_a_rejected_key_is_reported(self):
        self.db.own_keys["u1"] = [{"provider": "groq", "secret": "gsk_own_fixture_key_1234", "status": "ok"}]
        self.db.tables["user_ai_keys"].append({"user_id": "u1", "provider": "groq", "status": "ok"})
        seen = []

        async def rejecting_llm(**kwargs):
            seen.append(ai_keys.current())
            raise NS_error(401)

        class NS_error(Exception):
            def __init__(self, status): self.status_code = status

        self.fixture_providers()
        media = AsyncMock(return_value=(str(self.clip), {"title": "Fixture", "duration": 6, "thumbnail": "",
                                                         "platform": "instagram"}))
        with patch.object(processor.downloader, "download_from_url", media), \
                patch.object(processor.summarizer, "_complete", rejecting_llm):
            r = self.client.post("/process/url", headers=self.headers,
                                 params={"url": "https://www.instagram.com/reel/fixture7/"})
        self.assertEqual(r.json()["ai"]["mode"], "own")
        row = self.client.get(f"/notes/{r.json()['note_id']}", headers=self.headers).json()
        self.assertEqual(seen[0].source, "own")
        self.assertEqual(seen[0].groq, "gsk_own_fixture_key_1234")
        self.assertIsNone(seen[0].jina)  # the app's Jina key is never lent to an own-key job
        self.assertEqual(row["status"], "failed")
        self.assertEqual(row["error_code"], "ai_key_rejected")
        self.assertEqual(row["ai_keys"], "own")
        self.assertEqual(self.db.free_reels_left, 5)
        self.assertEqual(self.db.tables["user_ai_keys"][0]["status"], "invalid")
        overview = self.client.get("/account/ai", headers=self.headers).json()
        self.assertNotIn("gsk_own_fixture_key_1234", json.dumps(overview))

    def test_auth_and_request_validation_before_queue(self):
        params = {"url":"https://www.instagram.com/reel/fixture3/"}
        self.assertEqual(self.client.get("/health").json(), {"status": "ok"})
        self.assertEqual(self.client.post("/process/url", params=params).status_code, 422)
        self.assertEqual(self.client.post("/process/url", params=params, headers={"Authorization":"Bearer nonexistent"}).status_code, 401)
        self.assertEqual(self.client.post("/process/url", params={"url":"no-url"}, headers=self.headers).status_code, 400)
        files = {"file":("fixture.txt", b"not media", "text/plain")}
        self.assertEqual(self.client.post("/process/upload", files=files, headers={"Authorization":"Bearer nonexistent"}).status_code, 401)
        self.assertEqual(self.client.post("/process/upload", files=files, headers=self.headers).status_code, 400)
        self.assertEqual(self.db.tables["notes"], [])

if __name__ == "__main__":
    from socket import socket
    # Run only local ASGI, real ffmpeg/OpenCV, and fixtures; block Python network calls.
    def deny(*args, **kwargs):
        raise AssertionError("Unexpected external connection")

    with patch.object(socket, "connect", deny), patch.object(socket, "connect_ex", deny):
        setup_fixture()
        from fastapi.testclient import TestClient
        from main import app
        from routes import memory, notes, process
        from services import ai_keys, processor
        from services.content_details import DETAILS_KEY

        unittest.main(verbosity=2)
