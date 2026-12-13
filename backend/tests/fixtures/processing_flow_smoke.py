"""Offline FastAPI smoke test; run from the backend directory with PYTHONPATH=."""
import asyncio
import copy
import json
import operator
import os
import pathlib
import subprocess
import tempfile
import unittest
import uuid
from datetime import datetime, timedelta, timezone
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

COMPARE = {"eq": operator.eq, "gt": operator.gt, "gte": operator.ge, "lt": operator.lt}

def compare_key(field, value):
    """*_at columns compare as times, whichever ISO form ('Z' or '+00:00') each side uses."""
    if field.endswith("_at") and isinstance(value, str):
        return datetime.fromisoformat(value.replace("Z", "+00:00"))
    return value

def compare(field, op, want):
    if op == "is":
        assert want == "null"
        return lambda v: v is None
    return lambda v: v is not None and COMPARE[op](compare_key(field, v), compare_key(field, want))

def split_top(text):
    parts, depth, start = [], 0, 0
    for i, ch in enumerate(text):
        depth += (ch == "(") - (ch == ")")
        if ch == "," and depth == 0:
            parts.append(text[start:i]); start = i + 1
    return parts + [text[start:]]

def logic(kind, text):
    """Row predicate for PostgREST or=(...) / and(...) filters such as a.gt."x",and(a.eq."x",b.gt."y")."""
    tests = []
    for part in split_top(text):
        if part.startswith(("and(", "or(")):
            inner_kind, inner = part.split("(", 1)
            tests.append(logic(inner_kind, inner[:-1]))
        else:
            field, op, value = part.split(".", 2)
            tests.append(lambda row, f=field, check=compare(field, op, int(value) if value.isdigit() else value.strip('"')): check(row.get(f)))
    combine = all if kind == "and" else any
    return lambda row: combine(test(row) for test in tests)

class Query:
    def __init__(self, db, name):
        self.db, self.name, self.operation, self.args = db, name, "select", None
        self.filters, self.one, self.take, self.conflict, self.orders = [], False, None, None, []

    def insert(self, args):
        self.operation, self.args = "insert", args
        return self

    def upsert(self, args, on_conflict=None, ignore_duplicates=False, **kwargs):
        self.operation, self.args, self.conflict = "insert", args, on_conflict
        self.keep_existing = ignore_duplicates  # ON CONFLICT DO NOTHING
        return self

    def delete(self):
        self.operation = "delete"
        return self

    def update(self, args):
        self.operation, self.args = "update", args
        return self

    def select(self, *_): return self
    def order(self, field, desc=False, **k):
        self.orders.append((field, desc))
        return self

    def eq(self, field, value):
        self.filters.append((field, lambda v, want=value: v == want))
        return self

    def in_(self, field, values):
        self.filters.append((field, lambda v, allowed=tuple(values): v in allowed))
        return self

    def lt(self, field, value):
        self.filters.append((field, compare(field, "lt", value)))
        return self

    def is_(self, field, value):
        assert value == "null"
        self.filters.append((field, lambda v: v is None))
        return self

    def gt(self, field, value):
        self.filters.append((field, compare(field, "gt", value)))
        return self

    def gte(self, field, value):
        self.filters.append((field, compare(field, "gte", value)))
        return self

    def or_(self, filters):
        self.filters.append((None, logic("or", filters)))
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
            inserted = []
            for row in rows:
                if self.conflict:  # upsert: replace the row with the same conflict key
                    keys = self.conflict.split(",")
                    if getattr(self, "keep_existing", False) and any(
                            all(old.get(k) == row.get(k) for k in keys) for old in table):
                        continue
                    table[:] = [old for old in table if any(old.get(k) != row.get(k) for k in keys)]
                if self.name == "collections":  # the primary key and uq_collections_user_name
                    key = (row["user_id"], row["name"].strip().lower())
                    if any(old["id"] == row.get("id") or (old["user_id"], old["name"].strip().lower()) == key
                           for old in table):
                        raise ValueError("duplicate key value violates unique constraint")
                    row.setdefault("source", "ai"); row.setdefault("emoji", None); row.setdefault("description", None)
                    row.setdefault("created_at", self.db.tick()); row.setdefault("updated_at", row["created_at"])
                if self.name == "note_collections":
                    if (not any(c["id"] == row["collection_id"] for c in self.db.tables["collections"])
                            or not any(n["id"] == row["note_id"] for n in self.db.tables["notes"])):
                        raise ValueError("insert on note_collections violates foreign key constraint")
                    row.setdefault("added_by", "ai"); row.setdefault("created_at", self.db.tick())
                inserted.append(row)
                if self.name == "notes":
                    row.setdefault("user_state", "new"); row.setdefault("open_count", 0)
                    row.setdefault("next_actions", []); row.setdefault("evidence", "video")
                    row.setdefault("facts_version", None); row.setdefault("facts_attempts", 0)
                    row.setdefault("updated_at", self.db.tick())
                row.setdefault("id", str(uuid.uuid4()))
                table.append(row)
                if self.name == "notes": self.db.transitions.setdefault(row["id"], []).append(row["status"])
            self.db.touch_parents(self.name, inserted)
            return NS(data=copy.deepcopy(inserted))
        rows = [row for row in table
                if all(test(row if field is None else row.get(field)) for field, test in self.filters)]
        if self.operation == "delete":
            table[:] = [row for row in table if row not in rows]
            self.db.touch_parents(self.name, rows)
            # ON DELETE CASCADE to note_collections (which touches the saves in it)
            column = {"notes": "note_id", "collections": "collection_id"}.get(self.name)
            if column and rows:
                Query(self.db, "note_collections").in_(column, [row["id"] for row in rows]).delete().execute()
            if self.name == "notes":  # the notes_record_deleted trigger
                for row in rows:
                    Query(self.db, "deleted_notes").upsert({"user_id": row["user_id"], "note_id": row["id"],
                        "deleted_at": self.db.tick()}, on_conflict="user_id,note_id").execute()
            return NS(data=copy.deepcopy(rows))
        if self.operation == "update":
            if self.name == "collections" and "name" in self.args:  # uq_collections_user_name on a rename
                for row in rows:
                    key = (row["user_id"], self.args["name"].strip().lower())
                    if any(old is not row and (old["user_id"], old["name"].strip().lower()) == key for old in table):
                        raise ValueError("duplicate key value violates unique constraint")
            for row in rows:
                row.update(copy.deepcopy(self.args))
                if self.name in ("notes", "collections"):
                    row["updated_at"] = self.db.tick()  # the *_updated_at triggers
                if self.name == "notes" and "status" in self.args:
                    self.db.transitions[row["id"]].append(row["status"])
            self.db.touch_parents(self.name, rows)
            return NS(data=copy.deepcopy(rows))
        for field, desc in reversed(self.orders):
            rows.sort(key=lambda row, f=field: (row.get(f) is None, compare_key(f, row.get(f))), reverse=desc)
        links = self.db.tables["note_collections"]
        if self.name == "notes":
            rows = [{**row, "note_frames": [frame for frame in self.db.tables["note_frames"] if frame["note_id"] == row["id"]],
                "note_tags": [tag for tag in self.db.tables["note_tags"] if tag["note_id"] == row["id"]],
                "note_collections": [{"collection_id": link["collection_id"]} for link in links
                                     if link["note_id"] == row["id"]]} for row in rows]
        if self.name == "collections":  # note_collections(count)
            rows = [{**row, "note_collections": [{"count": sum(link["collection_id"] == row["id"] for link in links)}]}
                    for row in rows]
        return NS(data=copy.deepcopy((rows[0] if rows else None) if self.one else rows[:self.take]))

class FakeSupabase:
    def __init__(self):
        self.tables = {key: [] for key in ("notes", "note_frames", "note_tags", "note_embeddings", "user_memory",
                                           "user_ai_keys", "user_ai_usage", "deleted_notes", "applied_ops",
                                           "collections", "note_collections", "topics", "note_topics",
                                           "note_facts")}
        self.free_reels_left = 5   # claim_free_reel allowance in this fixture
        self.own_keys = {}         # user_id -> [{provider, secret, status}] as get_user_ai_keys returns
        self.uploaded, self.transitions = {}, {}
        self.auth, self.storage = self, self
        self.reject_images = 0
        self.clock = datetime.now(timezone.utc)  # the database's now(); every write moves it 1 ms

    def tick(self):
        self.clock += timedelta(milliseconds=1)
        return self.clock.isoformat()

    def touch_parents(self, name, rows):  # the note_tags / note_frames / note_collections touch triggers
        if name in ("note_tags", "note_frames", "note_collections"):
            ids = {row.get("note_id") for row in rows}
            for note in self.tables["notes"]:
                if note["id"] in ids: note["updated_at"] = self.tick()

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
        if name == "replace_note_facts":
            def replace():
                nid = params["p_note_id"]
                note = next((n for n in self.tables["notes"]
                             if n["id"] == nid and n["user_id"] == params["p_user_id"]), None)
                if not note:
                    return NS(data=False)
                for table in ("note_facts", "note_topics"):
                    self.tables[table] = [r for r in self.tables[table] if r["note_id"] != nid]
                self.tables["note_facts"] += [{"note_id": nid, **f} for f in copy.deepcopy(params["p_facts"])]
                self.tables["note_topics"] += [{"note_id": nid, "topic_id": t} for t in params["p_topic_ids"]]
                note.update(facts_version=params["p_version"], facts_at=datetime.now(timezone.utc).isoformat(),
                            facts_attempts=0, updated_at=self.tick())
                return NS(data=True)
            return NS(execute=replace)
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
        for module in (notes, process, processor, memory, ai_keys, collections, collections_routes, facts):
            p = patch.object(module, "supabase", self.db)
            p.start(); self.addCleanup(p.stop)
        p = patch.object(facts, "start_upgrade", return_value=0)  # tested in ReelFacts
        p.start(); self.addCleanup(p.stop)
        p = patch.object(cover_backfill, "start", return_value=0)  # tested in tests/test_cover.py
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
            if kwargs["model"] == "openai/gpt-oss-20b":  # the facts step, after the save is done
                prompt = kwargs["messages"][0]["content"]
                assert "[1] Add two apples." in prompt and "Apples and a mixing bowl" in prompt
                reply = {"topics": ["cooking"], "facts": [{"kind": "technique", "name": "Add apples", "detail": None,
                                                           "source": "speech", "timestamp_seconds": 1}]}
                return NS(choices=[NS(message=NS(content=json.dumps(reply)))])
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
        self.assertEqual([f["name"] for f in self.db.tables["note_facts"] if f["note_id"] == nid], ["Add apples"])
        topics = {t["id"]: t["name"] for t in self.db.tables["topics"]}
        self.assertEqual([topics[t["topic_id"]] for t in self.db.tables["note_topics"] if t["note_id"] == nid], ["Cooking"])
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
        # The platform's picture couldn't be kept: our own first frame, not a link that expires.
        row = self.assert_completed_note(result)
        self.assertEqual(row["duration_seconds"], 6)
        self.assertEqual(row["platform"], "instagram")
        media.assert_awaited_once()

    def test_sharp_cover_is_kept_in_our_bucket(self):
        # The platform's own cover, full size, copied into our bucket as soon as it is known.
        from PIL import Image
        self.fixture_providers()
        thumb = "https://source.invalid/sharp.jpg"
        asked = []

        async def big_cover(url, path):
            asked.append(url)
            Image.new("RGB", (1080, 1920), (200, 80, 30)).save(path, "PNG")
            return True

        media = AsyncMock(return_value=(str(self.clip), {"title":"Fixture", "duration":6, "thumbnail":thumb, "platform":"instagram"}))
        with patch.object(processor.downloader, "download_from_url", media), \
                patch.object(processor.page_reader, "download_image", big_cover):
            result = self.client.post("/process/url", headers=self.headers, params={"url":"https://www.instagram.com/reel/fixture9/"})
        nid = result.json()["note_id"]
        kept = f"https://storage.invalid/{nid}/cover.jpg"
        row = self.assert_completed_note(result, source_thumbnail=kept)
        self.assertEqual(asked, [thumb])
        self.assertEqual(row["metadata"]["source_thumbnail"], thumb)
        with Image.open(__import__("io").BytesIO(self.db.uploaded[f"{nid}/cover.jpg"])) as img:
            self.assertEqual(img.size, (1080, 1920))
            self.assertEqual(img.format, "JPEG")

    def test_youtube_caption_path_skips_downloader(self):
        self.fixture_providers()
        link = "https://youtu.be/AbCDef12345"
        thumb = "https://source.invalid/youtube.jpg"
        metadata = AsyncMock(return_value={"title":"Fixture captions", "thumbnail":thumb, "platform":"youtube"})
        segments = [{"text":"Add two apples.", "start":1, "end":2}]
        no_cover = AsyncMock(return_value=False)   # offline: every cover link fails, the note keeps the source's
        with patch.object(processor.youtube, "get_metadata", metadata), \
                patch.object(processor.page_reader, "download_image", no_cover), \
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
        # Sharpest first: maxres, then sd, then what oEmbed gave.
        self.assertEqual([c.args[0] for c in no_cover.await_args_list],
                         ["https://i.ytimg.com/vi/AbCDef12345/maxresdefault.jpg",
                          "https://i.ytimg.com/vi/AbCDef12345/sddefault.jpg", thumb])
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
                    patch.object(processor.page_reader, "download_image", AsyncMock(return_value=False)), \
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
        self.assertEqual(len(seen), 1)  # a rejected key is never retried as a bad reply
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

    def test_pipeline_files_the_save_in_collections_once(self):
        self.fixture_providers()
        self.db.table("collections").insert({"user_id": "u1", "name": "Recipe", "source": "user"}).execute()
        prompts = []

        async def llm(**kwargs):
            prompts.append(kwargs["messages"][1]["content"])
            result = {"title": "Apple recipe", "category": "Other", "summary": "A test recipe.", "key_points": ["Add apples"],
                      "suggested_tags": ["Cooking"], "collections": ["recipes ", "apple desserts", "Recipes"]}
            return NS(choices=[NS(message=NS(content=json.dumps(result)))])

        media = AsyncMock(return_value=(str(self.clip), {"title": "Fixture", "duration": 6, "platform": "instagram"}))
        with patch.object(processor.downloader, "download_from_url", media), \
                patch.object(processor.summarizer, "_complete", llm):
            nid = self.client.post("/process/url", headers=self.headers,
                                   params={"url": "https://www.instagram.com/reel/fixture-col/"}).json()["note_id"]
            row = self.client.get(f"/notes/{nid}", headers=self.headers).json()
            self.assertEqual(row["status"], "done", row.get("error_message"))
            self.assertIn('"collections": ["1-2 theme names (1-3 words) for shelves this save belongs on"]', prompts[0])
            self.assertIn("The user already has these collections: Recipe. Reuse one whenever the save fits its theme", prompts[0])
            names = {c["id"]: c["name"] for c in self.db.tables["collections"]}
            # "recipes " reuses "Recipe"; "apple desserts" is new, and made by the AI.
            self.assertEqual(sorted(names.values()), ["Apple desserts", "Recipe"])
            self.assertEqual(sorted(names[c["collection_id"]] for c in row["note_collections"]), ["Apple desserts", "Recipe"])
            self.assertEqual({c["name"]: c["source"] for c in self.db.tables["collections"]},
                             {"Recipe": "user", "Apple desserts": "ai"})
            # Running the pipeline again (a retry) adds nothing twice.
            next(n for n in self.db.tables["notes"] if n["id"] == nid)["status"] = "failed"
            self.assertEqual(self.client.post(f"/notes/{nid}/retry", headers=self.headers).status_code, 200)
        self.assertIn("Apple desserts", prompts[1])
        self.assertEqual(len(self.db.tables["collections"]), 2)
        self.assertEqual(len(self.db.tables["note_collections"]), 2)
        listed = self.client.get("/collections", headers=self.headers).json()["collections"]
        self.assertEqual([(c["name"], c["count"]) for c in listed], [("Apple desserts", 1), ("Recipe", 1)])

    def test_summary_retries_once_on_a_bad_reply(self):
        self.fixture_providers()
        fixture_llm = processor.summarizer._complete

        class ProviderError(Exception):
            def __init__(self, status, message=""):
                super().__init__(message)
                self.status_code = status

        def reply(text): return NS(choices=[NS(message=NS(content=text))])
        cases = [
            ("json_validate_failed", [ProviderError(400, "Error code: 400 - {'error': {'code': 'json_validate_failed'}}"),
                                      None], "done", 2),
            ("empty reply", [reply(""), None], "done", 2),
            ("cut off twice", [reply('{"title": "Ap'), reply('{"title"')], "failed", 2),
            ("rate limit", [ProviderError(429), None], "failed", 1),
        ]
        media = AsyncMock(return_value=(str(self.clip), {"title": "Fixture", "duration": 6, "platform": "instagram"}))
        for n, (label, script, status, calls) in enumerate(cases):
            seen = []

            async def llm(**kwargs):
                step = script[len(seen)]
                seen.append(step)
                if step is None:
                    return await fixture_llm(**kwargs)
                if isinstance(step, Exception):
                    raise step
                return step

            with self.subTest(label), patch.object(processor.downloader, "download_from_url", media), \
                    patch.object(processor.summarizer, "_complete", llm):
                nid = self.client.post("/process/url", headers=self.headers,
                                       params={"url": f"https://www.instagram.com/reel/fixture-retry{n}/"}).json()["note_id"]
                row = self.client.get(f"/notes/{nid}", headers=self.headers).json()
                self.assertEqual((row["status"], len(seen)), (status, calls), row.get("error_message"))
        self.assertEqual(row["error_code"], "ai_key_limited")  # a 429 keeps its key-problem mapping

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

class ReelFacts(unittest.TestCase):
    """Reading saves for facts and topics (docs/reel-facts.md)."""
    def setUp(self):
        self.db = FakeSupabase()
        self.client = TestClient(app)
        self.headers = {"Authorization": "Bearer u1"}
        for module in (notes, process, processor, memory, ai_keys, sync, collections, collections_routes, facts):
            p = patch.object(module, "supabase", self.db)
            p.start(); self.addCleanup(p.stop)
        for module, name, value in ((facts, "PAUSE_S", 0), (facts.summarizer, "_complete", self.llm),
                                    (collections, "start_backfill", lambda *a, **k: 0),
                                    (cover_backfill, "start", lambda *a, **k: 0)):
            p = patch.object(module, name, value)
            p.start(); self.addCleanup(p.stop)
        facts._upgrading.clear()
        self.db.own_keys["u1"] = [{"provider": "groq", "secret": "gsk_own_fixture_key_1234", "status": "ok"}]
        self.calls, self.fail = [], None

    async def llm(self, **kwargs):
        self.calls.append(kwargs)
        if self.fail:
            raise self.fail
        reply = {"topics": ["chess"], "facts": [
            {"kind": "person", "name": "Carlsen", "detail": None, "source": "screen", "timestamp_seconds": 3},
            {"kind": "person", "name": "Anand", "detail": None, "source": "screen", "timestamp_seconds": 3}]}
        return NS(choices=[NS(message=NS(content=json.dumps(reply)))])

    def add_note(self, user="u1", **fields):
        row = {"user_id": user, "status": "done", "title": "Endgame", "intent": "learn", "created_at": self.db.tick(),
               "transcript": [{"start": 3, "text": "Carlsen to move"}]}
        return self.db.table("notes").insert({**row, **fields}).execute().data[0]["id"]

    def open_app(self):
        r = self.client.get("/sync/changes?visit=true", headers=self.headers)
        self.assertEqual(r.status_code, 200, r.text)

    def test_old_saves_are_upgraded_on_a_visit_a_few_a_day(self):
        ids = [self.add_note() for _ in range(facts.UPGRADES_PER_DAY + 3)]
        skipped = [self.add_note(status="failed"), self.add_note(user="u2"), self.add_note(facts_attempts=3)]
        self.open_app()
        done = {n["id"] for n in self.db.tables["notes"] if n["facts_version"]}
        self.assertEqual(done, set(ids[3:]))  # the newest first, and no more than a day's share
        self.assertFalse(done & set(skipped))
        self.open_app()
        self.assertEqual(len(self.calls), facts.UPGRADES_PER_DAY)
        # A day later the rest follow.
        for note in self.db.tables["notes"]:
            if note.get("facts_at"):
                note["facts_at"] = (datetime.now(timezone.utc) - timedelta(days=1, minutes=1)).isoformat()
        self.open_app()
        self.assertEqual(len(self.calls), len(ids))
        # One shared topic for all of them, and the player the save never mentions was dropped.
        self.assertEqual([t["name"] for t in self.db.tables["topics"]], ["Chess"])
        self.assertEqual({f["name"] for f in self.db.tables["note_facts"]}, {"Carlsen"})
        self.assertEqual(self.calls[0]["model"], "openai/gpt-oss-20b")

    def test_no_own_key_no_upgrade(self):
        self.db.own_keys.clear()
        self.add_note()
        self.open_app()
        self.assertEqual(self.calls, [])

    def test_a_limit_stops_the_pass_without_blaming_the_key_or_the_save(self):
        self.fail = type("Limited", (Exception,), {"status_code": 429})("slow down")
        for _ in range(3):
            self.add_note()
        self.open_app()
        self.assertEqual(len(self.calls), 1)
        self.assertEqual({n["facts_attempts"] for n in self.db.tables["notes"]}, {0})
        self.assertEqual(self.db.tables["user_ai_keys"], [])
        self.fail = None
        self.open_app()
        self.assertTrue(all(n["facts_version"] for n in self.db.tables["notes"]))

    def test_a_save_that_keeps_failing_is_left_alone(self):
        self.fail = RuntimeError("odd reply")
        self.add_note()
        for _ in range(5):
            self.open_app()
        self.assertEqual(len(self.calls), facts.MAX_ATTEMPTS)
        self.assertEqual(self.db.tables["notes"][0]["status"], "done")

    def test_the_visit_works_before_the_migration_is_applied(self):
        self.add_note()
        with patch.object(facts, "pending", side_effect=RuntimeError("column notes.facts_at does not exist")):
            self.open_app()
        self.assertEqual(self.calls, [])

    def test_a_new_reel_keeps_its_on_screen_text_and_facts(self):
        frame = {"index": 0, "timestamp_seconds": 3, "public_url": "x", "description": "A board", "ocr_text": "CARLSEN"}
        nid = self.add_note(transcript=[], facts_version=None)
        asyncio.run(processor._save_frames_to_db(nid, [frame]))
        with ai_keys.using(ai_keys.own_keys("u1")):
            asyncio.run(facts.extract_quietly("u1", nid))
        self.assertEqual(self.db.tables["note_frames"][0]["ocr_text"], "CARLSEN")
        self.assertIn("[3] CARLSEN", self.calls[0]["messages"][0]["content"])
        self.assertEqual([f["name"] for f in self.db.tables["note_facts"]], ["Carlsen"])
        self.fail = RuntimeError("busy")
        with ai_keys.using(ai_keys.own_keys("u1")):
            asyncio.run(facts.extract_quietly("u1", nid))  # never raises
        self.assertEqual(self.db.tables["notes"][0]["status"], "done")


class LocalFirstSync(unittest.TestCase):
    """GET /sync/changes and POST /sync/ops (docs/local-first-sync.md)."""
    def setUp(self):
        self.db = FakeSupabase()
        self.client = TestClient(app)
        self.headers = {"Authorization": "Bearer u1"}
        for module in (notes, process, processor, memory, ai_keys, sync, collections, collections_routes, facts):
            p = patch.object(module, "supabase", self.db)
            p.start(); self.addCleanup(p.stop)
        p = patch.object(sync, "utcnow", lambda: self.db.clock)  # one clock for the server and the fake database
        p.start(); self.addCleanup(p.stop)
        p = patch.object(facts, "start_upgrade", return_value=0)  # tested in ReelFacts
        p.start(); self.addCleanup(p.stop)
        p = patch.object(cover_backfill, "start", return_value=0)  # tested in tests/test_cover.py
        p.start(); self.addCleanup(p.stop)

    def add_note(self, user="u1", **fields):
        row = {"user_id": user, "status": "done", "title": "Saved", "original_url": "https://www.instagram.com/reel/x/"}
        return self.db.table("notes").insert({**row, **fields}).execute().data[0]["id"]

    def pull(self, cursor=None, user="u1", **params):
        r = self.client.get("/sync/changes", headers={"Authorization": f"Bearer {user}"},
                            params={**params, **({"cursor": cursor} if cursor else {})})
        self.assertEqual(r.status_code, 200, r.text)
        return r.json()

    def push(self, *ops):
        r = self.client.post("/sync/ops", headers=self.headers, json={"ops": list(ops)})
        self.assertEqual(r.status_code, 200, r.text)
        return r.json()

    @staticmethod
    def op(kind, note_id, **args):
        return {"id": str(uuid.uuid4()), "type": kind, "note_id": note_id, "args": args, "at": "2026-12-11T10:00:00Z"}

    def outcomes(self, response): return [r["outcome"] for r in response["results"]]

    def test_first_sync_then_only_changed_rows(self):
        a, b = self.add_note(), self.add_note()
        self.add_note(user="u2")
        self.db.clock += timedelta(minutes=10)
        first = self.pull(visit="true")
        self.assertEqual({n["id"] for n in first["notes"]}, {a, b})
        self.assertEqual((first["deleted"], first["more"]), ([], False))
        self.assertEqual(first["memory"]["last_seen_at"], self.db.clock.isoformat())
        self.assertIsNone(sync.decode_cursor(first["cursor"])[1])

        self.db.clock += timedelta(minutes=10)
        self.assertEqual(self.pull(first["cursor"])["notes"], [])
        self.push(self.op("action_add", b, action_id="t1", text="Try it"))
        self.client.post(f"/notes/{a}/tags", headers=self.headers, params={"tag": "later"})  # a tag change counts
        later = self.pull(first["cursor"])
        self.assertEqual({n["id"] for n in later["notes"]}, {a, b})
        self.assertEqual(later["memory"], first["memory"])  # visit=false never moves visit memory
        self.assertEqual(self.client.get("/sync/changes", headers=self.headers, params={"cursor": "nope"}).status_code, 400)

    def test_pagination_returns_every_row_exactly_once(self):
        ids = {self.add_note() for _ in range(7)}
        for row in self.db.tables["notes"][:4]:
            row["updated_at"] = self.db.tables["notes"][0]["updated_at"]  # ties are ordered by id
        gone = self.add_note()
        self.client.delete(f"/notes/{gone}", headers=self.headers)
        seen, deleted, cursor, pages = [], [], None, 0
        while True:
            page = self.pull(cursor, limit=3)
            seen += [n["id"] for n in page["notes"]]
            deleted += page["deleted"]
            cursor, pages = page["cursor"], pages + 1
            if not page["more"]:
                break
        self.assertEqual(sorted(seen), sorted(ids))
        self.assertEqual((pages, deleted), (3, [gone]))  # tombstones come on the first page only

    def test_delete_op_leaves_a_tombstone(self):
        a, b = self.add_note(), self.add_note()
        self.db.clock += timedelta(minutes=10)
        first = self.pull()
        self.db.clock += timedelta(minutes=10)
        deleted = self.push(self.op("delete", a))
        self.assertEqual((self.outcomes(deleted), deleted["notes"]), (["applied"], []))
        later = self.pull(first["cursor"])
        self.assertEqual((later["deleted"], later["notes"]), ([a], []))
        self.assertEqual(self.pull(user="u2")["deleted"], [])
        self.assertEqual(self.outcomes(self.push(self.op("delete", a))), ["gone"])
        self.assertEqual([n["id"] for n in self.pull()["notes"]], [b])

    def test_replayed_batch_is_applied_once(self):
        nid = self.add_note()
        batch = [self.op("opened", nid), self.op("action_add", nid, action_id="todo-1", text="Bake it")]
        self.assertEqual(self.outcomes(self.push(*batch)), ["applied", "applied"])
        again = self.push(*batch)
        self.assertEqual(self.outcomes(again), ["duplicate", "duplicate"])
        [row] = again["notes"]
        self.assertEqual((row["open_count"], row["user_state"]), (1, "opened"))
        self.assertEqual([a["id"] for a in row["next_actions"]], ["todo-1"])

        state = self.op("state", nid, user_state="archived")
        with patch.object(sync, "_record", side_effect=RuntimeError("database down")):
            failed = self.client.post("/sync/ops", headers=self.headers, json={"ops": [state]})
        self.assertEqual(failed.status_code, 503)  # not recorded: the phone sends it again
        self.assertEqual(self.outcomes(self.push(state)), ["applied"])

    def test_action_add_keeps_the_phone_id_and_ticks_close_the_save(self):
        nid = self.add_note()
        add = self.op("action_add", nid, action_id="phone-a1", text="  Try   it ")
        row = self.push(add)["notes"][0]
        self.assertEqual(row["next_actions"], [{"id": "phone-a1", "text": "Try it", "done": False, "source": "user"}])
        same = self.push({**add, "id": str(uuid.uuid4())})  # the same to-do under a new op id
        self.assertEqual(self.outcomes(same), ["applied"])
        self.assertEqual(len(same["notes"][0]["next_actions"]), 1)
        bad = self.push(self.op("action_add", nid, action_id="no spaces!", text="x"))
        self.assertEqual(self.outcomes(bad), ["rejected"])
        done = self.push(self.op("action_done", nid, action_id="phone-a1", done=True))["notes"][0]
        self.assertEqual(done["user_state"], "done")
        reopened = self.push(self.op("action_done", nid, action_id="phone-a1", done=False))["notes"][0]
        self.assertEqual(reopened["user_state"], "opened")
        self.assertEqual(self.push(self.op("action_delete", nid, action_id="phone-a1"))["notes"][0]["next_actions"], [])

    def test_reminders_are_set_moved_and_cleared(self):
        nid = self.add_note()
        row = self.push(self.op("remind", nid, remind_at="2027-01-05T03:30:00.000Z"))["notes"][0]
        self.assertTrue(row["remind_at"].startswith("2027-01-05T03:30:00"))
        bad = self.push(self.op("remind", nid, remind_at="soon"), self.op("remind", nid, remind_at=7))
        self.assertEqual(self.outcomes(bad), ["rejected", "rejected"])
        self.assertIsNone(self.push(self.op("remind", nid, remind_at=None))["notes"][0]["remind_at"])

    def test_gone_rejected_and_limits(self):
        mine, theirs = self.add_note(), self.add_note(user="u2")
        full = self.add_note(next_actions=[{"id": f"a{i}", "text": "t", "done": False} for i in range(12)])
        result = self.push(
            self.op("state", mine, user_state="nope"),
            self.op("opened", str(uuid.uuid4())),
            self.op("opened", theirs),
            self.op("teleport", mine),
            self.op("retry", mine),
            self.op("action_add", full, action_id="a12", text="One more"),
            self.op("action_done", mine, action_id="missing", done=True),
            self.op("state", mine, user_state="archived"),
        )
        self.assertEqual(self.outcomes(result),
                         ["rejected", "gone", "gone", "rejected", "rejected", "rejected", "rejected", "applied"])
        self.assertIn("12 open to-dos", result["results"][5]["detail"])
        self.assertEqual({n["id"] for n in result["notes"]}, {mine, full})
        self.assertEqual(next(n for n in self.db.tables["notes"] if n["id"] == theirs)["open_count"], 0)
        too_many = [self.op("opened", mine) for _ in range(51)]
        self.assertEqual(self.client.post("/sync/ops", headers=self.headers, json={"ops": too_many}).status_code, 422)
        self.assertEqual(self.client.post("/sync/ops", json={"ops": []}).status_code, 422)

class LivingCollections(unittest.TestCase):
    """Collections routes, the command box, organizing old saves and collection sync ops (docs/collections.md)."""
    def setUp(self):
        self.db = FakeSupabase()
        self.client = TestClient(app)
        self.headers = {"Authorization": "Bearer u1"}
        for module in (notes, process, processor, memory, ai_keys, sync, collections, collections_routes, facts):
            p = patch.object(module, "supabase", self.db)
            p.start(); self.addCleanup(p.stop)
        p = patch.object(sync, "utcnow", lambda: self.db.clock)
        p.start(); self.addCleanup(p.stop)
        p = patch.object(facts, "start_upgrade", return_value=0)  # tested in ReelFacts
        p.start(); self.addCleanup(p.stop)
        p = patch.object(cover_backfill, "start", return_value=0)  # tested in tests/test_cover.py
        p.start(); self.addCleanup(p.stop)
        collections._organizing.clear(); collections._organized.clear()  # per-process guards
        self.prompts = []

    def add_note(self, user="u1", **fields):
        # intent set: the memory-layer backfill (also started by a visit) stays out of these tests
        row = {"user_id": user, "status": "done", "title": "Saved", "category": "Other", "intent": "learn",
               "original_url": "https://www.instagram.com/reel/x/"}
        return self.db.table("notes").insert({**row, **fields}).execute().data[0]["id"]

    def own_key(self, user="u1"):
        self.db.own_keys[user] = [{"provider": "groq", "secret": "gsk_own_fixture_key_1234", "status": "ok"}]

    def fake_llm(self, answer):
        """answer(prompt, refs) -> the JSON reply; refs maps a save's title to its n<i> ref in the prompt."""
        async def llm(**kwargs):
            prompt = kwargs["messages"][-1]["content"]
            self.prompts.append(prompt)
            refs = {}
            for line in prompt.splitlines():
                parts = [part.strip() for part in line.split("|")]
                if len(parts) == 4 and parts[0][:1] == "n" and parts[0][1:].isdigit():
                    refs[parts[1]] = parts[0]
            return NS(choices=[NS(message=NS(content=json.dumps(answer(prompt, refs))))])
        p = patch.object(processor.summarizer, "_complete", llm)
        p.start(); self.addCleanup(p.stop)

    def names(self, user="u1"):
        return sorted(c["name"] for c in self.db.tables["collections"] if c["user_id"] == user)

    def links(self, note_id):
        return sorted(l["collection_id"] for l in self.db.tables["note_collections"] if l["note_id"] == note_id)

    def test_rest_routes(self):
        nid = self.add_note()
        made = self.client.post("/collections", headers=self.headers, json={"name": "  goa   trip "})
        self.assertEqual(made.status_code, 200, made.text)
        goa = made.json()
        self.assertEqual((goa["name"], goa["source"], goa["count"]), ("Goa trip", "user", 0))
        clash = self.client.post("/collections", headers=self.headers, json={"name": "Goa trips"})
        self.assertEqual(clash.status_code, 409)
        self.assertEqual(clash.json()["detail"]["collection"]["id"], goa["id"])
        self.assertIn("message", clash.json()["detail"])

        added = self.client.post(f"/notes/{nid}/collections", headers=self.headers, json={"collection_id": goa["id"]})
        self.assertEqual(added.json(), {"collection_ids": [goa["id"]]})
        self.client.post(f"/notes/{nid}/collections", headers=self.headers, json={"collection_id": goa["id"]})
        self.assertEqual(len(self.db.tables["note_collections"]), 1)  # adding twice is one row
        by_name = self.client.post(f"/notes/{nid}/collections", headers=self.headers, json={"name": "weeknight dinners"})
        self.assertEqual(len(by_name.json()["collection_ids"]), 2)
        dinners = next(c for c in self.db.tables["collections"] if c["name"] == "Weeknight dinners")
        self.assertEqual(self.client.post(f"/notes/{nid}/collections", headers=self.headers, json={}).status_code, 400)

        # No trailing slash: a 307 would drop the Authorization header cross-origin.
        listed = self.client.get("/collections", headers=self.headers, follow_redirects=False)
        self.assertEqual(listed.status_code, 200)
        self.assertEqual([(c["name"], c["count"]) for c in listed.json()["collections"]],
                         [("Goa trip", 1), ("Weeknight dinners", 1)])
        self.assertEqual(self.client.get("/collections/", headers=self.headers).status_code, 200)
        self.assertEqual(sorted(c["collection_id"] for c in self.client.get(f"/notes/{nid}", headers=self.headers)
                                .json()["note_collections"]), sorted([goa["id"], dinners["id"]]))
        self.assertEqual(self.client.get("/notes/", headers=self.headers).json()["notes"][0]["note_collections"][0].keys(),
                         {"collection_id"})

        other = {"Authorization": "Bearer u2"}
        self.assertEqual(self.client.get("/collections", headers=other).json(), {"collections": []})
        self.assertEqual(self.client.post(f"/notes/{nid}/collections", headers=other, json={"name": "Mine"}).status_code, 404)
        self.assertEqual(self.client.delete(f"/collections/{goa['id']}", headers=other).status_code, 404)

        rename = self.client.patch(f"/collections/{goa['id']}", headers=self.headers, json={"name": "weeknight dinner"})
        self.assertEqual(rename.status_code, 409)
        self.assertEqual(rename.json()["detail"]["collection"]["name"], "Weeknight dinners")
        edited = self.client.post(f"/collections/{goa['id']}", headers=self.headers,
                                  json={"name": "Goa 2027", "emoji": "🌴"}).json()  # POST alias used by Android
        self.assertEqual((edited["name"], edited["emoji"], edited["count"]), ("Goa 2027", "🌴", 1))
        self.assertEqual(self.client.patch(f"/collections/{uuid.uuid4()}", headers=self.headers, json={"name": "X"}).status_code, 404)
        self.assertEqual(self.client.patch("/collections/not-an-id", headers=self.headers, json={"name": "X"}).status_code, 404)

        removed = self.client.delete(f"/notes/{nid}/collections/{goa['id']}", headers=self.headers)
        self.assertEqual(removed.json(), {"collection_ids": [dinners["id"]]})
        self.assertEqual(self.client.delete(f"/collections/{dinners['id']}", headers=self.headers).json(), {"deleted": True})
        row = self.client.get(f"/notes/{nid}", headers=self.headers).json()
        self.assertEqual(row["note_collections"], [])  # the save itself stays
        self.assertEqual(self.names(), ["Goa 2027"])

    def test_limit_of_80_only_reuses(self):
        nid = self.add_note()
        for i in range(collections.MAX_COLLECTIONS):
            self.db.table("collections").insert({"user_id": "u1", "name": f"Shelf {i}"}).execute()
        full = self.client.post("/collections", headers=self.headers, json={"name": "Brand new"})
        self.assertEqual(full.status_code, 409)
        self.assertEqual(collections.assign("u1", nid, ["Brand new"]), [])
        self.assertEqual(len(collections.assign("u1", nid, ["shelf 7", "Another"])), 1)
        self.assertEqual(len(self.db.tables["collections"]), collections.MAX_COLLECTIONS)

    def test_command_applies_checked_operations(self):
        self.own_key()
        norma, creamy, beach = (self.add_note(title=t, category=c) for t, c in
                                (("Pasta alla norma", "Cooking"), ("Creamy pasta", "Cooking"), ("Goa beaches", "Travel")))
        recipes = self.client.post("/collections", headers=self.headers, json={"name": "Recipes"}).json()
        old = self.client.post("/collections", headers=self.headers, json={"name": "Old stuff"}).json()
        self.client.post(f"/notes/{norma}/collections", headers=self.headers, json={"collection_id": old["id"]})

        def answer(prompt, refs):
            return {"reply": "Done!", "operations": [
                {"op": "create", "name": "goa trip", "emoji": "🌴"},
                {"op": "add", "collection": "Goa trip", "notes": [refs["Goa beaches"], "n99"]},
                {"op": "add", "collection": "pasta nights", "notes": [refs["Pasta alla norma"], refs["Creamy pasta"]]},
                {"op": "rename", "collection": "recipe", "name": "Weeknight dinners"},
                {"op": "remove", "collection": "Old stuff", "notes": [refs["Pasta alla norma"]]},
                {"op": "delete", "collection": "old stuff"},
                {"op": "remove", "collection": "Nope", "notes": [refs["Creamy pasta"]]},
                {"op": "teleport"},
            ]}
        self.fake_llm(answer)
        r = self.client.post("/collections/command", headers=self.headers, json={"text": "Make a Goa trip collection"})
        self.assertEqual(r.status_code, 200, r.text)
        body = r.json()
        self.assertEqual(body["changes"], [
            {"op": "create", "collection": "Goa trip"},
            {"op": "add", "collection": "Goa trip", "count": 1},
            {"op": "create", "collection": "Pasta nights"},
            {"op": "add", "collection": "Pasta nights", "count": 2},
            {"op": "rename", "collection": "Recipes", "to": "Weeknight dinners"},
            {"op": "remove", "collection": "Old stuff", "count": 1},
            {"op": "delete", "collection": "Old stuff"},
        ])
        self.assertIn("unknown save n99", body["skipped"])
        self.assertIn('no collection called "Nope"', body["skipped"])
        self.assertTrue(body["reply"].startswith("Done!") and "Skipped:" in body["reply"])
        self.assertEqual(self.names(), ["Goa trip", "Pasta nights", "Weeknight dinners"])
        self.assertEqual([(c["name"], c["count"]) for c in body["collections"]],
                         [("Pasta nights", 2), ("Goa trip", 1), ("Weeknight dinners", 0)])
        self.assertEqual(next(c for c in self.db.tables["collections"] if c["name"] == "Goa trip")["emoji"], "🌴")
        self.assertEqual(next(c for c in self.db.tables["collections"] if c["id"] == recipes["id"])["name"],
                         "Weeknight dinners")
        self.assertEqual(len(self.links(beach)), 1)
        prompt = self.prompts[0]
        self.assertIn("Recipes | 0", prompt)
        self.assertIn("| Goa beaches | Travel |", prompt)
        self.assertIn("REQUEST: Make a Goa trip collection", prompt)

        other = {"Authorization": "Bearer u2"}
        needs = self.client.post("/collections/command", headers=other, json={"text": "Tidy up"})
        self.assertEqual(needs.status_code, 402)
        self.assertEqual(needs.json()["detail"]["code"], "needs_ai_key")
        self.assertEqual(self.client.post("/collections/organize", headers=other).status_code, 402)
        self.assertEqual(self.client.post("/collections/command", headers=self.headers, json={"text": "x" * 301}).status_code, 422)

    def test_organize_files_saves_without_a_collection(self):
        self.own_key()
        a, b, c = (self.add_note(title=t) for t in ("Goa beaches", "Goa shacks", "Pasta"))
        self.add_note(title="Broken", status="failed")
        filed = self.add_note(title="Filed already")
        self.client.post(f"/notes/{filed}/collections", headers=self.headers, json={"name": "Misc"})
        picks = {"Goa beaches": ["goa trip"], "Goa shacks": ["Goa trips", "beach food"], "Pasta": ["Pasta nights"]}
        self.fake_llm(lambda prompt, refs: {"collections": {ref: picks.get(title, []) for title, ref in refs.items()}})

        self.assertEqual(self.client.post("/collections/organize", headers=self.headers).json(), {"queued": 3})
        self.assertEqual(len(self.prompts), 1)  # one call per batch of up to 40 saves
        self.assertNotIn("Broken", self.prompts[0])
        self.assertNotIn("Filed already", self.prompts[0])
        self.assertIn("Misc", self.prompts[0])  # existing names are offered for reuse
        self.assertEqual(self.names(), ["Beach food", "Goa trip", "Misc", "Pasta nights"])
        self.assertEqual(len(self.links(b)), 2)
        self.assertTrue(self.links(a) and self.links(c))
        self.assertEqual(self.client.post("/collections/organize", headers=self.headers).json(), {"queued": 0})

        # It also starts by itself when the app opens, once per user per process.
        late = self.add_note(title="Pasta")
        self.client.get("/sync/changes", headers=self.headers, params={"visit": "true"})
        self.assertEqual((len(self.prompts), self.links(late)), (1, []))  # already organized in this process
        collections._organized.clear()
        self.client.get("/sync/changes", headers=self.headers)  # plain pulls never start it
        self.assertEqual(len(self.prompts), 1)
        self.client.get("/memory/recap", headers=self.headers, params={"visit": "true"})
        self.assertEqual(len(self.prompts), 2)
        self.assertEqual(len(self.links(late)), 1)
        self.client.get("/sync/changes", headers=self.headers, params={"visit": "true"})
        self.assertEqual(len(self.prompts), 2)

    def pull(self, cursor=None, **params):
        r = self.client.get("/sync/changes", headers=self.headers, params={**params, **({"cursor": cursor} if cursor else {})})
        self.assertEqual(r.status_code, 200, r.text)
        return r.json()

    def push(self, *ops):
        r = self.client.post("/sync/ops", headers=self.headers, json={"ops": list(ops)})
        self.assertEqual(r.status_code, 200, r.text)
        return r.json()

    @staticmethod
    def op(kind, note_id="", **args):
        return {"id": str(uuid.uuid4()), "type": kind, "note_id": note_id, "args": args, "at": "2026-12-11T10:00:00Z"}

    def test_sync_collections_and_ops(self):
        a, b = self.add_note(), self.add_note()
        theirs = self.add_note(user="u2")
        self.db.clock += timedelta(minutes=10)
        first = self.pull()
        self.assertEqual(first["collections"], [])
        self.db.clock += timedelta(minutes=10)

        goa, bars, dup = (str(uuid.uuid4()) for _ in range(3))
        # Made offline on the phone, then added to, in one batch.
        batch = [self.op("collection_create", collection_id=goa, name="goa trip", emoji="🌴"),
                 self.op("collection_add", a, collection_id=goa, name="goa trip")]
        done = self.push(*batch)
        self.assertEqual([r["outcome"] for r in done["results"]], ["applied", "applied"])
        self.assertEqual([n["id"] for n in done["notes"]], [a])
        self.assertEqual(done["notes"][0]["note_collections"], [{"collection_id": goa}])
        self.assertEqual([r["outcome"] for r in self.push(*batch)["results"]], ["duplicate", "duplicate"])
        # Only an add, for a collection the server hasn't seen: made by name with the phone's id.
        self.assertEqual(self.push(self.op("collection_add", b, collection_id=bars, name="Beach bars"))["results"][0]["outcome"],
                         "applied")
        self.assertEqual(self.links(b), [bars])
        # The same name under another id: nothing more is made; an add by that name lands in the existing one.
        self.assertEqual(self.push(self.op("collection_create", collection_id=dup, name="Goa trips"))["results"][0]["outcome"],
                         "applied")
        self.push(self.op("collection_add", b, collection_id=dup, name="goa trips"))
        self.assertEqual(self.names(), ["Beach bars", "Goa trip"])
        self.assertEqual(self.links(b), sorted([bars, goa]))

        later = self.pull(first["cursor"])
        self.assertEqual({n["id"] for n in later["notes"]}, {a, b})  # adds touched the saves
        self.assertEqual([(c["name"], c["count"], c["emoji"]) for c in later["collections"]],
                         [("Goa trip", 2, "🌴"), ("Beach bars", 1, None)])

        results = self.push(
            self.op("collection_rename", collection_id=goa, name="Goa 2027"),
            self.op("collection_rename", collection_id=bars, name="goa 2027"),     # clash
            self.op("collection_remove", a, collection_id=goa),
            self.op("collection_delete", collection_id=bars),
            self.op("collection_delete", collection_id=bars),                       # already gone
            self.op("collection_add", a, collection_id=str(uuid.uuid4())),          # unknown id, no name
            self.op("collection_add", a),                                           # nothing to add to
            self.op("collection_create", collection_id="not-an-id", name="X"),
            self.op("collection_create", collection_id=str(uuid.uuid4()), name=" "),
            self.op("collection_add", theirs, collection_id=goa),
            self.op("collection_remove", str(uuid.uuid4()), collection_id=goa),
            self.op("collection_rename", collection_id=str(uuid.uuid4()), name="Y"),
        )["results"]
        self.assertEqual([r["outcome"] for r in results], ["applied", "rejected", "applied", "applied", "gone", "gone",
                                                          "rejected", "rejected", "rejected", "gone", "gone", "gone"])
        self.assertEqual(self.names(), ["Goa 2027"])
        self.assertEqual((self.links(a), self.links(b)), ([], [goa]))
        self.assertEqual(self.client.get("/sync/changes", headers={"Authorization": "Bearer u2"}).json()["collections"], [])
        page = self.pull(limit=1)
        self.assertTrue(page["more"])
        self.assertEqual([c["name"] for c in page["collections"]], ["Goa 2027"])  # on every page
        self.assertEqual([c["name"] for c in self.pull(page["cursor"], limit=1)["collections"]], ["Goa 2027"])

    def test_sync_points_later_ops_at_the_collection_a_create_was_merged_into(self):
        a, b = self.add_note(), self.add_note()
        web = self.client.post("/collections", headers=self.headers, json={"name": "goa trips"}).json()
        phone = str(uuid.uuid4())  # made offline on the phone, which hadn't seen "Goa trips" yet
        response = self.push(
            self.op("collection_create", collection_id=phone, name="Goa trip", emoji="🌴"),
            self.op("collection_add", a, collection_id=phone, name="Goa trip"),
            self.op("collection_rename", collection_id=phone, name="Goa 2027"),
            self.op("collection_add", b, collection_id=phone, name="Goa trip"),
            self.op("collection_remove", b, collection_id=phone),
            self.op("collection_delete", collection_id=phone),
        )
        results = response["results"]
        self.assertEqual([r["outcome"] for r in results], ["applied"] * 5 + ["gone"])
        self.assertEqual([r.get("collection_id") for r in results], [web["id"]] * 5 + [None])
        # The phone deleted its own new collection, not the website's one it was merged into.
        self.assertEqual(results[5]["detail"], sync.MERGED_DELETE)
        self.assertEqual(self.names(), ["Goa 2027"])
        self.assertEqual((self.links(a), self.links(b)), ([web["id"]], []))
        self.assertEqual({n["id"]: n["note_collections"] for n in response["notes"]},
                         {a: [{"collection_id": web["id"]}], b: []})

    def test_a_create_sent_again_still_names_the_servers_collection(self):
        a, c = self.add_note(), self.add_note()
        web = self.client.post("/collections", headers=self.headers, json={"name": "Goa trips"}).json()
        phone = str(uuid.uuid4())
        batch = [self.op("collection_create", collection_id=phone, name="goa trip"),
                 self.op("collection_add", a, collection_id=phone, name="goa trip")]
        first = self.push(*batch)["results"]
        again = self.push(*batch)["results"]  # the first answer was lost
        self.assertEqual([(r["outcome"], r["collection_id"]) for r in first], [("applied", web["id"])] * 2)
        self.assertEqual([(r["outcome"], r["collection_id"]) for r in again], [("duplicate", web["id"])] * 2)
        # The phone has moved its waiting ops to the server's id.
        later = self.push(self.op("collection_add", c, collection_id=web["id"], name="Goa trip"))["results"]
        self.assertEqual((later[0]["outcome"], later[0]["collection_id"]), ("applied", web["id"]))
        self.assertEqual(self.names(), ["Goa trips"])
        # An op still holding the phone's id in a later batch (a phone without this fix) is gone, never misapplied.
        self.assertEqual(self.push(self.op("collection_delete", collection_id=phone))["results"][0]["outcome"], "gone")
        self.assertEqual(self.names(), ["Goa trips"])

    def test_a_phone_id_taken_by_another_user_gets_a_new_id(self):
        a = self.add_note()
        taken = str(uuid.uuid4())
        self.db.table("collections").insert({"id": taken, "user_id": "u2", "name": "Secret"}).execute()
        results = self.push(self.op("collection_create", collection_id=taken, name="Goa"),
                            self.op("collection_add", a, collection_id=taken, name="Goa"),
                            self.op("collection_rename", collection_id=taken, name="Goa 2027"))["results"]
        self.assertEqual([r["outcome"] for r in results], ["applied"] * 3)
        mine = next(c for c in self.db.tables["collections"] if c["user_id"] == "u1")
        self.assertNotEqual(mine["id"], taken)
        self.assertEqual({r["collection_id"] for r in results}, {mine["id"]})
        self.assertEqual((mine["name"], self.links(a)), ("Goa 2027", [mine["id"]]))
        self.assertEqual(next(c for c in self.db.tables["collections"] if c["id"] == taken)["name"], "Secret")

    def test_two_devices_making_the_same_name_meet_in_one_collection(self):
        first, second = str(uuid.uuid4()), str(uuid.uuid4())
        self.push(self.op("collection_create", collection_id=first, name="Goa trip"))
        pasta = self.client.post("/collections", headers=self.headers, json={"name": "Pasta"}).json()
        real, calls = collections.rows, []

        def stale(user_id):  # the other device's request read the list before the first insert
            calls.append(user_id)
            return [] if len(calls) == 1 else real(user_id)

        with patch.object(collections, "rows", stale):
            made = self.client.post("/sync/ops", headers=self.headers, json={"ops": [
                self.op("collection_create", collection_id=second, name="goa trip")]})
        self.assertEqual(made.status_code, 200)  # the unique index is caught: no 503 loop
        self.assertEqual(made.json()["results"][0], {"id": made.json()["results"][0]["id"], "outcome": "applied",
                                                     "collection_id": first})
        calls.clear()
        with patch.object(collections, "rows", stale):
            renamed = self.client.post("/sync/ops", headers=self.headers, json={"ops": [
                self.op("collection_rename", collection_id=pasta["id"], name="Goa trip")]})
        self.assertEqual(renamed.status_code, 200)
        self.assertEqual(renamed.json()["results"][0]["outcome"], "rejected")
        self.assertEqual(self.names(), ["Goa trip", "Pasta"])

    def test_an_op_that_always_fails_is_rejected_instead_of_blocking_the_outbox(self):
        a = self.add_note()
        goa = self.client.post("/collections", headers=self.headers, json={"name": "Goa trip"}).json()
        with patch.object(collections_routes.store, "link", side_effect=RuntimeError("bad row")) as link:
            r = self.client.post("/sync/ops", headers=self.headers, json={"ops": [
                self.op("collection_add", a, collection_id=goa["id"]), self.op("opened", a)]})
        self.assertEqual(r.status_code, 200)
        self.assertEqual([(x["outcome"], x.get("detail")) for x in r.json()["results"]],
                         [("rejected", sync.FAILED_TWICE), ("applied", None)])
        self.assertEqual(link.call_count, 2)  # tried twice while the database answered
        self.assertEqual(r.json()["notes"][0]["note_collections"], [])  # the phone's row is put right
        # The database itself is down: 503, and the phone sends the batch again later.
        with patch.object(collections_routes.store, "link", side_effect=RuntimeError("down")), \
                patch.object(sync, "_database_ok", return_value=False):
            down = self.client.post("/sync/ops", headers=self.headers, json={"ops": [
                self.op("collection_add", a, collection_id=goa["id"])]})
        self.assertEqual(down.status_code, 503)

    def test_offline_ops_against_collections_changed_on_the_website(self):
        a, b = self.add_note(), self.add_note()
        goa = self.client.post("/collections", headers=self.headers, json={"name": "Goa trip"}).json()
        pasta = self.client.post("/collections", headers=self.headers, json={"name": "Pasta"}).json()
        self.client.post(f"/notes/{a}/collections", headers=self.headers, json={"collection_id": goa["id"]})
        # Meanwhile on the website: Goa trip deleted, Pasta renamed, Beach made.
        self.client.delete(f"/collections/{goa['id']}", headers=self.headers)
        self.client.patch(f"/collections/{pasta['id']}", headers=self.headers, json={"name": "Dinners"})
        self.client.post("/collections", headers=self.headers, json={"name": "Beach"})
        response = self.push(
            self.op("collection_remove", a, collection_id=goa["id"]),       # its collection is gone
            self.op("collection_rename", collection_id=goa["id"], name="Goa 2027"),
            self.op("collection_delete", collection_id=goa["id"]),          # already deleted
            self.op("collection_rename", collection_id=pasta["id"], name="beaches"),  # now clashes with Beach
            self.op("collection_add", b, collection_id=goa["id"], name="Goa trip"),   # an add brings it back
        )
        self.assertEqual([r["outcome"] for r in response["results"]], ["gone", "gone", "gone", "rejected", "applied"])
        self.assertEqual(response["results"][4]["collection_id"], goa["id"])
        self.assertEqual(self.names(), ["Beach", "Dinners", "Goa trip"])
        self.assertEqual((self.links(a), self.links(b)), ([], [goa["id"]]))
        self.assertEqual({n["id"]: n["note_collections"] for n in response["notes"]},
                         {a: [], b: [{"collection_id": goa["id"]}]})

    def test_offline_create_past_the_limit_is_undone_on_the_phone(self):
        a = self.add_note()
        for i in range(collections.MAX_COLLECTIONS):
            self.db.table("collections").insert({"user_id": "u1", "name": f"Shelf {i}"}).execute()
        phone = str(uuid.uuid4())
        response = self.push(self.op("collection_create", collection_id=phone, name="Brand new"),
                             self.op("collection_add", a, collection_id=phone, name="Brand new"),
                             self.op("collection_add", a, collection_id=str(uuid.uuid4()), name="shelf 7"))
        self.assertEqual([r["outcome"] for r in response["results"]], ["rejected", "rejected", "applied"])
        shelf = next(c["id"] for c in self.db.tables["collections"] if c["name"] == "Shelf 7")
        self.assertEqual(response["notes"][0]["note_collections"], [{"collection_id": shelf}])  # no phantom link
        self.assertEqual(response["results"][2]["collection_id"], shelf)

    def test_names_lose_control_characters(self):
        phone = str(uuid.uuid4())
        ops = [self.op("collection_create", collection_id=phone, name="goa\x00 trip\ud800", emoji="\U0001F334\x00"),
               self.op("collection_create", collection_id=str(uuid.uuid4()), name="\x00\x07")]
        r = self.client.post("/sync/ops", headers={**self.headers, "Content-Type": "application/json"},
                             content=json.dumps({"ops": ops}))  # escaped: a lone surrogate is valid JSON
        self.assertEqual(r.status_code, 200, r.text)
        results = r.json()["results"]
        self.assertEqual([r["outcome"] for r in results], ["applied", "rejected"])
        made = next(c for c in self.db.tables["collections"] if c["id"] == phone)
        self.assertEqual((made["name"], made["emoji"]), ("Goa trip", "\U0001F334"))

    def test_filing_skips_a_collection_deleted_meanwhile(self):
        nid = self.add_note()
        goa, _ = collections.find_or_create("u1", "Goa trip")
        known = collections.rows("u1")  # a backfill read the list...
        self.db.table("collections").delete().eq("id", goa["id"]).execute()  # ...then the phone deleted it
        self.assertEqual(collections.assign("u1", nid, ["Goa trip"], existing=known), [])
        self.assertEqual(collections.assign("u1", nid, ["goa trips"], existing=known), [])  # not made again
        pasta = collections.assign("u1", nid, ["Goa trip", "Pasta"], existing=known)
        self.assertEqual((self.names(), self.links(nid)), (["Pasta"], pasta))

if __name__ == "__main__":
    from socket import socket
    # Run only local ASGI, real ffmpeg/OpenCV, and fixtures; block Python network calls.
    def deny(*args, **kwargs):
        raise AssertionError("Unexpected external connection")

    with patch.object(socket, "connect", deny), patch.object(socket, "connect_ex", deny):
        setup_fixture()
        from fastapi.testclient import TestClient
        from main import app
        from routes import memory, notes, process, sync
        from routes import collections as collections_routes
        from services import ai_keys, collections, cover_backfill, facts, processor
        from services.content_details import DETAILS_KEY

        unittest.main(verbosity=2)
