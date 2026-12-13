-- ============================================================
-- ReelSharing - Supabase Schema
-- Run this in Supabase SQL Editor (Project > SQL Editor) to set up a NEW database.
-- It is the original schema followed by every file in supabase/migrations, in order,
-- so it matches production. A database that already exists only needs the new
-- migration files. backend/tests/test_schema.py fails if a migration is missing here.
-- ============================================================

-- Enable pgvector extension
CREATE EXTENSION IF NOT EXISTS vector;

-- ============================================================
-- NOTES TABLE
-- Each processed video becomes one note
-- ============================================================
CREATE TABLE IF NOT EXISTS notes (
  id UUID DEFAULT gen_random_uuid() PRIMARY KEY,
  user_id UUID REFERENCES auth.users(id) ON DELETE CASCADE NOT NULL,

  -- Source info
  title TEXT NOT NULL DEFAULT '',
  platform TEXT NOT NULL DEFAULT 'unknown', -- youtube, instagram, tiktok, upload, other
  original_url TEXT,
  thumbnail_url TEXT,
  duration_seconds INTEGER,

  -- Processing state
  status TEXT NOT NULL DEFAULT 'pending',
  -- pending | downloading | extracting | transcribing | analyzing | summarizing | done | failed
  status_message TEXT DEFAULT 'Queued for processing...',
  error_message TEXT,

  -- AI-generated content
  category TEXT,
  summary TEXT,
  key_points JSONB DEFAULT '[]'::jsonb,
  important_moments JSONB DEFAULT '[]'::jsonb,
  visible_text JSONB DEFAULT '[]'::jsonb,
  transcript JSONB DEFAULT '[]'::jsonb,
  resources JSONB DEFAULT '[]'::jsonb,
  review_questions JSONB DEFAULT '[]'::jsonb,

  -- Raw metadata from yt-dlp or file upload
  metadata JSONB DEFAULT '{}'::jsonb,

  created_at TIMESTAMPTZ DEFAULT now(),
  updated_at TIMESTAMPTZ DEFAULT now()
);

-- ============================================================
-- NOTE TAGS TABLE
-- AI-generated and user-added tags, both searchable
-- ============================================================
CREATE TABLE IF NOT EXISTS note_tags (
  id UUID DEFAULT gen_random_uuid() PRIMARY KEY,
  note_id UUID REFERENCES notes(id) ON DELETE CASCADE NOT NULL,
  tag TEXT NOT NULL,
  source TEXT NOT NULL DEFAULT 'ai', -- 'ai' or 'user'
  created_at TIMESTAMPTZ DEFAULT now(),
  UNIQUE(note_id, tag)
);

-- ============================================================
-- NOTE FRAMES TABLE
-- Key frames extracted from video, stored in Supabase Storage
-- ============================================================
CREATE TABLE IF NOT EXISTS note_frames (
  id UUID DEFAULT gen_random_uuid() PRIMARY KEY,
  note_id UUID REFERENCES notes(id) ON DELETE CASCADE NOT NULL,
  frame_index INTEGER NOT NULL,
  timestamp_seconds FLOAT NOT NULL,
  storage_path TEXT,
  public_url TEXT,
  description TEXT,     -- from Groq Vision
  ocr_text TEXT,        -- visible text in frame
  created_at TIMESTAMPTZ DEFAULT now()
);

-- ============================================================
-- NOTE EMBEDDINGS TABLE
-- Text + visual embeddings for semantic search via pgvector
-- ============================================================
CREATE TABLE IF NOT EXISTS note_embeddings (
  id UUID DEFAULT gen_random_uuid() PRIMARY KEY,
  note_id UUID REFERENCES notes(id) ON DELETE CASCADE NOT NULL,
  chunk_type TEXT NOT NULL,  -- 'transcript' | 'frame_description' | 'summary'
  chunk_text TEXT NOT NULL,
  timestamp_start FLOAT,
  timestamp_end FLOAT,
  embedding vector(1024),    -- Jina embeddings-v3 default dimension
  created_at TIMESTAMPTZ DEFAULT now()
);

-- ============================================================
-- INDEXES
-- ============================================================
CREATE INDEX IF NOT EXISTS idx_notes_user_id ON notes(user_id);
CREATE INDEX IF NOT EXISTS idx_notes_status ON notes(status);
CREATE INDEX IF NOT EXISTS idx_notes_created_at ON notes(created_at DESC);
CREATE INDEX IF NOT EXISTS idx_note_tags_note_id ON note_tags(note_id);
CREATE INDEX IF NOT EXISTS idx_note_tags_tag ON note_tags(tag);
CREATE INDEX IF NOT EXISTS idx_note_frames_note_id ON note_frames(note_id);
CREATE INDEX IF NOT EXISTS idx_note_embeddings_note_id ON note_embeddings(note_id);

-- Vector similarity search index (HNSW for fast ANN search)
CREATE INDEX IF NOT EXISTS idx_note_embeddings_vector
  ON note_embeddings USING hnsw (embedding vector_cosine_ops);

-- Full text search index on notes
CREATE INDEX IF NOT EXISTS idx_notes_fts ON notes
  USING gin(to_tsvector('english', coalesce(title, '') || ' ' || coalesce(summary, '') || ' ' || coalesce(category, '')));

-- ============================================================
-- UPDATED_AT TRIGGER
-- ============================================================
CREATE OR REPLACE FUNCTION update_updated_at()
RETURNS TRIGGER AS $$
BEGIN
  NEW.updated_at = now();
  RETURN NEW;
END;
$$ LANGUAGE plpgsql;

DROP TRIGGER IF EXISTS notes_updated_at ON notes;
CREATE TRIGGER notes_updated_at
  BEFORE UPDATE ON notes
  FOR EACH ROW EXECUTE FUNCTION update_updated_at();

-- ============================================================
-- ROW LEVEL SECURITY
-- ============================================================
ALTER TABLE notes ENABLE ROW LEVEL SECURITY;
ALTER TABLE note_tags ENABLE ROW LEVEL SECURITY;
ALTER TABLE note_frames ENABLE ROW LEVEL SECURITY;
ALTER TABLE note_embeddings ENABLE ROW LEVEL SECURITY;

-- Notes: users see only their own
CREATE POLICY "notes_select_own" ON notes FOR SELECT USING (auth.uid() = user_id);
CREATE POLICY "notes_insert_own" ON notes FOR INSERT WITH CHECK (auth.uid() = user_id);
CREATE POLICY "notes_update_own" ON notes FOR UPDATE USING (auth.uid() = user_id);
CREATE POLICY "notes_delete_own" ON notes FOR DELETE USING (auth.uid() = user_id);

-- Tags: scoped to note ownership
CREATE POLICY "tags_select_own" ON note_tags FOR SELECT
  USING (EXISTS (SELECT 1 FROM notes WHERE notes.id = note_tags.note_id AND notes.user_id = auth.uid()));
CREATE POLICY "tags_insert_own" ON note_tags FOR INSERT
  WITH CHECK (EXISTS (SELECT 1 FROM notes WHERE notes.id = note_tags.note_id AND notes.user_id = auth.uid()));
CREATE POLICY "tags_update_own" ON note_tags FOR UPDATE
  USING (EXISTS (SELECT 1 FROM notes WHERE notes.id = note_tags.note_id AND notes.user_id = auth.uid()));
CREATE POLICY "tags_delete_own" ON note_tags FOR DELETE
  USING (EXISTS (SELECT 1 FROM notes WHERE notes.id = note_tags.note_id AND notes.user_id = auth.uid()));

-- Frames: scoped to note ownership
CREATE POLICY "frames_select_own" ON note_frames FOR SELECT
  USING (EXISTS (SELECT 1 FROM notes WHERE notes.id = note_frames.note_id AND notes.user_id = auth.uid()));

-- Embeddings: scoped to note ownership
CREATE POLICY "embeddings_select_own" ON note_embeddings FOR SELECT
  USING (EXISTS (SELECT 1 FROM notes WHERE notes.id = note_embeddings.note_id AND notes.user_id = auth.uid()));

-- ============================================================
-- SEMANTIC SEARCH FUNCTION
-- Called from backend with a query embedding to find similar notes
-- ============================================================
CREATE OR REPLACE FUNCTION search_notes_semantic(
  query_embedding vector(1024),
  p_user_id UUID,
  match_count INT DEFAULT 10,
  similarity_threshold FLOAT DEFAULT 0.3
)
RETURNS TABLE(
  note_id UUID,
  chunk_text TEXT,
  chunk_type TEXT,
  similarity FLOAT
)
LANGUAGE plpgsql
SECURITY DEFINER
AS $$
BEGIN
  RETURN QUERY
  SELECT
    ne.note_id,
    ne.chunk_text,
    ne.chunk_type,
    1 - (ne.embedding <=> query_embedding) AS similarity
  FROM note_embeddings ne
  JOIN notes n ON n.id = ne.note_id
  WHERE
    n.user_id = p_user_id
    AND 1 - (ne.embedding <=> query_embedding) > similarity_threshold
  ORDER BY ne.embedding <=> query_embedding
  LIMIT match_count;
END;
$$;

-- ============================================================
-- STORAGE BUCKETS
-- Run these separately or via Supabase dashboard
-- ============================================================
-- INSERT INTO storage.buckets (id, name, public) VALUES ('frames', 'frames', true);
-- INSERT INTO storage.buckets (id, name, public) VALUES ('uploads', 'uploads', false);

-- Storage RLS for frames bucket (public read)
-- CREATE POLICY "frames_public_read" ON storage.objects FOR SELECT USING (bucket_id = 'frames');
-- CREATE POLICY "frames_service_write" ON storage.objects FOR INSERT WITH CHECK (bucket_id = 'frames');

-- ============================================================
-- ENABLE REALTIME on notes table (for live status updates)
-- Run in Supabase dashboard: Database > Replication > Tables
-- Or via SQL:
-- ============================================================
-- ALTER PUBLICATION supabase_realtime ADD TABLE notes;

-- ============================================================
-- MIGRATION 20261208_security_and_memory_layer.sql (copied verbatim)
-- ============================================================
-- ============================================================
-- 2026-12-08 · Security fix + memory layer
-- Additive and idempotent: safe to run more than once, drops no data.
-- Run after supabase/schema.sql.
-- ============================================================

-- ------------------------------------------------------------
-- 1. SECURITY: semantic search was callable by anyone holding the
--    public anon key, with ANY p_user_id (SECURITY DEFINER bypasses
--    RLS), which leaked other users' transcript chunks.
--    Only the backend (service_role) may call it now.
-- ------------------------------------------------------------
ALTER FUNCTION public.search_notes_semantic(vector, uuid, integer, double precision)
  SET search_path = public;
REVOKE EXECUTE ON FUNCTION public.search_notes_semantic(vector, uuid, integer, double precision)
  FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.search_notes_semantic(vector, uuid, integer, double precision)
  TO service_role;

ALTER FUNCTION public.update_updated_at() SET search_path = public;

-- ------------------------------------------------------------
-- 2. MEMORY LAYER · per-note intent, next actions and user state
-- ------------------------------------------------------------
ALTER TABLE public.notes
  ADD COLUMN IF NOT EXISTS intent TEXT,                                  -- try | learn | buy | watch | visit | inspiration | reference | fun
  ADD COLUMN IF NOT EXISTS next_actions JSONB NOT NULL DEFAULT '[]'::jsonb, -- [{id, text, done, source}]
  ADD COLUMN IF NOT EXISTS user_state TEXT NOT NULL DEFAULT 'new',       -- new | opened | done | archived
  ADD COLUMN IF NOT EXISTS last_opened_at TIMESTAMPTZ,
  ADD COLUMN IF NOT EXISTS open_count INTEGER NOT NULL DEFAULT 0,
  ADD COLUMN IF NOT EXISTS remind_at TIMESTAMPTZ,
  ADD COLUMN IF NOT EXISTS evidence TEXT NOT NULL DEFAULT 'video';       -- video | captions | page

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'notes_user_state_check') THEN
    ALTER TABLE public.notes ADD CONSTRAINT notes_user_state_check
      CHECK (user_state IN ('new', 'opened', 'done', 'archived'));
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'notes_intent_check') THEN
    ALTER TABLE public.notes ADD CONSTRAINT notes_intent_check
      CHECK (intent IS NULL OR intent IN ('try', 'learn', 'buy', 'watch', 'visit', 'inspiration', 'reference', 'fun'));
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'notes_evidence_check') THEN
    ALTER TABLE public.notes ADD CONSTRAINT notes_evidence_check
      CHECK (evidence IN ('video', 'captions', 'page'));
  END IF;
END $$;

-- YouTube notes were built from captions only.
UPDATE public.notes SET evidence = 'captions'
  WHERE platform = 'youtube' AND evidence = 'video' AND status = 'done'
    AND NOT EXISTS (SELECT 1 FROM public.note_frames f WHERE f.note_id = notes.id);

CREATE INDEX IF NOT EXISTS idx_notes_user_state ON public.notes(user_id, user_state);
CREATE INDEX IF NOT EXISTS idx_notes_remind_at ON public.notes(user_id, remind_at) WHERE remind_at IS NOT NULL;
CREATE INDEX IF NOT EXISTS idx_note_embeddings_chunk ON public.note_embeddings(note_id, chunk_type);

-- ------------------------------------------------------------
-- 3. MEMORY LAYER · per-user visit memory ("since your last visit")
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.user_memory (
  user_id UUID PRIMARY KEY REFERENCES auth.users(id) ON DELETE CASCADE,
  last_seen_at TIMESTAMPTZ,      -- most recent activity
  previous_visit_at TIMESTAMPTZ, -- end of the visit before the current one
  created_at TIMESTAMPTZ DEFAULT now(),
  updated_at TIMESTAMPTZ DEFAULT now()
);
ALTER TABLE public.user_memory ENABLE ROW LEVEL SECURITY;
DROP POLICY IF EXISTS "user_memory_select_own" ON public.user_memory;
CREATE POLICY "user_memory_select_own" ON public.user_memory FOR SELECT USING (auth.uid() = user_id);

DROP TRIGGER IF EXISTS user_memory_updated_at ON public.user_memory;
CREATE TRIGGER user_memory_updated_at
  BEFORE UPDATE ON public.user_memory
  FOR EACH ROW EXECUTE FUNCTION public.update_updated_at();

-- ------------------------------------------------------------
-- 4. MEMORY LAYER · related saves (note-level 'summary' embeddings)
-- ------------------------------------------------------------
CREATE OR REPLACE FUNCTION public.related_notes(
  p_note_id UUID,
  p_user_id UUID,
  match_count INT DEFAULT 4,
  similarity_threshold FLOAT DEFAULT 0.45
)
RETURNS TABLE(note_id UUID, similarity FLOAT)
LANGUAGE sql
STABLE
SET search_path = public
AS $$
  WITH src AS (
    SELECT ne.embedding
    FROM note_embeddings ne
    JOIN notes n ON n.id = ne.note_id
    WHERE ne.note_id = p_note_id AND n.user_id = p_user_id AND ne.chunk_type = 'summary'
    LIMIT 1
  )
  SELECT ne.note_id, max(1 - (ne.embedding <=> src.embedding)) AS similarity
  FROM note_embeddings ne
  JOIN notes n ON n.id = ne.note_id
  CROSS JOIN src
  WHERE ne.chunk_type = 'summary'
    AND n.user_id = p_user_id
    AND ne.note_id <> p_note_id
    AND n.status = 'done'
  GROUP BY ne.note_id
  HAVING max(1 - (ne.embedding <=> src.embedding)) > similarity_threshold
  ORDER BY similarity DESC
  LIMIT match_count;
$$;
REVOKE EXECUTE ON FUNCTION public.related_notes(uuid, uuid, integer, double precision)
  FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.related_notes(uuid, uuid, integer, double precision)
  TO service_role;
-- END MIGRATION 20261208_security_and_memory_layer.sql

-- ============================================================
-- MIGRATION 20261211_byok.sql (copied verbatim)
-- ============================================================
-- ============================================================
-- 2026-12-11 · Bring your own AI key (docs/byok.md)
-- Additive and idempotent: safe to run more than once, drops no data.
-- Needs the supabase_vault extension (installed on every Supabase project).
-- ============================================================

-- ------------------------------------------------------------
-- 1. Per-user keys. The secret itself lives in vault.secrets;
--    this table only holds what a client may see.
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.user_ai_keys (
  user_id UUID NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  provider TEXT NOT NULL,
  secret_id UUID NOT NULL,
  last4 TEXT NOT NULL DEFAULT '',
  status TEXT NOT NULL DEFAULT 'ok',
  last_error TEXT,
  verified_at TIMESTAMPTZ,
  created_at TIMESTAMPTZ DEFAULT now(),
  updated_at TIMESTAMPTZ DEFAULT now(),
  PRIMARY KEY (user_id, provider)
);

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'user_ai_keys_provider_check') THEN
    ALTER TABLE public.user_ai_keys ADD CONSTRAINT user_ai_keys_provider_check
      CHECK (provider IN ('groq', 'groq_vision', 'jina', 'tavily'));
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'user_ai_keys_status_check') THEN
    ALTER TABLE public.user_ai_keys ADD CONSTRAINT user_ai_keys_status_check
      CHECK (status IN ('ok', 'invalid', 'limited'));
  END IF;
END $$;

-- RLS on, no policies: only the backend (service_role) reads or writes.
ALTER TABLE public.user_ai_keys ENABLE ROW LEVEL SECURITY;

DROP TRIGGER IF EXISTS user_ai_keys_updated_at ON public.user_ai_keys;
CREATE TRIGGER user_ai_keys_updated_at
  BEFORE UPDATE ON public.user_ai_keys
  FOR EACH ROW EXECUTE FUNCTION public.update_updated_at();

-- ------------------------------------------------------------
-- 2. Free allowance on the app's keys
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.user_ai_usage (
  user_id UUID PRIMARY KEY REFERENCES auth.users(id) ON DELETE CASCADE,
  free_reels_used INTEGER NOT NULL DEFAULT 0,
  updated_at TIMESTAMPTZ DEFAULT now()
);
ALTER TABLE public.user_ai_usage ENABLE ROW LEVEL SECURITY;

ALTER TABLE public.notes
  ADD COLUMN IF NOT EXISTS ai_keys TEXT,      -- own | free: whose keys processed this note
  ADD COLUMN IF NOT EXISTS error_code TEXT;   -- needs_ai_key | ai_key_rejected | ai_key_limited

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'notes_ai_keys_check') THEN
    ALTER TABLE public.notes ADD CONSTRAINT notes_ai_keys_check
      CHECK (ai_keys IS NULL OR ai_keys IN ('own', 'free'));
  END IF;
END $$;

-- ------------------------------------------------------------
-- 3. Vault access, backend only
-- ------------------------------------------------------------
CREATE OR REPLACE FUNCTION public.set_user_ai_key(p_user_id UUID, p_provider TEXT, p_secret TEXT, p_last4 TEXT)
RETURNS VOID
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_secret_id UUID;
BEGIN
  SELECT k.secret_id INTO v_secret_id
  FROM public.user_ai_keys k WHERE k.user_id = p_user_id AND k.provider = p_provider;

  IF v_secret_id IS NOT NULL AND EXISTS (SELECT 1 FROM vault.secrets s WHERE s.id = v_secret_id) THEN
    PERFORM vault.update_secret(v_secret_id, p_secret);
  ELSE
    v_secret_id := vault.create_secret(
      p_secret,
      'reelsharing_ai_key:' || p_user_id || ':' || p_provider || ':' || gen_random_uuid(),
      'ReelSharing user AI key');
  END IF;

  INSERT INTO public.user_ai_keys (user_id, provider, secret_id, last4, status, last_error, verified_at)
  VALUES (p_user_id, p_provider, v_secret_id, p_last4, 'ok', NULL, now())
  ON CONFLICT (user_id, provider) DO UPDATE
    SET secret_id = EXCLUDED.secret_id, last4 = EXCLUDED.last4,
        status = 'ok', last_error = NULL, verified_at = now();
END;
$$;

CREATE OR REPLACE FUNCTION public.get_user_ai_keys(p_user_id UUID)
RETURNS TABLE(provider TEXT, secret TEXT, status TEXT)
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = public
AS $$
  SELECT k.provider, d.decrypted_secret, k.status
  FROM public.user_ai_keys k
  JOIN vault.decrypted_secrets d ON d.id = k.secret_id
  WHERE k.user_id = p_user_id;
$$;

CREATE OR REPLACE FUNCTION public.delete_user_ai_key(p_user_id UUID, p_provider TEXT)
RETURNS VOID
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_secret_id UUID;
BEGIN
  DELETE FROM public.user_ai_keys k
  WHERE k.user_id = p_user_id AND k.provider = p_provider
  RETURNING k.secret_id INTO v_secret_id;
  IF v_secret_id IS NOT NULL THEN
    DELETE FROM vault.secrets s WHERE s.id = v_secret_id;
  END IF;
END;
$$;

-- A user deleting their account must not leave secrets behind in the vault.
CREATE OR REPLACE FUNCTION public.forget_user_ai_key_secret()
RETURNS TRIGGER
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
BEGIN
  DELETE FROM vault.secrets s WHERE s.id = OLD.secret_id;
  RETURN OLD;
END;
$$;
DROP TRIGGER IF EXISTS user_ai_keys_forget_secret ON public.user_ai_keys;
CREATE TRIGGER user_ai_keys_forget_secret
  AFTER DELETE ON public.user_ai_keys
  FOR EACH ROW EXECUTE FUNCTION public.forget_user_ai_key_secret();

-- ------------------------------------------------------------
-- 4. Claim one free reel for a note, atomically. A note that was already
--    free stays free (retries never use a second reel).
-- ------------------------------------------------------------
CREATE OR REPLACE FUNCTION public.claim_free_reel(p_user_id UUID, p_note_id UUID, p_limit INTEGER)
RETURNS BOOLEAN
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_marked TEXT;
  v_used INTEGER;
BEGIN
  SELECT n.ai_keys INTO v_marked FROM public.notes n
  WHERE n.id = p_note_id AND n.user_id = p_user_id FOR UPDATE;
  IF NOT FOUND THEN
    RETURN FALSE;
  END IF;
  IF v_marked = 'free' THEN
    RETURN TRUE;
  END IF;

  INSERT INTO public.user_ai_usage (user_id) VALUES (p_user_id) ON CONFLICT (user_id) DO NOTHING;
  UPDATE public.user_ai_usage u
    SET free_reels_used = u.free_reels_used + 1, updated_at = now()
  WHERE u.user_id = p_user_id AND u.free_reels_used < p_limit
  RETURNING u.free_reels_used INTO v_used;
  IF v_used IS NULL THEN
    RETURN FALSE;
  END IF;

  UPDATE public.notes SET ai_keys = 'free' WHERE id = p_note_id;
  RETURN TRUE;
END;
$$;

REVOKE EXECUTE ON FUNCTION public.set_user_ai_key(uuid, text, text, text) FROM PUBLIC, anon, authenticated;
REVOKE EXECUTE ON FUNCTION public.get_user_ai_keys(uuid) FROM PUBLIC, anon, authenticated;
REVOKE EXECUTE ON FUNCTION public.delete_user_ai_key(uuid, text) FROM PUBLIC, anon, authenticated;
REVOKE EXECUTE ON FUNCTION public.claim_free_reel(uuid, uuid, integer) FROM PUBLIC, anon, authenticated;
REVOKE EXECUTE ON FUNCTION public.forget_user_ai_key_secret() FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.set_user_ai_key(uuid, text, text, text) TO service_role;
GRANT EXECUTE ON FUNCTION public.get_user_ai_keys(uuid) TO service_role;
GRANT EXECUTE ON FUNCTION public.delete_user_ai_key(uuid, text) TO service_role;
GRANT EXECUTE ON FUNCTION public.claim_free_reel(uuid, uuid, integer) TO service_role;
-- END MIGRATION 20261211_byok.sql

-- ============================================================
-- MIGRATION 20261212_sync.sql (copied verbatim)
-- ============================================================
-- ============================================================
-- 2026-12-12 · Local-first sync (docs/local-first-sync.md)
-- Additive and idempotent: safe to run more than once, drops no data.
-- ============================================================

-- ------------------------------------------------------------
-- 1. Tombstones: GET /sync/changes tells phones which saves were
--    deleted since their last pull.
--    No foreign key to auth.users: deleting an account cascades to
--    its notes, and the trigger below would then insert rows for a
--    user that is being deleted.
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.deleted_notes (
  user_id UUID NOT NULL,
  note_id UUID NOT NULL,
  deleted_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  PRIMARY KEY (user_id, note_id)
);
-- RLS on, no policies: only the backend (service_role) reads or writes.
ALTER TABLE public.deleted_notes ENABLE ROW LEVEL SECURITY;
CREATE INDEX IF NOT EXISTS idx_deleted_notes_user_deleted ON public.deleted_notes(user_id, deleted_at);

CREATE OR REPLACE FUNCTION public.record_deleted_note()
RETURNS TRIGGER
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
BEGIN
  INSERT INTO public.deleted_notes (user_id, note_id, deleted_at)
  VALUES (OLD.user_id, OLD.id, now())
  ON CONFLICT (user_id, note_id) DO UPDATE SET deleted_at = EXCLUDED.deleted_at;
  RETURN OLD;
END;
$$;
DROP TRIGGER IF EXISTS notes_record_deleted ON public.notes;
CREATE TRIGGER notes_record_deleted
  AFTER DELETE ON public.notes
  FOR EACH ROW EXECUTE FUNCTION public.record_deleted_note();

-- ------------------------------------------------------------
-- 2. A change to a note's tags or frames moves the note's updated_at,
--    so the next pull sends the note again. When the note itself is
--    being deleted (cascade), the UPDATE finds no row and does nothing.
-- ------------------------------------------------------------
CREATE OR REPLACE FUNCTION public.touch_parent_note()
RETURNS TRIGGER
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    UPDATE public.notes SET updated_at = now() WHERE id = OLD.note_id;
  ELSE
    UPDATE public.notes SET updated_at = now() WHERE id = NEW.note_id;
    IF TG_OP = 'UPDATE' THEN
      IF OLD.note_id IS DISTINCT FROM NEW.note_id THEN
        UPDATE public.notes SET updated_at = now() WHERE id = OLD.note_id;
      END IF;
    END IF;
  END IF;
  RETURN NULL;
END;
$$;

DROP TRIGGER IF EXISTS note_tags_touch_note ON public.note_tags;
CREATE TRIGGER note_tags_touch_note
  AFTER INSERT OR UPDATE OR DELETE ON public.note_tags
  FOR EACH ROW EXECUTE FUNCTION public.touch_parent_note();

DROP TRIGGER IF EXISTS note_frames_touch_note ON public.note_frames;
CREATE TRIGGER note_frames_touch_note
  AFTER INSERT OR DELETE ON public.note_frames
  FOR EACH ROW EXECUTE FUNCTION public.touch_parent_note();

-- ------------------------------------------------------------
-- 3. Operation IDs already applied by POST /sync/ops, so a batch the
--    phone sends again after a timeout is never applied twice.
--    The backend prunes rows older than 30 days.
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.applied_ops (
  user_id UUID NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  op_id TEXT NOT NULL,
  applied_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  PRIMARY KEY (user_id, op_id)
);
ALTER TABLE public.applied_ops ENABLE ROW LEVEL SECURITY;

-- ------------------------------------------------------------
-- 4. Keyset pagination for GET /sync/changes: (updated_at, id) per user.
-- ------------------------------------------------------------
CREATE INDEX IF NOT EXISTS idx_notes_user_updated ON public.notes(user_id, updated_at, id);

REVOKE EXECUTE ON FUNCTION public.record_deleted_note() FROM PUBLIC, anon, authenticated;
REVOKE EXECUTE ON FUNCTION public.touch_parent_note() FROM PUBLIC, anon, authenticated;
-- END MIGRATION 20261212_sync.sql

-- ============================================================
-- MIGRATION 20261213_collections.sql (copied verbatim)
-- ============================================================
-- ============================================================
-- 2026-12-13 · Living collections (docs/collections.md)
-- Additive and idempotent: safe to run more than once, drops no data.
-- Run after 20261212_sync.sql (reuses public.touch_parent_note()).
-- ============================================================

-- ------------------------------------------------------------
-- 1. Collections, named by the AI or the user. "Recipe" and
--    "recipe " are one collection: the backend matches names
--    (services/collections.same_name) and this index is the backstop.
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.collections (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id UUID NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  name TEXT NOT NULL,
  emoji TEXT,
  description TEXT,
  source TEXT NOT NULL DEFAULT 'ai',
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'collections_name_check') THEN
    ALTER TABLE public.collections ADD CONSTRAINT collections_name_check
      CHECK (char_length(btrim(name)) BETWEEN 1 AND 40);
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'collections_emoji_check') THEN
    ALTER TABLE public.collections ADD CONSTRAINT collections_emoji_check
      CHECK (emoji IS NULL OR char_length(emoji) <= 8);
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'collections_description_check') THEN
    ALTER TABLE public.collections ADD CONSTRAINT collections_description_check
      CHECK (description IS NULL OR char_length(description) <= 200);
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'collections_source_check') THEN
    ALTER TABLE public.collections ADD CONSTRAINT collections_source_check
      CHECK (source IN ('ai', 'user'));
  END IF;
END $$;

-- RLS on, no policies: only the backend (service_role) reads or writes.
ALTER TABLE public.collections ENABLE ROW LEVEL SECURITY;
-- Also serves "a user's collections" (leading user_id).
CREATE UNIQUE INDEX IF NOT EXISTS uq_collections_user_name ON public.collections(user_id, lower(btrim(name)));

DROP TRIGGER IF EXISTS collections_updated_at ON public.collections;
CREATE TRIGGER collections_updated_at
  BEFORE UPDATE ON public.collections
  FOR EACH ROW EXECUTE FUNCTION public.update_updated_at();

-- ------------------------------------------------------------
-- 2. Which saves are in which collection.
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.note_collections (
  note_id UUID NOT NULL REFERENCES public.notes(id) ON DELETE CASCADE,
  collection_id UUID NOT NULL REFERENCES public.collections(id) ON DELETE CASCADE,
  added_by TEXT NOT NULL DEFAULT 'ai',
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  PRIMARY KEY (note_id, collection_id)
);

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'note_collections_added_by_check') THEN
    ALTER TABLE public.note_collections ADD CONSTRAINT note_collections_added_by_check
      CHECK (added_by IN ('ai', 'user'));
  END IF;
END $$;

ALTER TABLE public.note_collections ENABLE ROW LEVEL SECURITY;
-- Counts per collection, and the cascade when a collection is deleted.
CREATE INDEX IF NOT EXISTS idx_note_collections_collection ON public.note_collections(collection_id);

-- ------------------------------------------------------------
-- 3. Adding a save to a collection, or taking it out, moves the
--    save's updated_at so delta sync sends it again. Deleting a
--    collection cascades here and so touches every save it held.
--    A rename touches nothing: clients read names from the list.
-- ------------------------------------------------------------
DROP TRIGGER IF EXISTS note_collections_touch_note ON public.note_collections;
CREATE TRIGGER note_collections_touch_note
  AFTER INSERT OR DELETE ON public.note_collections
  FOR EACH ROW EXECUTE FUNCTION public.touch_parent_note();

REVOKE EXECUTE ON FUNCTION public.touch_parent_note() FROM PUBLIC, anon, authenticated;
-- END MIGRATION 20261213_collections.sql

-- ============================================================
-- MIGRATION 20261214_reel_facts.sql (copied verbatim)
-- ============================================================
-- ============================================================
-- 2026-12-14 · Facts, topics and word search per save (docs/reel-facts.md)
-- Additive and idempotent: safe to run more than once, drops no data.
-- Run after 20261213_collections.sql (reuses public.touch_parent_note()).
-- ============================================================

-- ------------------------------------------------------------
-- 1. Which saves have been read for facts. NULL = not yet.
--    facts_at also limits how many old saves are upgraded per day.
-- ------------------------------------------------------------
ALTER TABLE public.notes
  ADD COLUMN IF NOT EXISTS facts_version INTEGER,
  ADD COLUMN IF NOT EXISTS facts_at TIMESTAMPTZ,
  ADD COLUMN IF NOT EXISTS facts_attempts INTEGER NOT NULL DEFAULT 0;

-- ------------------------------------------------------------
-- 2. Topics: what saves are about ("Web design", "Chess").
--    One set per user. The backend matches near-identical names
--    (services/collections.same_name); this index is the backstop.
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.topics (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id UUID NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  name TEXT NOT NULL CHECK (char_length(btrim(name)) BETWEEN 1 AND 40),
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_topics_user_name ON public.topics(user_id, lower(btrim(name)));
ALTER TABLE public.topics ENABLE ROW LEVEL SECURITY;

CREATE TABLE IF NOT EXISTS public.note_topics (
  note_id UUID NOT NULL REFERENCES public.notes(id) ON DELETE CASCADE,
  topic_id UUID NOT NULL REFERENCES public.topics(id) ON DELETE CASCADE,
  PRIMARY KEY (note_id, topic_id)
);
CREATE INDEX IF NOT EXISTS idx_note_topics_topic ON public.note_topics(topic_id);
ALTER TABLE public.note_topics ENABLE ROW LEVEL SECURITY;

DROP TRIGGER IF EXISTS note_topics_touch_note ON public.note_topics;
CREATE TRIGGER note_topics_touch_note
  AFTER INSERT OR DELETE ON public.note_topics
  FOR EACH ROW EXECUTE FUNCTION public.touch_parent_note();

-- ------------------------------------------------------------
-- 3. Facts: the names, themes, techniques… a save holds, and
--    whether each was spoken, on screen or in the caption.
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.note_facts (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  note_id UUID NOT NULL REFERENCES public.notes(id) ON DELETE CASCADE,
  position INTEGER NOT NULL DEFAULT 0,
  kind TEXT NOT NULL CHECK (kind IN ('person', 'theme', 'technique', 'tool', 'product', 'place', 'work', 'claim')),
  name TEXT NOT NULL CHECK (char_length(btrim(name)) BETWEEN 1 AND 120),
  detail TEXT CHECK (detail IS NULL OR char_length(detail) <= 400),
  source TEXT NOT NULL CHECK (source IN ('speech', 'screen', 'caption', 'frame')),
  timestamp_seconds INTEGER,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_note_facts_note ON public.note_facts(note_id);
ALTER TABLE public.note_facts ENABLE ROW LEVEL SECURITY;

-- ------------------------------------------------------------
-- 4. Word search. English stems ("flaws" finds "flaw"), plus the
--    words as written for names, Hindi and Hinglish.
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.note_search (
  note_id UUID PRIMARY KEY REFERENCES public.notes(id) ON DELETE CASCADE,
  user_id UUID NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  words TSVECTOR NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_note_search_words ON public.note_search USING gin(words);
CREATE INDEX IF NOT EXISTS idx_note_search_user ON public.note_search(user_id);
ALTER TABLE public.note_search ENABLE ROW LEVEL SECURITY;

-- The text of a JSON list of strings, or of objects with a "text" field.
CREATE OR REPLACE FUNCTION public.json_list_text(p_list JSONB)
RETURNS TEXT
LANGUAGE sql
IMMUTABLE
SET search_path = public
AS $$
  SELECT CASE WHEN jsonb_typeof(p_list) = 'array' THEN
    (SELECT string_agg(CASE jsonb_typeof(item) WHEN 'string' THEN item #>> '{}' ELSE item ->> 'text' END, ' ')
     FROM jsonb_array_elements(p_list) AS item)
  END;
$$;

CREATE OR REPLACE FUNCTION public.refresh_note_search(p_note_id UUID)
RETURNS VOID
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  n public.notes%ROWTYPE;
  v_top TEXT;
  v_mid TEXT;
  v_low TEXT;
BEGIN
  SELECT * INTO n FROM public.notes WHERE id = p_note_id;
  IF NOT FOUND THEN
    RETURN;
  END IF;

  v_top := concat_ws(' ', n.title, n.category,
    (SELECT string_agg(tag, ' ') FROM public.note_tags WHERE note_id = p_note_id),
    (SELECT string_agg(t.name, ' ') FROM public.note_topics nt JOIN public.topics t ON t.id = nt.topic_id
     WHERE nt.note_id = p_note_id));
  v_mid := concat_ws(' ', n.summary, public.json_list_text(n.key_points), public.json_list_text(n.visible_text),
    (SELECT string_agg(concat_ws(' ', name, detail), ' ') FROM public.note_facts WHERE note_id = p_note_id),
    (SELECT string_agg(ocr_text, ' ') FROM public.note_frames WHERE note_id = p_note_id));
  -- A tsvector holds at most 1 MB; a 3-minute transcript is a few KB.
  v_low := left(concat_ws(' ', public.json_list_text(n.transcript), n.metadata ->> 'description'), 200000);

  INSERT INTO public.note_search (note_id, user_id, words)
  VALUES (p_note_id, n.user_id,
    setweight(to_tsvector('english', coalesce(v_top, '')) || to_tsvector('simple', coalesce(v_top, '')), 'A') ||
    setweight(to_tsvector('english', coalesce(v_mid, '')) || to_tsvector('simple', coalesce(v_mid, '')), 'B') ||
    setweight(to_tsvector('english', coalesce(v_low, '')) || to_tsvector('simple', coalesce(v_low, '')), 'C'))
  ON CONFLICT (note_id) DO UPDATE SET user_id = EXCLUDED.user_id, words = EXCLUDED.words;
END;
$$;

CREATE OR REPLACE FUNCTION public.note_search_on_note()
RETURNS TRIGGER
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
BEGIN
  PERFORM public.refresh_note_search(NEW.id);
  RETURN NULL;
END;
$$;

CREATE OR REPLACE FUNCTION public.note_search_on_child()
RETURNS TRIGGER
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
BEGIN
  IF TG_OP = 'DELETE' THEN
    PERFORM public.refresh_note_search(OLD.note_id);
  ELSE
    PERFORM public.refresh_note_search(NEW.note_id);
  END IF;
  RETURN NULL;
END;
$$;

-- Opening a save or ticking a to-do changes none of these columns, so it costs nothing here.
DROP TRIGGER IF EXISTS notes_search_insert ON public.notes;
CREATE TRIGGER notes_search_insert
  AFTER INSERT ON public.notes
  FOR EACH ROW EXECUTE FUNCTION public.note_search_on_note();
DROP TRIGGER IF EXISTS notes_search_update ON public.notes;
CREATE TRIGGER notes_search_update
  AFTER UPDATE OF title, category, summary, key_points, visible_text, transcript, metadata ON public.notes
  FOR EACH ROW EXECUTE FUNCTION public.note_search_on_note();
DROP TRIGGER IF EXISTS note_tags_search ON public.note_tags;
CREATE TRIGGER note_tags_search
  AFTER INSERT OR DELETE ON public.note_tags
  FOR EACH ROW EXECUTE FUNCTION public.note_search_on_child();

-- ------------------------------------------------------------
-- 5. Save one note's facts and topics in one go, replacing the old
--    ones. Facts and topics of another user's note can't be written.
-- ------------------------------------------------------------
CREATE OR REPLACE FUNCTION public.replace_note_facts(
  p_user_id UUID, p_note_id UUID, p_facts JSONB, p_topic_ids UUID[], p_version INTEGER
)
RETURNS BOOLEAN
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
BEGIN
  PERFORM 1 FROM public.notes WHERE id = p_note_id AND user_id = p_user_id FOR UPDATE;
  IF NOT FOUND THEN
    RETURN FALSE;  -- deleted while it was being read
  END IF;

  DELETE FROM public.note_facts WHERE note_id = p_note_id;
  INSERT INTO public.note_facts (note_id, position, kind, name, detail, source, timestamp_seconds)
  SELECT p_note_id, f.ordinality, f.item ->> 'kind', f.item ->> 'name', f.item ->> 'detail', f.item ->> 'source',
         (f.item ->> 'timestamp_seconds')::INTEGER
  FROM jsonb_array_elements(p_facts) WITH ORDINALITY AS f(item, ordinality);

  DELETE FROM public.note_topics WHERE note_id = p_note_id AND topic_id <> ALL (p_topic_ids);
  INSERT INTO public.note_topics (note_id, topic_id)
  SELECT p_note_id, t.id FROM public.topics t WHERE t.id = ANY (p_topic_ids) AND t.user_id = p_user_id
  ON CONFLICT DO NOTHING;

  UPDATE public.notes SET facts_version = p_version, facts_at = now(), facts_attempts = 0 WHERE id = p_note_id;
  PERFORM public.refresh_note_search(p_note_id);
  RETURN TRUE;
END;
$$;

-- ------------------------------------------------------------
-- 6. Find saves by words. Any word may match; more and better
--    matches rank higher, so a whole question can be passed in.
-- ------------------------------------------------------------
CREATE OR REPLACE FUNCTION public.any_word_query(p_query TEXT)
RETURNS TSQUERY
LANGUAGE sql
STABLE
SET search_path = public
AS $$
  -- The stems and the words as written. Words English ignores ("what", "the") are left out of
  -- both, or every save would match every question.
  SELECT coalesce(string_agg(DISTINCT quote_literal(word), ' | '), '')::TSQUERY
  FROM (
    SELECT unnest(tsvector_to_array(to_tsvector('english', coalesce(p_query, '')))) AS word
    UNION
    SELECT w FROM unnest(tsvector_to_array(to_tsvector('simple', coalesce(p_query, '')))) AS w
    WHERE to_tsvector('english', w) <> ''::TSVECTOR
  ) AS words;
$$;

CREATE OR REPLACE FUNCTION public.search_saves(p_user_id UUID, p_query TEXT, p_limit INTEGER DEFAULT 8)
RETURNS TABLE(note_id UUID, rank REAL)
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = public
AS $$
  SELECT s.note_id, ts_rank(s.words, q.query) AS rank
  FROM public.note_search s
  JOIN public.notes n ON n.id = s.note_id AND n.status = 'done'
  CROSS JOIN (SELECT public.any_word_query(p_query) AS query) q
  WHERE s.user_id = p_user_id AND s.words @@ q.query
  ORDER BY rank DESC, n.created_at DESC
  LIMIT greatest(1, least(p_limit, 50));
$$;

-- ------------------------------------------------------------
-- 7. Every save on some topics, with its facts: not the best few, all
--    of them. A save with no facts still comes back, so an answer can
--    say "from 14 of 14". Saves not read for facts yet have no topics;
--    those matching p_query are added with upgraded = false.
-- ------------------------------------------------------------
CREATE OR REPLACE FUNCTION public.collect_facts(
  p_user_id UUID, p_topic_ids UUID[], p_kinds TEXT[] DEFAULT NULL, p_query TEXT DEFAULT NULL
)
RETURNS TABLE(note_id UUID, title TEXT, upgraded BOOLEAN, facts JSONB)
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = public
AS $$
  SELECT n.id, n.title, n.facts_version IS NOT NULL,
    coalesce((SELECT jsonb_agg(jsonb_build_object('kind', f.kind, 'name', f.name, 'detail', f.detail,
                                                  'source', f.source, 'at', f.timestamp_seconds) ORDER BY f.position)
              FROM public.note_facts f
              WHERE f.note_id = n.id AND (p_kinds IS NULL OR f.kind = ANY (p_kinds))), '[]'::JSONB)
  FROM public.notes n
  WHERE n.user_id = p_user_id AND n.status = 'done'
    AND (
      EXISTS (SELECT 1 FROM public.note_topics nt WHERE nt.note_id = n.id AND nt.topic_id = ANY (p_topic_ids))
      OR (n.facts_version IS NULL AND p_query IS NOT NULL AND EXISTS (
            SELECT 1 FROM public.note_search s
            WHERE s.note_id = n.id AND s.words @@ plainto_tsquery('english', p_query)))
    )
  ORDER BY n.created_at DESC;
$$;

-- ------------------------------------------------------------
-- 8. The backend only, like the other functions.
-- ------------------------------------------------------------
REVOKE EXECUTE ON FUNCTION public.json_list_text(jsonb) FROM PUBLIC, anon, authenticated;
REVOKE EXECUTE ON FUNCTION public.refresh_note_search(uuid) FROM PUBLIC, anon, authenticated;
REVOKE EXECUTE ON FUNCTION public.note_search_on_note() FROM PUBLIC, anon, authenticated;
REVOKE EXECUTE ON FUNCTION public.note_search_on_child() FROM PUBLIC, anon, authenticated;
REVOKE EXECUTE ON FUNCTION public.replace_note_facts(uuid, uuid, jsonb, uuid[], integer) FROM PUBLIC, anon, authenticated;
REVOKE EXECUTE ON FUNCTION public.any_word_query(text) FROM PUBLIC, anon, authenticated;
REVOKE EXECUTE ON FUNCTION public.search_saves(uuid, text, integer) FROM PUBLIC, anon, authenticated;
REVOKE EXECUTE ON FUNCTION public.collect_facts(uuid, uuid[], text[], text) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.json_list_text(jsonb) TO service_role;
GRANT EXECUTE ON FUNCTION public.refresh_note_search(uuid) TO service_role;
GRANT EXECUTE ON FUNCTION public.replace_note_facts(uuid, uuid, jsonb, uuid[], integer) TO service_role;
GRANT EXECUTE ON FUNCTION public.any_word_query(text) TO service_role;
GRANT EXECUTE ON FUNCTION public.search_saves(uuid, text, integer) TO service_role;
GRANT EXECUTE ON FUNCTION public.collect_facts(uuid, uuid[], text[], text) TO service_role;

-- ------------------------------------------------------------
-- 9. Make the saves that already exist searchable.
-- ------------------------------------------------------------
SELECT public.refresh_note_search(n.id)
FROM public.notes n
WHERE NOT EXISTS (SELECT 1 FROM public.note_search s WHERE s.note_id = n.id);
-- END MIGRATION 20261214_reel_facts.sql

-- ============================================================
-- MIGRATION 20261215_ai_chat.sql (copied verbatim)
-- ============================================================
-- ============================================================
-- 2026-12-15 · AI chat: chats, what it knows about you, settings,
-- spend limits and meaning search (docs/ai-chat.md)
-- Additive and idempotent: safe to run more than once, drops no data.
-- Run after 20261214_reel_facts.sql.
-- ============================================================

-- ------------------------------------------------------------
-- 1. More AI providers. The only rule this migration changes: the
--    old list stays allowed, five are added (they power chat only).
-- ------------------------------------------------------------
ALTER TABLE public.user_ai_keys DROP CONSTRAINT IF EXISTS user_ai_keys_provider_check;
ALTER TABLE public.user_ai_keys ADD CONSTRAINT user_ai_keys_provider_check
  CHECK (provider IN ('groq', 'groq_vision', 'jina', 'tavily',
                      'gemini', 'openrouter', 'anthropic', 'openai', 'mistral'));

-- ------------------------------------------------------------
-- 2. Chats. The phone makes the id of a question, so sending it
--    twice never asks twice.
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.chats (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id UUID NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  title TEXT NOT NULL DEFAULT '' CHECK (char_length(title) <= 120),
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_chats_user ON public.chats(user_id, updated_at DESC);
ALTER TABLE public.chats ENABLE ROW LEVEL SECURITY;

CREATE TABLE IF NOT EXISTS public.chat_messages (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  chat_id UUID NOT NULL REFERENCES public.chats(id) ON DELETE CASCADE,
  user_id UUID NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  role TEXT NOT NULL CHECK (role IN ('user', 'assistant')),
  reply_to UUID REFERENCES public.chat_messages(id) ON DELETE CASCADE,
  text TEXT NOT NULL CHECK (char_length(text) <= 20000),
  data JSONB NOT NULL DEFAULT '{}'::jsonb,   -- saves shown, actions, model, coverage
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_chat_messages_chat ON public.chat_messages(chat_id, created_at);
CREATE INDEX IF NOT EXISTS idx_chat_messages_user ON public.chat_messages(user_id, created_at DESC);
CREATE UNIQUE INDEX IF NOT EXISTS uq_chat_messages_reply ON public.chat_messages(reply_to) WHERE reply_to IS NOT NULL;
ALTER TABLE public.chat_messages ENABLE ROW LEVEL SECURITY;

-- ------------------------------------------------------------
-- 3. Facts about the user: from what they type, never from a reel.
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.memory_items (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id UUID NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  text TEXT NOT NULL CHECK (char_length(btrim(text)) BETWEEN 1 AND 200),
  source TEXT NOT NULL DEFAULT 'user' CHECK (source IN ('user', 'chat')),
  expires_on DATE,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_memory_items_text ON public.memory_items(user_id, lower(btrim(text)));
ALTER TABLE public.memory_items ENABLE ROW LEVEL SECURITY;
DROP TRIGGER IF EXISTS memory_items_updated_at ON public.memory_items;
CREATE TRIGGER memory_items_updated_at
  BEFORE UPDATE ON public.memory_items
  FOR EACH ROW EXECUTE FUNCTION public.update_updated_at();

-- ------------------------------------------------------------
-- 4. Chat settings: order, monthly limits, model per purpose.
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.ai_settings (
  user_id UUID PRIMARY KEY REFERENCES auth.users(id) ON DELETE CASCADE,
  settings JSONB NOT NULL DEFAULT '{}'::jsonb,
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
ALTER TABLE public.ai_settings ENABLE ROW LEVEL SECURITY;

-- A model that is limited or down is left alone until this time.
CREATE TABLE IF NOT EXISTS public.ai_rests (
  user_id UUID NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  route TEXT NOT NULL,
  until TIMESTAMPTZ NOT NULL,
  reason TEXT,
  PRIMARY KEY (user_id, route)
);
ALTER TABLE public.ai_rests ENABLE ROW LEVEL SECURITY;

-- A key that was just added or replaced is tried right away.
CREATE OR REPLACE FUNCTION public.wake_ai_models()
RETURNS TRIGGER
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
BEGIN
  DELETE FROM public.ai_rests WHERE user_id = NEW.user_id AND starts_with(route, NEW.provider);
  RETURN NULL;
END;
$$;
DROP TRIGGER IF EXISTS user_ai_keys_wake ON public.user_ai_keys;
CREATE TRIGGER user_ai_keys_wake
  AFTER INSERT OR UPDATE OF verified_at ON public.user_ai_keys
  FOR EACH ROW EXECUTE FUNCTION public.wake_ai_models();

-- ------------------------------------------------------------
-- 5. Spend on paid keys, per provider and month, in US dollars.
--    The most a call could cost is reserved before it is made, in one
--    statement on one row, so questions asked at once can't pass the limit.
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.ai_spend (
  user_id UUID NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  provider TEXT NOT NULL,
  month DATE NOT NULL,
  spent NUMERIC(12, 6) NOT NULL DEFAULT 0 CHECK (spent >= 0),
  reserved NUMERIC(12, 6) NOT NULL DEFAULT 0 CHECK (reserved >= 0),
  tokens_in BIGINT NOT NULL DEFAULT 0,
  tokens_out BIGINT NOT NULL DEFAULT 0,
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  PRIMARY KEY (user_id, provider, month)
);
ALTER TABLE public.ai_spend ENABLE ROW LEVEL SECURITY;

-- Returns the month it was reserved in, or NULL when the limit would be passed.
CREATE OR REPLACE FUNCTION public.reserve_ai_spend(p_user_id UUID, p_provider TEXT, p_amount NUMERIC, p_limit NUMERIC)
RETURNS DATE
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_month DATE := date_trunc('month', now() AT TIME ZONE 'UTC')::DATE;
BEGIN
  IF p_amount IS NULL OR p_amount < 0 OR p_limit IS NULL THEN
    RETURN NULL;
  END IF;
  INSERT INTO public.ai_spend (user_id, provider, month) VALUES (p_user_id, p_provider, v_month)
  ON CONFLICT DO NOTHING;
  -- A call that never reported back (the function was stopped) counts as spent: never too little.
  UPDATE public.ai_spend SET spent = spent + reserved, reserved = 0
  WHERE user_id = p_user_id AND provider = p_provider AND month = v_month
    AND reserved > 0 AND updated_at < now() - interval '10 minutes';
  UPDATE public.ai_spend SET reserved = reserved + p_amount, updated_at = now()
  WHERE user_id = p_user_id AND provider = p_provider AND month = v_month
    AND spent + reserved + p_amount <= p_limit;
  IF FOUND THEN
    RETURN v_month;
  END IF;
  RETURN NULL;
END;
$$;

CREATE OR REPLACE FUNCTION public.settle_ai_spend(
  p_user_id UUID, p_provider TEXT, p_month DATE, p_reserved NUMERIC, p_actual NUMERIC,
  p_tokens_in BIGINT, p_tokens_out BIGINT
)
RETURNS VOID
LANGUAGE sql
SECURITY DEFINER
SET search_path = public
AS $$
  UPDATE public.ai_spend
  SET reserved = greatest(0, reserved - p_reserved), spent = spent + greatest(0, p_actual),
      tokens_in = tokens_in + greatest(0, p_tokens_in), tokens_out = tokens_out + greatest(0, p_tokens_out),
      updated_at = now()
  WHERE user_id = p_user_id AND provider = p_provider AND month = p_month;
$$;

-- ------------------------------------------------------------
-- 6. Search by meaning without a key: one small vector per save,
--    made by Supabase's built-in model. Jina's vectors stay in
--    note_embeddings; the two are never compared with each other.
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.note_vectors (
  note_id UUID PRIMARY KEY REFERENCES public.notes(id) ON DELETE CASCADE,
  user_id UUID NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  facts_version INTEGER NOT NULL DEFAULT 0,   -- what the text was made from
  embedding vector(384) NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_note_vectors_user ON public.note_vectors(user_id);
ALTER TABLE public.note_vectors ENABLE ROW LEVEL SECURITY;

-- Saves with no vector yet, or one made before the save was read for facts.
CREATE OR REPLACE FUNCTION public.saves_to_embed(p_user_id UUID, p_limit INTEGER DEFAULT 6)
RETURNS TABLE(note_id UUID, facts_version INTEGER, content TEXT)
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = public
AS $$
  SELECT n.id, coalesce(n.facts_version, 0),
    left(concat_ws('. ', n.title,
      (SELECT string_agg(t.name, ', ') FROM public.note_topics nt JOIN public.topics t ON t.id = nt.topic_id
       WHERE nt.note_id = n.id),
      n.summary,
      (SELECT string_agg(f.name, ', ' ORDER BY f.position) FROM public.note_facts f WHERE f.note_id = n.id)), 1600)
  FROM public.notes n
  LEFT JOIN public.note_vectors v ON v.note_id = n.id
  WHERE n.user_id = p_user_id AND n.status = 'done'
    AND (v.note_id IS NULL OR v.facts_version <> coalesce(n.facts_version, 0))
  ORDER BY n.created_at DESC
  LIMIT greatest(1, least(p_limit, 50));
$$;

CREATE OR REPLACE FUNCTION public.search_saves_by_meaning(p_user_id UUID, p_embedding vector(384), p_limit INTEGER DEFAULT 8)
RETURNS TABLE(note_id UUID, similarity DOUBLE PRECISION)
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = public, extensions  -- pgvector lives in one or the other
AS $$
  SELECT v.note_id, 1 - (v.embedding <=> p_embedding)
  FROM public.note_vectors v JOIN public.notes n ON n.id = v.note_id AND n.status = 'done'
  WHERE v.user_id = p_user_id
  ORDER BY v.embedding <=> p_embedding
  LIMIT greatest(1, least(p_limit, 50));
$$;

-- The same over Jina's vectors, which cover every part of a save: its best part counts.
CREATE OR REPLACE FUNCTION public.search_saves_by_jina(p_user_id UUID, p_embedding vector(1024), p_limit INTEGER DEFAULT 8)
RETURNS TABLE(note_id UUID, similarity DOUBLE PRECISION)
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = public, extensions  -- pgvector lives in one or the other
AS $$
  SELECT e.note_id, max(1 - (e.embedding <=> p_embedding)) AS similarity
  FROM public.note_embeddings e JOIN public.notes n ON n.id = e.note_id AND n.status = 'done'
  WHERE n.user_id = p_user_id AND e.embedding IS NOT NULL
  GROUP BY e.note_id
  ORDER BY similarity DESC
  LIMIT greatest(1, least(p_limit, 50));
$$;

-- ------------------------------------------------------------
-- 7. Server only.
-- ------------------------------------------------------------
REVOKE EXECUTE ON FUNCTION public.wake_ai_models() FROM PUBLIC, anon, authenticated;
REVOKE EXECUTE ON FUNCTION public.reserve_ai_spend(uuid, text, numeric, numeric) FROM PUBLIC, anon, authenticated;
REVOKE EXECUTE ON FUNCTION public.settle_ai_spend(uuid, text, date, numeric, numeric, bigint, bigint) FROM PUBLIC, anon, authenticated;
REVOKE EXECUTE ON FUNCTION public.saves_to_embed(uuid, integer) FROM PUBLIC, anon, authenticated;
REVOKE EXECUTE ON FUNCTION public.search_saves_by_meaning(uuid, vector, integer) FROM PUBLIC, anon, authenticated;
REVOKE EXECUTE ON FUNCTION public.search_saves_by_jina(uuid, vector, integer) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.reserve_ai_spend(uuid, text, numeric, numeric) TO service_role;
GRANT EXECUTE ON FUNCTION public.settle_ai_spend(uuid, text, date, numeric, numeric, bigint, bigint) TO service_role;
GRANT EXECUTE ON FUNCTION public.saves_to_embed(uuid, integer) TO service_role;
GRANT EXECUTE ON FUNCTION public.search_saves_by_meaning(uuid, vector, integer) TO service_role;
GRANT EXECUTE ON FUNCTION public.search_saves_by_jina(uuid, vector, integer) TO service_role;
-- END MIGRATION 20261215_ai_chat.sql

-- ============================================================
-- MIGRATION 20261216_chat_sync.sql (copied verbatim)
-- ============================================================
-- ============================================================
-- 2026-12-16 · Chats on every device (docs/ai-chat.md, "Chats on
-- every device"): pin, rename and delete that reach other devices,
-- and a change feed the phone and the website read from a cursor.
-- Additive and idempotent: safe to run more than once, drops no data.
-- Run after 20261215_ai_chat.sql.
-- ============================================================

-- ------------------------------------------------------------
-- 1. Pinned, and deleted: a deleted chat keeps an empty row, so other
--    devices learn that it's gone. Its messages are removed at once.
-- ------------------------------------------------------------
ALTER TABLE public.chats ADD COLUMN IF NOT EXISTS pinned BOOLEAN NOT NULL DEFAULT false;
ALTER TABLE public.chats ADD COLUMN IF NOT EXISTS deleted_at TIMESTAMPTZ;

-- ------------------------------------------------------------
-- 2. Which transaction last wrote a row. A device asks for rows after
--    the last (xid, id) it has, below the oldest transaction still
--    running, so a row written by a slower transaction is never skipped.
--    Rows from before this migration have 0 and come in the first sync.
-- ------------------------------------------------------------
ALTER TABLE public.chats ADD COLUMN IF NOT EXISTS xid xid8 NOT NULL DEFAULT '0'::xid8;
ALTER TABLE public.chat_messages ADD COLUMN IF NOT EXISTS xid xid8 NOT NULL DEFAULT '0'::xid8;
CREATE INDEX IF NOT EXISTS idx_chats_changes ON public.chats(user_id, xid, id);
CREATE INDEX IF NOT EXISTS idx_chat_messages_changes ON public.chat_messages(user_id, xid, id);

CREATE OR REPLACE FUNCTION public.stamp_chat_change()
RETURNS TRIGGER
LANGUAGE plpgsql
SET search_path = public
AS $$
BEGIN
  NEW.xid := pg_current_xact_id();
  RETURN NEW;
END;
$$;
DROP TRIGGER IF EXISTS chats_change ON public.chats;
CREATE TRIGGER chats_change BEFORE INSERT OR UPDATE ON public.chats
  FOR EACH ROW EXECUTE FUNCTION public.stamp_chat_change();
DROP TRIGGER IF EXISTS chat_messages_change ON public.chat_messages;
CREATE TRIGGER chat_messages_change BEFORE INSERT OR UPDATE ON public.chat_messages
  FOR EACH ROW EXECUTE FUNCTION public.stamp_chat_change();

-- ------------------------------------------------------------
-- 3. The change feed: chats and messages after a cursor, oldest first.
--    One more row than asked for says that there is more.
-- ------------------------------------------------------------
CREATE OR REPLACE FUNCTION public.chat_changes(p_user_id UUID, p_xid xid8, p_id UUID, p_limit INTEGER DEFAULT 200)
RETURNS JSONB
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = public
AS $$
  WITH horizon AS (SELECT pg_snapshot_xmin(pg_current_snapshot()) AS x),
  rows AS (
    SELECT * FROM (
      SELECT 'chat' AS kind, c.xid, c.id, jsonb_build_object(
          'id', c.id, 'title', c.title, 'pinned', c.pinned, 'created_at', c.created_at,
          'updated_at', c.updated_at, 'deleted', c.deleted_at IS NOT NULL) AS row
      FROM public.chats c, horizon h
      WHERE c.user_id = p_user_id AND c.xid < h.x AND (c.xid, c.id) > (p_xid, p_id)
      UNION ALL
      SELECT 'message', m.xid, m.id, jsonb_build_object(
          'id', m.id, 'chat_id', m.chat_id, 'role', m.role, 'reply_to', m.reply_to,
          'text', m.text, 'data', m.data, 'created_at', m.created_at)
      FROM public.chat_messages m, horizon h
      WHERE m.user_id = p_user_id AND m.xid < h.x AND (m.xid, m.id) > (p_xid, p_id)
    ) both_kinds
    ORDER BY xid, id
    LIMIT greatest(1, least(p_limit, 500)) + 1
  )
  SELECT jsonb_build_object(
    'horizon', (SELECT x::text FROM horizon),
    'rows', coalesce((SELECT jsonb_agg(jsonb_build_object('kind', kind, 'xid', xid::text, 'id', id, 'row', row) ORDER BY xid, id) FROM rows), '[]'::jsonb));
$$;

-- ------------------------------------------------------------
-- 4. Server only, like the rest of the chat.
-- ------------------------------------------------------------
REVOKE EXECUTE ON FUNCTION public.stamp_chat_change() FROM PUBLIC, anon, authenticated;
REVOKE EXECUTE ON FUNCTION public.chat_changes(uuid, xid8, uuid, integer) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.chat_changes(uuid, xid8, uuid, integer) TO service_role;
-- END MIGRATION 20261216_chat_sync.sql

-- ============================================================
-- MIGRATION 20261217_model_picks.sql (copied verbatim)
-- People pick the models their keys are used with (docs/model-picking.md). Keys saved before
-- that keep the models they were using, so nothing stops working; keys added from now on
-- are used only once their owner picks. Picks live in ai_settings.settings:
--   models: { group id: [{model, name, price?}] }      chat, first tried first
--   saving: { text: [{provider, model, name, price?}], vision: [...] }   saving reels
-- Must match builtInPicks() in supabase/functions/chat/models.ts. Data only: schema.sql is unchanged.

WITH defaults(provider, group_id, picks) AS (VALUES
  ('groq', 'groq', '[{"model":"openai/gpt-oss-120b","name":"GPT-OSS 120B"},{"model":"openai/gpt-oss-20b","name":"GPT-OSS 20B"}]'::jsonb),
  ('gemini', 'gemini', '[{"model":"gemini-3.5-flash-lite","name":"Gemini 3.5 Flash-Lite"}]'::jsonb),
  ('openrouter', 'openrouter_free', '[{"model":"google/gemma-4-31b-it:free","name":"Gemma 4 (free)"},{"model":"openrouter/free","name":"free model"}]'::jsonb),
  ('openrouter', 'openrouter', '[{"model":"anthropic/claude-haiku-5.5","name":"Claude Haiku 5.5","price":{"in":0.1,"out":0.5}},{"model":"openai/gpt-oss-120b","name":"GPT-OSS 120B","price":{"in":0.09,"out":0.36}}]'::jsonb),
  ('anthropic', 'anthropic', '[{"model":"claude-haiku-5-5","name":"Claude Haiku 5.5","price":{"in":0.1,"out":0.5}}]'::jsonb),
  ('openai', 'openai', '[{"model":"gpt-6-luna","name":"GPT-6 Luna","price":{"in":0.1,"out":0.5}}]'::jsonb),
  ('mistral', 'mistral', '[{"model":"mistral-small-latest","name":"Mistral Small","price":{"in":0.15,"out":0.6}}]'::jsonb)
),
per_user AS (
  SELECT k.user_id, jsonb_object_agg(d.group_id, d.picks) AS models, bool_or(k.provider = 'groq') AS has_groq
  FROM public.user_ai_keys k
  JOIN defaults d ON d.provider = k.provider
  GROUP BY k.user_id
)
INSERT INTO public.ai_settings (user_id, settings)
SELECT user_id,
  jsonb_build_object(
    'models', models,
    'saving', CASE WHEN has_groq THEN
      '{"text":[{"provider":"groq","model":"openai/gpt-oss-120b","name":"GPT-OSS 120B"}],"vision":[{"provider":"groq","model":"qwen/qwen3.8-27b","name":"Qwen3.8 27B"}]}'::jsonb
      ELSE '{"text":[],"vision":[]}'::jsonb END)
FROM per_user
ON CONFLICT (user_id) DO UPDATE SET
  settings = public.ai_settings.settings || jsonb_build_object(
    'models', EXCLUDED.settings -> 'models' || COALESCE(public.ai_settings.settings -> 'models', '{}'::jsonb),
    'saving', COALESCE(public.ai_settings.settings -> 'saving', EXCLUDED.settings -> 'saving')),
  updated_at = now();
-- END MIGRATION 20261217_model_picks.sql
