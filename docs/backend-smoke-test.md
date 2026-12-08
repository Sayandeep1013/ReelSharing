# Backend smoke test (offline fixtures)

Use Python 3.10+ and install the backend requirements in a virtual environment.
From the repository root:

```sh
python -m venv .venv
. .venv/bin/activate
python -m pip install -r backend/requirements.txt
cd backend
PYTHONPATH=. python tests/fixtures/processing_flow_smoke.py
```

The harness sets placeholder configuration, blocks Python outbound socket
connections before importing the app, and makes in-process requests to the real
FastAPI app. FFmpeg creates synthetic six-second test media; the production
extractor processes its audio and frames. Temp files are scoped to the test.

The suite covers auth and input rejection before the queue, URL and upload
acknowledgment and background processing, note persistence, recipe extraction
and timestamp validation, owner-scoped reads, the stored cover fallback after a
failed frame upload, provider-blocked failure without retries, the caption-and-cover
fallback for blocked reels, the YouTube captions-only processing path without a video
download, retrying a failed note, the memory endpoints (visit recap, to-do ticks and
edits, the compact list and the POST alias Android uses), and deleting a note: another
user gets 404, and the owner's delete removes the stored frame images and the note's
entry in the recap.

`backend/tests/test_downloader.py` covers how download failures are classified (platform
block, too long, or no file returned).

Supabase Auth/database/storage, media providers, transcripts, AI, embeddings,
and research requests are mocked at the integration boundary. The tests do not
show whether live OAuth, provider access, real Supabase policies, deployed
dependencies, or actual model outputs work. No external account or real video
is needed. Run real-device and deployed-service smoke tests separately.
