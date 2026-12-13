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
