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
