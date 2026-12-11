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
