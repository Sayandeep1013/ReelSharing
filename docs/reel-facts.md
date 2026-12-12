# Facts, topics and search per save

Step 1 of the memory layer and AI chat. Each save gets the names, themes and techniques it
holds, so a later question can be answered from one reel ("who were the players?") or from
every reel on a topic ("list all the themes in my web design saves").

## What is stored

| Table | Holds |
|---|---|
| `note_facts` | `kind` (person, theme, technique, tool, product, place, work, claim), `name`, `detail`, where it came from (`speech`, `screen`, `caption`, `frame`) and the second it appears |
| `topics`, `note_topics` | What saves are about ("Web design", "Chess"), one set per user, 1-3 per save |
| `note_search` | Word search over the title, tags, topics, summary, facts, on-screen text, transcript and caption |
| `notes.facts_version`, `facts_at`, `facts_attempts` | Whether the save has been read for facts, when, and how often that failed |

All are closed to clients: only the backend reads and writes them.

## How a save gets its facts

1. Each frame is read in two parts: the exact text on screen (`note_frames.ocr_text`) and a
   description. Before this, `ocr_text` was always empty and names on an overlay could be lost.
2. After the save is done, `services/facts.py` asks `openai/gpt-oss-20b` for facts and topics.
   That model has its own Groq limit, so it doesn't compete with summaries. If it fails, the
   save stays done and is picked up by the daily pass.
3. `clean_facts` checks the reply. A person, tool, product, place or work whose name the save
   never mentions is dropped. People are never named from how they look.
4. Topics reuse the user's existing ones, with the name matching collections use.
5. `replace_note_facts` stores everything in one transaction.

**Older saves** are read the same way from what's already stored, with no new download: up to
25 a day per user, newest first, on the user's own keys, started when the app opens. A rate
limit pauses the pass. A save that fails 3 times is left alone.

## Finding saves (SQL, service role only)

- `search_saves(user, query, limit)`: any word may match, and better matches rank higher, so a
  whole question can be passed in. English words also match by stem ("flaws" finds "flaw").
  Hindi and Hinglish match as written.
- `collect_facts(user, topic_ids, kinds, query)`: **every** save on those topics, not the best
  few. Saves without a matching fact still come back, so an answer can say "from 14 of 14".
  Saves not read yet that match `query` come back with `upgraded = false`.

Search by meaning belongs to [the chat](ai-chat.md), which runs on Supabase.

## Tests

- `backend/tests/test_facts.py`: what's kept and dropped, prompt size, the two-part frame reply.
- `ReelFacts` in `backend/tests/fixtures/processing_flow_smoke.py`: the pipeline and the daily pass.
- `supabase/tests/reel_facts.sql`: the SQL on a real Postgres, built from `schema.sql` in CI
  (`.github/workflows/database.yml`), including that one user never reaches another's saves.
