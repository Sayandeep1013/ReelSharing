-- The chat change feed on a real Postgres. Each statement is its own transaction, as in the app:
-- a transaction can't see its own rows in the feed until it has committed.
\set ON_ERROR_STOP on
INSERT INTO auth.users (id) VALUES ('00000000-0000-0000-0000-0000000000c1'), ('00000000-0000-0000-0000-0000000000c2');
INSERT INTO public.chats (id, user_id, title) VALUES
  ('00000000-0000-0000-0000-00000000c4a1', '00000000-0000-0000-0000-0000000000c1', 'Which reel had the 3D watch?'),
  ('00000000-0000-0000-0000-00000000c4b1', '00000000-0000-0000-0000-0000000000c2', 'Not yours');
INSERT INTO public.chat_messages (chat_id, user_id, role, text) VALUES
  ('00000000-0000-0000-0000-00000000c4a1', '00000000-0000-0000-0000-0000000000c1', 'user', 'Which reel had the 3D watch?'),
  ('00000000-0000-0000-0000-00000000c4b1', '00000000-0000-0000-0000-0000000000c2', 'user', 'PRIVATE');
INSERT INTO public.chat_messages (chat_id, user_id, role, text) VALUES
  ('00000000-0000-0000-0000-00000000c4a1', '00000000-0000-0000-0000-0000000000c1', 'assistant', 'The watch site.');
CREATE TEMP TABLE cursor_at (xid xid8, id UUID);

DO $$
DECLARE
  a CONSTANT UUID := '00000000-0000-0000-0000-0000000000c1';
  zero CONSTANT UUID := '00000000-0000-0000-0000-000000000000';
  r JSONB; page JSONB;
BEGIN
  r := public.chat_changes(a, '0'::xid8, zero, 200);
  ASSERT jsonb_array_length(r->'rows') = 3, format('everything of theirs, nothing else: %s', r);
  ASSERT NOT r::text LIKE '%PRIVATE%', 'nothing of the other user';
  ASSERT (SELECT array_agg(x->>'kind' ORDER BY ord) FROM jsonb_array_elements(r->'rows') WITH ORDINALITY t(x, ord)) = ARRAY['chat', 'message', 'message'], 'in the order they were written';
  ASSERT (r->'rows'->0->'row'->>'deleted')::boolean = false, 'not deleted';
  -- Pages: one more row than asked for says there is more.
  page := public.chat_changes(a, '0'::xid8, zero, 1);
  ASSERT jsonb_array_length(page->'rows') = 2, 'one and a sign of more';
  page := public.chat_changes(a, (page->'rows'->0->>'xid')::xid8, (page->'rows'->0->>'id')::uuid, 1);
  ASSERT page->'rows'->0->>'id' = r->'rows'->1->>'id', 'the next page starts after the cursor';
  INSERT INTO cursor_at VALUES ((r->>'horizon')::xid8, zero);
  ASSERT jsonb_array_length(public.chat_changes(a, (r->>'horizon')::xid8, zero, 200)->'rows') = 0, 'nothing new';
END $$;

-- A rename, then a delete, come again after the cursor.
UPDATE public.chats SET title = 'Watch' WHERE id = '00000000-0000-0000-0000-00000000c4a1';
DO $$
DECLARE r JSONB;
BEGIN
  r := public.chat_changes('00000000-0000-0000-0000-0000000000c1', (SELECT xid FROM cursor_at), (SELECT id FROM cursor_at), 200);
  ASSERT jsonb_array_length(r->'rows') = 1 AND r->'rows'->0->'row'->>'title' = 'Watch', format('the rename: %s', r);
  UPDATE cursor_at SET xid = (r->>'horizon')::xid8;
END $$;
UPDATE public.chats SET deleted_at = now(), title = '' WHERE id = '00000000-0000-0000-0000-00000000c4a1';
DELETE FROM public.chat_messages WHERE chat_id = '00000000-0000-0000-0000-00000000c4a1';
DO $$
DECLARE r JSONB;
BEGIN
  r := public.chat_changes('00000000-0000-0000-0000-0000000000c1', (SELECT xid FROM cursor_at), (SELECT id FROM cursor_at), 200);
  ASSERT jsonb_array_length(r->'rows') = 1 AND (r->'rows'->0->'row'->>'deleted')::boolean, format('the delete: %s', r);
END $$;

-- The app's own roles can't read the feed.
DO $$
BEGIN
  ASSERT NOT has_function_privilege('authenticated', 'public.chat_changes(uuid, xid8, uuid, integer)', 'EXECUTE'), 'server only';
  ASSERT NOT has_function_privilege('anon', 'public.chat_changes(uuid, xid8, uuid, integer)', 'EXECUTE'), 'server only';
END $$;
DELETE FROM auth.users WHERE id IN ('00000000-0000-0000-0000-0000000000c1', '00000000-0000-0000-0000-0000000000c2');
