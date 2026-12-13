-- Migration 20261217_model_picks.sql: keys saved before picking existed keep their models.
\set ON_ERROR_STOP on
BEGIN;
INSERT INTO auth.users (id) VALUES
  ('00000000-0000-0000-0000-0000000000c1'), ('00000000-0000-0000-0000-0000000000c2'), ('00000000-0000-0000-0000-0000000000c3');
SELECT public.set_user_ai_key('00000000-0000-0000-0000-0000000000c1', 'groq', 'gsk-fixture', 'ture');
SELECT public.set_user_ai_key('00000000-0000-0000-0000-0000000000c1', 'openrouter', 'sk-or-fixture', 'ture');
SELECT public.set_user_ai_key('00000000-0000-0000-0000-0000000000c2', 'anthropic', 'sk-ant-fixture', 'ture');
INSERT INTO public.ai_settings (user_id, settings) VALUES
  ('00000000-0000-0000-0000-0000000000c2', '{"order":["anthropic"],"limits":{"anthropic":2},"models":{"anthropic":[{"model":"claude-picked","name":"Picked"}]}}');

\i supabase/migrations/20261217_model_picks.sql
\i supabase/migrations/20261217_model_picks.sql

DO $$
DECLARE
  one JSONB := (SELECT settings FROM public.ai_settings WHERE user_id = '00000000-0000-0000-0000-0000000000c1');
  two JSONB := (SELECT settings FROM public.ai_settings WHERE user_id = '00000000-0000-0000-0000-0000000000c2');
BEGIN
  ASSERT one -> 'models' ? 'groq' AND one -> 'models' ? 'openrouter_free' AND one -> 'models' ? 'openrouter', 'a key per group it served';
  ASSERT NOT (one -> 'models' ? 'anthropic'), 'no key, no picks';
  ASSERT one #>> '{models,groq,0,model}' = 'openai/gpt-oss-120b', 'today''s model first';
  ASSERT one #>> '{models,openrouter,0,price,in}' = '0.1', 'paid picks carry their price';
  ASSERT one #>> '{saving,text,0,model}' = 'openai/gpt-oss-120b' AND one #>> '{saving,vision,0,model}' = 'qwen/qwen3.8-27b', 'saving as today';
  ASSERT two #>> '{models,anthropic,0,model}' = 'claude-picked', 'a pick already made stays';
  ASSERT two #>> '{limits,anthropic}' = '2' AND two #>> '{order,0}' = 'anthropic', 'other settings stay';
  ASSERT jsonb_array_length(two #> '{saving,text}') = 0, 'no Groq key: nothing to save with yet';
  ASSERT NOT EXISTS (SELECT 1 FROM public.ai_settings WHERE user_id = '00000000-0000-0000-0000-0000000000c3'), 'no keys, no row';
END $$;
ROLLBACK;
