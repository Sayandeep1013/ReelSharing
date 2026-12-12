-- Facts, topics and search on a real Postgres. Any failed ASSERT stops the run.
\set ON_ERROR_STOP on
BEGIN;
INSERT INTO auth.users (id) VALUES ('00000000-0000-0000-0000-00000000000a'), ('00000000-0000-0000-0000-00000000000b');

CREATE FUNCTION pg_temp.save(p_user TEXT, p_title TEXT, p_speech TEXT DEFAULT '', p_summary TEXT DEFAULT '')
RETURNS UUID LANGUAGE sql AS $$
  INSERT INTO public.notes (user_id, title, status, summary, transcript)
  VALUES (('00000000-0000-0000-0000-00000000000' || p_user)::UUID, p_title, 'done', p_summary,
          jsonb_build_array(jsonb_build_object('start', 0, 'end', 5, 'text', p_speech)))
  RETURNING id $$;
CREATE FUNCTION pg_temp.top(p_user TEXT, p_query TEXT) RETURNS TEXT LANGUAGE sql AS $$
  SELECT n.title FROM public.search_saves(('00000000-0000-0000-0000-00000000000' || p_user)::UUID, p_query) s
  JOIN public.notes n ON n.id = s.note_id ORDER BY s.rank DESC LIMIT 1 $$;

DO $$
DECLARE
  a CONSTANT UUID := '00000000-0000-0000-0000-00000000000a';
  b CONSTANT UUID := '00000000-0000-0000-0000-00000000000b';
  v_shadow UUID; v_chess UUID; v_hindi UUID; v_other UUID; v_old UUID; v_note UUID; v_topic UUID; v_other_topic UUID;
  v_before TIMESTAMPTZ; i INTEGER; r RECORD;
BEGIN
  v_shadow := pg_temp.save('a', 'Shadow Slave review', 'the biggest flaw of Sunny is that he cannot lie and what the author did');
  v_chess := pg_temp.save('a', 'A brutal endgame', 'the rook goes to the seventh and what a move the king has');
  v_hindi := pg_temp.save('a', 'Paneer recipe', 'पनीर को धीमी आंच पर पकाएं aur thoda namak dalo');
  v_other := pg_temp.save('b', 'Flaws in Shadow Slave', 'flaw flaw flaw');

  -- A whole question finds the reel without naming it, and stems match ("flaws" / "flaw").
  ASSERT pg_temp.top('a', 'What flaws did the creator talk about?') = 'Shadow Slave review', 'question without a name';
  ASSERT (SELECT count(*) FROM public.search_saves(a, 'What flaws did he talk about?')) = 1, 'filler words match nothing';
  ASSERT (SELECT count(*) FROM public.search_saves(a, 'what is the')) = 0, 'only filler words';
  ASSERT (SELECT count(*) FROM public.search_saves(a, '')) = 0, 'empty query';
  ASSERT (SELECT count(*) FROM public.search_saves(a, $q$it's "a" & | ! <-> :* \ ' test$q$)) >= 0, 'odd characters';
  ASSERT pg_temp.top('a', 'पनीर') = 'Paneer recipe', 'Hindi';
  ASSERT pg_temp.top('a', 'namak kitna dalna hai') = 'Paneer recipe', 'Hinglish';
  -- One user's words never find another user's save.
  ASSERT NOT EXISTS (SELECT 1 FROM public.search_saves(a, 'flaws') WHERE note_id = v_other), 'other user';

  -- Facts: stored, searchable, replaced as a whole, and the save goes out with the next sync.
  INSERT INTO public.topics (user_id, name) VALUES (a, 'Chess') RETURNING id INTO v_topic;
  INSERT INTO public.topics (user_id, name) VALUES (b, 'Chess') RETURNING id INTO v_other_topic;
  UPDATE public.notes SET facts_attempts = 2 WHERE id = v_chess;
  ASSERT public.replace_note_facts(a, v_chess, '[
    {"kind":"person","name":"Magnus Carlsen","detail":null,"source":"screen","timestamp_seconds":3},
    {"kind":"person","name":"Hikaru Nakamura","detail":"Plays black","source":"screen","timestamp_seconds":null}]',
    ARRAY[v_topic, v_other_topic], 1), 'stored';
  ASSERT (SELECT count(*) FROM public.note_facts WHERE note_id = v_chess) = 2, 'two facts';
  ASSERT (SELECT array_agg(topic_id) FROM public.note_topics WHERE note_id = v_chess) = ARRAY[v_topic], 'own topics only';
  ASSERT (SELECT facts_version = 1 AND facts_at IS NOT NULL AND facts_attempts = 0 FROM public.notes WHERE id = v_chess), 'marked';
  ASSERT pg_temp.top('a', 'who played nakamura') = 'A brutal endgame', 'found by an on-screen name';
  ASSERT pg_temp.top('a', 'chess players') = 'A brutal endgame', 'found by topic';
  ASSERT public.replace_note_facts(a, v_chess, '[]', ARRAY[]::UUID[], 1), 'replaced';
  ASSERT (SELECT count(*) FROM public.note_facts WHERE note_id = v_chess) = 0, 'old facts gone';
  ASSERT (SELECT count(*) FROM public.note_topics WHERE note_id = v_chess) = 0, 'old topics gone';
  ASSERT (SELECT count(*) FROM public.search_saves(a, 'nakamura')) = 0, 'old facts not searchable';
  -- Nobody can write to another user's save, and a deleted save is reported.
  ASSERT NOT public.replace_note_facts(b, v_chess, '[{"kind":"claim","name":"x","source":"speech"}]', ARRAY[]::UUID[], 1), 'not the owner';
  ASSERT (SELECT count(*) FROM public.note_facts WHERE note_id = v_chess) = 0, 'nothing written';
  ASSERT NOT public.replace_note_facts(a, gen_random_uuid(), '[]', ARRAY[]::UUID[], 1), 'no such save';

  -- "List all the themes across my web design reels": every one of 14, even one without themes.
  INSERT INTO public.topics (user_id, name) VALUES (a, 'Web design') RETURNING id INTO v_topic;
  FOR i IN 1..14 LOOP
    v_note := pg_temp.save('a', 'Web design reel ' || i);
    PERFORM public.replace_note_facts(a, v_note, CASE WHEN i = 14 THEN '[]'::JSONB ELSE jsonb_build_array(
      jsonb_build_object('kind', 'theme', 'name', 'Theme ' || i, 'source', 'speech'),
      jsonb_build_object('kind', 'tool', 'name', 'Figma', 'source', 'speech')) END, ARRAY[v_topic], 1);
  END LOOP;
  v_old := pg_temp.save('a', 'Old reel on web design');  -- not read for facts yet
  PERFORM pg_temp.save('b', 'Web design, other user');
  SELECT count(*) AS saves, count(*) FILTER (WHERE upgraded) AS upgraded, sum(jsonb_array_length(facts)) AS themes
    INTO r FROM public.collect_facts(a, ARRAY[v_topic], ARRAY['theme'], 'web design');
  ASSERT r.saves = 15 AND r.upgraded = 14 AND r.themes = 13, format('collect: %s', r);
  ASSERT (SELECT count(*) FROM public.collect_facts(a, ARRAY[v_topic])) = 14, 'topic only';
  ASSERT (SELECT count(*) FROM public.collect_facts(b, ARRAY[v_topic])) = 0, 'other user collects nothing';

  -- Editing a title or tag updates search. Deleting a save removes everything about it.
  UPDATE public.notes SET title = 'Kasparov classic' WHERE id = v_chess;
  ASSERT pg_temp.top('a', 'kasparov') = 'Kasparov classic', 'title edit';
  INSERT INTO public.note_tags (note_id, tag) VALUES (v_chess, 'zugzwang');
  ASSERT pg_temp.top('a', 'zugzwang') = 'Kasparov classic', 'tag added';
  DELETE FROM public.note_tags WHERE note_id = v_chess;
  ASSERT (SELECT count(*) FROM public.search_saves(a, 'zugzwang')) = 0, 'tag removed';
  DELETE FROM public.notes WHERE id = v_note;
  ASSERT NOT EXISTS (SELECT 1 FROM public.note_search WHERE note_id = v_note)
     AND NOT EXISTS (SELECT 1 FROM public.note_topics WHERE note_id = v_note), 'deleted with the save';
  -- Deleting the account removes the rest (saves with tags, topics and search rows cascade together).
  DELETE FROM auth.users WHERE id = a;
  ASSERT NOT EXISTS (SELECT 1 FROM public.note_search WHERE user_id = a)
     AND NOT EXISTS (SELECT 1 FROM public.topics WHERE user_id = a), 'deleted with the account';
END $$;

-- A signed-in app client can't read these tables or call these functions directly.
INSERT INTO public.topics (user_id, name) VALUES ('00000000-0000-0000-0000-00000000000b', 'Private');
SET LOCAL ROLE authenticated;
SELECT set_config('request.jwt.claim.sub', '00000000-0000-0000-0000-00000000000a', true);
DO $$
BEGIN
  ASSERT (SELECT count(*) FROM public.topics) = 0 AND (SELECT count(*) FROM public.note_search) = 0, 'tables are closed';
  BEGIN
    PERFORM public.search_saves('00000000-0000-0000-0000-00000000000b', 'flaws');
    RAISE EXCEPTION 'search_saves is open to clients';
  EXCEPTION WHEN insufficient_privilege THEN NULL;
  END;
  BEGIN
    PERFORM public.collect_facts('00000000-0000-0000-0000-00000000000b', ARRAY[]::UUID[]);
    RAISE EXCEPTION 'collect_facts is open to clients';
  EXCEPTION WHEN insufficient_privilege THEN NULL;
  END;
END $$;
ROLLBACK;
\echo 'reel_facts: all checks passed'
