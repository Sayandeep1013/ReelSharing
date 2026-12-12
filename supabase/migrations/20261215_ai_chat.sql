-- ============================================================
-- 2026-12-15 · AI chat: chats, what it knows about you, settings,
-- spend limits and meaning search (docs/ai-chat.md)
-- Additive and idempotent: safe to run more than once, drops no data.
-- Run after 20261214_reel_facts.sql.
-- ============================================================

-- ------------------------------------------------------------
-- 1. More AI providers. The only rule this migration changes: the
--    old list stays allowed, five are added (they power chat only).
-- ------------------------------------------------------------
ALTER TABLE public.user_ai_keys DROP CONSTRAINT IF EXISTS user_ai_keys_provider_check;
ALTER TABLE public.user_ai_keys ADD CONSTRAINT user_ai_keys_provider_check
  CHECK (provider IN ('groq', 'groq_vision', 'jina', 'tavily',
                      'gemini', 'openrouter', 'anthropic', 'openai', 'mistral'));

-- ------------------------------------------------------------
-- 2. Chats. The phone makes the id of a question, so sending it
--    twice never asks twice.
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.chats (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id UUID NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  title TEXT NOT NULL DEFAULT '' CHECK (char_length(title) <= 120),
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_chats_user ON public.chats(user_id, updated_at DESC);
ALTER TABLE public.chats ENABLE ROW LEVEL SECURITY;

CREATE TABLE IF NOT EXISTS public.chat_messages (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  chat_id UUID NOT NULL REFERENCES public.chats(id) ON DELETE CASCADE,
  user_id UUID NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  role TEXT NOT NULL CHECK (role IN ('user', 'assistant')),
  reply_to UUID REFERENCES public.chat_messages(id) ON DELETE CASCADE,
  text TEXT NOT NULL CHECK (char_length(text) <= 20000),
  data JSONB NOT NULL DEFAULT '{}'::jsonb,   -- saves shown, actions, model, coverage
  created_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS idx_chat_messages_chat ON public.chat_messages(chat_id, created_at);
CREATE INDEX IF NOT EXISTS idx_chat_messages_user ON public.chat_messages(user_id, created_at DESC);
CREATE UNIQUE INDEX IF NOT EXISTS uq_chat_messages_reply ON public.chat_messages(reply_to) WHERE reply_to IS NOT NULL;
ALTER TABLE public.chat_messages ENABLE ROW LEVEL SECURITY;

-- ------------------------------------------------------------
-- 3. Facts about the user: from what they type, never from a reel.
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.memory_items (
  id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
  user_id UUID NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  text TEXT NOT NULL CHECK (char_length(btrim(text)) BETWEEN 1 AND 200),
  source TEXT NOT NULL DEFAULT 'user' CHECK (source IN ('user', 'chat')),
  expires_on DATE,
  created_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
CREATE UNIQUE INDEX IF NOT EXISTS uq_memory_items_text ON public.memory_items(user_id, lower(btrim(text)));
ALTER TABLE public.memory_items ENABLE ROW LEVEL SECURITY;
DROP TRIGGER IF EXISTS memory_items_updated_at ON public.memory_items;
CREATE TRIGGER memory_items_updated_at
  BEFORE UPDATE ON public.memory_items
  FOR EACH ROW EXECUTE FUNCTION public.update_updated_at();

-- ------------------------------------------------------------
-- 4. Chat settings: order, monthly limits, model per purpose.
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.ai_settings (
  user_id UUID PRIMARY KEY REFERENCES auth.users(id) ON DELETE CASCADE,
  settings JSONB NOT NULL DEFAULT '{}'::jsonb,
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now()
);
ALTER TABLE public.ai_settings ENABLE ROW LEVEL SECURITY;

-- A model that is limited or down is left alone until this time.
CREATE TABLE IF NOT EXISTS public.ai_rests (
  user_id UUID NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  route TEXT NOT NULL,
  until TIMESTAMPTZ NOT NULL,
  reason TEXT,
  PRIMARY KEY (user_id, route)
);
ALTER TABLE public.ai_rests ENABLE ROW LEVEL SECURITY;

-- A key that was just added or replaced is tried right away.
CREATE OR REPLACE FUNCTION public.wake_ai_models()
RETURNS TRIGGER
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
BEGIN
  DELETE FROM public.ai_rests WHERE user_id = NEW.user_id AND starts_with(route, NEW.provider);
  RETURN NULL;
END;
$$;
DROP TRIGGER IF EXISTS user_ai_keys_wake ON public.user_ai_keys;
CREATE TRIGGER user_ai_keys_wake
  AFTER INSERT OR UPDATE OF verified_at ON public.user_ai_keys
  FOR EACH ROW EXECUTE FUNCTION public.wake_ai_models();

-- ------------------------------------------------------------
-- 5. Spend on paid keys, per provider and month, in US dollars.
--    The most a call could cost is reserved before it is made, in one
--    statement on one row, so questions asked at once can't pass the limit.
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.ai_spend (
  user_id UUID NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  provider TEXT NOT NULL,
  month DATE NOT NULL,
  spent NUMERIC(12, 6) NOT NULL DEFAULT 0 CHECK (spent >= 0),
  reserved NUMERIC(12, 6) NOT NULL DEFAULT 0 CHECK (reserved >= 0),
  tokens_in BIGINT NOT NULL DEFAULT 0,
  tokens_out BIGINT NOT NULL DEFAULT 0,
  updated_at TIMESTAMPTZ NOT NULL DEFAULT now(),
  PRIMARY KEY (user_id, provider, month)
);
ALTER TABLE public.ai_spend ENABLE ROW LEVEL SECURITY;

-- Returns the month it was reserved in, or NULL when the limit would be passed.
CREATE OR REPLACE FUNCTION public.reserve_ai_spend(p_user_id UUID, p_provider TEXT, p_amount NUMERIC, p_limit NUMERIC)
RETURNS DATE
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_month DATE := date_trunc('month', now() AT TIME ZONE 'UTC')::DATE;
BEGIN
  IF p_amount IS NULL OR p_amount < 0 OR p_limit IS NULL THEN
    RETURN NULL;
  END IF;
  INSERT INTO public.ai_spend (user_id, provider, month) VALUES (p_user_id, p_provider, v_month)
  ON CONFLICT DO NOTHING;
  -- A call that never reported back (the function was stopped) counts as spent: never too little.
  UPDATE public.ai_spend SET spent = spent + reserved, reserved = 0
  WHERE user_id = p_user_id AND provider = p_provider AND month = v_month
    AND reserved > 0 AND updated_at < now() - interval '10 minutes';
  UPDATE public.ai_spend SET reserved = reserved + p_amount, updated_at = now()
  WHERE user_id = p_user_id AND provider = p_provider AND month = v_month
    AND spent + reserved + p_amount <= p_limit;
  IF FOUND THEN
    RETURN v_month;
  END IF;
  RETURN NULL;
END;
$$;

CREATE OR REPLACE FUNCTION public.settle_ai_spend(
  p_user_id UUID, p_provider TEXT, p_month DATE, p_reserved NUMERIC, p_actual NUMERIC,
  p_tokens_in BIGINT, p_tokens_out BIGINT
)
RETURNS VOID
LANGUAGE sql
SECURITY DEFINER
SET search_path = public
AS $$
  UPDATE public.ai_spend
  SET reserved = greatest(0, reserved - p_reserved), spent = spent + greatest(0, p_actual),
      tokens_in = tokens_in + greatest(0, p_tokens_in), tokens_out = tokens_out + greatest(0, p_tokens_out),
      updated_at = now()
  WHERE user_id = p_user_id AND provider = p_provider AND month = p_month;
$$;

-- ------------------------------------------------------------
-- 6. Search by meaning without a key: one small vector per save,
--    made by Supabase's built-in model. Jina's vectors stay in
--    note_embeddings; the two are never compared with each other.
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.note_vectors (
  note_id UUID PRIMARY KEY REFERENCES public.notes(id) ON DELETE CASCADE,
  user_id UUID NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  facts_version INTEGER NOT NULL DEFAULT 0,   -- what the text was made from
  embedding vector(384) NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_note_vectors_user ON public.note_vectors(user_id);
ALTER TABLE public.note_vectors ENABLE ROW LEVEL SECURITY;

-- Saves with no vector yet, or one made before the save was read for facts.
CREATE OR REPLACE FUNCTION public.saves_to_embed(p_user_id UUID, p_limit INTEGER DEFAULT 6)
RETURNS TABLE(note_id UUID, facts_version INTEGER, content TEXT)
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = public
AS $$
  SELECT n.id, coalesce(n.facts_version, 0),
    left(concat_ws('. ', n.title,
      (SELECT string_agg(t.name, ', ') FROM public.note_topics nt JOIN public.topics t ON t.id = nt.topic_id
       WHERE nt.note_id = n.id),
      n.summary,
      (SELECT string_agg(f.name, ', ' ORDER BY f.position) FROM public.note_facts f WHERE f.note_id = n.id)), 1600)
  FROM public.notes n
  LEFT JOIN public.note_vectors v ON v.note_id = n.id
  WHERE n.user_id = p_user_id AND n.status = 'done'
    AND (v.note_id IS NULL OR v.facts_version <> coalesce(n.facts_version, 0))
  ORDER BY n.created_at DESC
  LIMIT greatest(1, least(p_limit, 50));
$$;

CREATE OR REPLACE FUNCTION public.search_saves_by_meaning(p_user_id UUID, p_embedding vector(384), p_limit INTEGER DEFAULT 8)
RETURNS TABLE(note_id UUID, similarity DOUBLE PRECISION)
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = public, extensions  -- pgvector lives in one or the other
AS $$
  SELECT v.note_id, 1 - (v.embedding <=> p_embedding)
  FROM public.note_vectors v JOIN public.notes n ON n.id = v.note_id AND n.status = 'done'
  WHERE v.user_id = p_user_id
  ORDER BY v.embedding <=> p_embedding
  LIMIT greatest(1, least(p_limit, 50));
$$;

-- The same over Jina's vectors, which cover every part of a save: its best part counts.
CREATE OR REPLACE FUNCTION public.search_saves_by_jina(p_user_id UUID, p_embedding vector(1024), p_limit INTEGER DEFAULT 8)
RETURNS TABLE(note_id UUID, similarity DOUBLE PRECISION)
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = public, extensions  -- pgvector lives in one or the other
AS $$
  SELECT e.note_id, max(1 - (e.embedding <=> p_embedding)) AS similarity
  FROM public.note_embeddings e JOIN public.notes n ON n.id = e.note_id AND n.status = 'done'
  WHERE n.user_id = p_user_id AND e.embedding IS NOT NULL
  GROUP BY e.note_id
  ORDER BY similarity DESC
  LIMIT greatest(1, least(p_limit, 50));
$$;

-- ------------------------------------------------------------
-- 7. Server only.
-- ------------------------------------------------------------
REVOKE EXECUTE ON FUNCTION public.wake_ai_models() FROM PUBLIC, anon, authenticated;
REVOKE EXECUTE ON FUNCTION public.reserve_ai_spend(uuid, text, numeric, numeric) FROM PUBLIC, anon, authenticated;
REVOKE EXECUTE ON FUNCTION public.settle_ai_spend(uuid, text, date, numeric, numeric, bigint, bigint) FROM PUBLIC, anon, authenticated;
REVOKE EXECUTE ON FUNCTION public.saves_to_embed(uuid, integer) FROM PUBLIC, anon, authenticated;
REVOKE EXECUTE ON FUNCTION public.search_saves_by_meaning(uuid, vector, integer) FROM PUBLIC, anon, authenticated;
REVOKE EXECUTE ON FUNCTION public.search_saves_by_jina(uuid, vector, integer) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.reserve_ai_spend(uuid, text, numeric, numeric) TO service_role;
GRANT EXECUTE ON FUNCTION public.settle_ai_spend(uuid, text, date, numeric, numeric, bigint, bigint) TO service_role;
GRANT EXECUTE ON FUNCTION public.saves_to_embed(uuid, integer) TO service_role;
GRANT EXECUTE ON FUNCTION public.search_saves_by_meaning(uuid, vector, integer) TO service_role;
GRANT EXECUTE ON FUNCTION public.search_saves_by_jina(uuid, vector, integer) TO service_role;
