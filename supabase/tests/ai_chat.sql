-- Chat tables, spend limits and meaning search on a real Postgres. Any failed ASSERT stops the run.
\set ON_ERROR_STOP on
BEGIN;
INSERT INTO auth.users (id) VALUES ('00000000-0000-0000-0000-00000000000a'), ('00000000-0000-0000-0000-00000000000b');

DO $$
DECLARE
  a CONSTANT UUID := '00000000-0000-0000-0000-00000000000a';
  b CONSTANT UUID := '00000000-0000-0000-0000-00000000000b';
  v_month DATE; v_chat UUID; v_question UUID; v_note UUID; v_other UUID; i INTEGER; n INTEGER := 0;
  unit_x vector(384); unit_y vector(384);
BEGIN
  -- New providers are accepted, the old ones still are, an unknown one isn't.
  PERFORM public.set_user_ai_key(a, 'anthropic', 'sk-fixture', 'ture');
  PERFORM public.set_user_ai_key(a, 'groq', 'gsk-fixture', 'ture');
  ASSERT (SELECT count(*) FROM public.get_user_ai_keys(a)) = 2, 'two keys';
  BEGIN
    PERFORM public.set_user_ai_key(a, 'nonsense', 'x', 'x');
    RAISE EXCEPTION 'unknown provider accepted';
  EXCEPTION WHEN check_violation THEN NULL;
  END;

  -- Replacing a key wakes its models, and only its own.
  INSERT INTO public.ai_rests (user_id, route, until) VALUES
    (a, 'groq', now() + interval '1 hour'), (a, 'groq_small', now() + interval '1 hour'), (a, 'gemini', now() + interval '1 hour');
  PERFORM public.set_user_ai_key(a, 'groq', 'gsk-fixture-2', 'ure2');
  ASSERT (SELECT array_agg(route) FROM public.ai_rests WHERE user_id = a) = ARRAY['gemini'], 'woken';

  -- $1.00 limit, calls that could cost $0.30: three fit, the rest don't.
  FOR i IN 1..10 LOOP
    IF public.reserve_ai_spend(a, 'anthropic', 0.30, 1.00) IS NOT NULL THEN n := n + 1; END IF;
  END LOOP;
  ASSERT n = 3, format('%s reservations fit in the limit', n);
  v_month := (SELECT month FROM public.ai_spend WHERE user_id = a AND provider = 'anthropic');
  -- The real cost replaces the reservation, which makes room again.
  PERFORM public.settle_ai_spend(a, 'anthropic', v_month, 0.30, 0.01, 1000, 200);
  ASSERT (SELECT spent = 0.01 AND reserved = 0.60 AND tokens_in = 1000 AND tokens_out = 200
          FROM public.ai_spend WHERE user_id = a), 'settled';
  ASSERT public.reserve_ai_spend(a, 'anthropic', 0.30, 1.00) IS NOT NULL, 'room again';
  ASSERT public.reserve_ai_spend(a, 'anthropic', 0.30, 0) IS NULL, 'limit zero';
  ASSERT public.reserve_ai_spend(a, 'anthropic', -5, 1.00) IS NULL, 'negative amount';
  ASSERT public.reserve_ai_spend(a, 'anthropic', 0.01, NULL) IS NULL, 'no limit set means off';
  ASSERT public.reserve_ai_spend(a, 'openai', 0.30, 1.00) IS NOT NULL, 'each provider has its own limit';
  ASSERT public.reserve_ai_spend(b, 'anthropic', 0.30, 1.00) IS NOT NULL, 'each user has their own limit';
  -- A call that never reported back is counted as spent, not forgotten.
  UPDATE public.ai_spend SET updated_at = now() - interval '11 minutes' WHERE user_id = a AND provider = 'anthropic';
  ASSERT public.reserve_ai_spend(a, 'anthropic', 0.30, 1.00) IS NULL, 'lost calls still count';
  ASSERT (SELECT spent = 0.91 AND reserved = 0 FROM public.ai_spend WHERE user_id = a AND provider = 'anthropic'), 'counted as spent';

  -- One answer per question; a chat takes its messages with it.
  INSERT INTO public.chats (user_id) VALUES (a) RETURNING id INTO v_chat;
  INSERT INTO public.chat_messages (chat_id, user_id, role, text) VALUES (v_chat, a, 'user', 'hi') RETURNING id INTO v_question;
  INSERT INTO public.chat_messages (chat_id, user_id, role, text, reply_to) VALUES (v_chat, a, 'assistant', 'hello', v_question);
  BEGIN
    INSERT INTO public.chat_messages (chat_id, user_id, role, text, reply_to) VALUES (v_chat, a, 'assistant', 'again', v_question);
    RAISE EXCEPTION 'two answers to one question';
  EXCEPTION WHEN unique_violation THEN NULL;
  END;
  DELETE FROM public.chats WHERE id = v_chat;
  ASSERT (SELECT count(*) FROM public.chat_messages) = 0, 'messages go with the chat';

  -- The same fact isn't stored twice.
  INSERT INTO public.memory_items (user_id, text) VALUES (a, 'Vegetarian');
  BEGIN
    INSERT INTO public.memory_items (user_id, text) VALUES (a, ' vegetarian ');
    RAISE EXCEPTION 'fact stored twice';
  EXCEPTION WHEN unique_violation THEN NULL;
  END;
  INSERT INTO public.memory_items (user_id, text) VALUES (b, 'Vegetarian');

  -- Meaning search: only finished saves of that user, nearest first, re-made after facts change.
  unit_x := ('[1' || repeat(',0', 383) || ']')::vector;
  unit_y := ('[0,1' || repeat(',0', 382) || ']')::vector;
  INSERT INTO public.notes (user_id, title, status) VALUES (a, 'Near', 'done') RETURNING id INTO v_note;
  INSERT INTO public.notes (user_id, title, status) VALUES (a, 'Far', 'done') RETURNING id INTO v_other;
  INSERT INTO public.notes (user_id, title, status) VALUES (a, 'Waiting', 'pending'), (b, 'Not mine', 'done');
  ASSERT (SELECT count(*) FROM public.saves_to_embed(a)) = 2, 'two to embed';
  INSERT INTO public.note_vectors (note_id, user_id, embedding) VALUES (v_note, a, unit_x), (v_other, a, unit_y);
  ASSERT (SELECT count(*) FROM public.saves_to_embed(a)) = 0, 'all embedded';
  ASSERT (SELECT array_agg(note_id) FROM public.search_saves_by_meaning(a, unit_x, 1)) = ARRAY[v_note], 'nearest first';
  ASSERT (SELECT count(*) FROM public.search_saves_by_meaning(b, unit_x)) = 0, 'other user finds nothing';
  PERFORM public.replace_note_facts(a, v_note, '[{"kind":"claim","name":"New","source":"speech"}]', ARRAY[]::UUID[], 1);
  ASSERT (SELECT content FROM public.saves_to_embed(a)) LIKE 'Near%New', 're-made with its facts';
  INSERT INTO public.note_embeddings (note_id, chunk_type, chunk_text, embedding) VALUES
    (v_note, 'summary', 'x', ('[1' || repeat(',0', 1023) || ']')::vector), (v_note, 'transcript', 'y', ('[0,1' || repeat(',0', 1022) || ']')::vector);
  ASSERT (SELECT count(*) = 1 AND max(similarity) > 0.99 FROM public.search_saves_by_jina(a, ('[1' || repeat(',0', 1023) || ']')::vector)), 'best part counts';
  ASSERT (SELECT count(*) FROM public.search_saves_by_jina(b, ('[1' || repeat(',0', 1023) || ']')::vector)) = 0, 'other user, jina';

  DELETE FROM auth.users WHERE id = a;
  ASSERT (SELECT count(*) FROM public.memory_items) = 1 AND (SELECT count(*) FROM public.ai_spend WHERE user_id = a) = 0
     AND (SELECT count(*) FROM public.note_vectors) = 0, 'everything goes with the account';
END $$;

INSERT INTO public.chats (user_id, title) VALUES ('00000000-0000-0000-0000-00000000000b', 'Private');
SET LOCAL ROLE authenticated;
SELECT set_config('request.jwt.claim.sub', '00000000-0000-0000-0000-00000000000b', true);
DO $$
BEGIN
  -- Even the owner reads these only through the server.
  ASSERT (SELECT count(*) FROM public.chats) = 0 AND (SELECT count(*) FROM public.memory_items) = 0
     AND (SELECT count(*) FROM public.ai_spend) = 0 AND (SELECT count(*) FROM public.ai_settings) = 0, 'tables are closed';
  BEGIN
    PERFORM public.reserve_ai_spend('00000000-0000-0000-0000-00000000000b', 'openai', 0.1, 1);
    RAISE EXCEPTION 'reserve_ai_spend is open to clients';
  EXCEPTION WHEN insufficient_privilege THEN NULL;
  END;
END $$;
ROLLBACK;
\echo 'ai_chat: all checks passed'
