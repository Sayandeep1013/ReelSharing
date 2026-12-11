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
