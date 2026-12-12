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
