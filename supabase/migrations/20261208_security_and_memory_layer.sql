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
