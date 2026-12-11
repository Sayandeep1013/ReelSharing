-- ============================================================
-- 2026-12-11 · Bring your own AI key (docs/byok.md)
-- Additive and idempotent: safe to run more than once, drops no data.
-- Needs the supabase_vault extension (installed on every Supabase project).
-- ============================================================

-- ------------------------------------------------------------
-- 1. Per-user keys. The secret itself lives in vault.secrets;
--    this table only holds what a client may see.
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.user_ai_keys (
  user_id UUID NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  provider TEXT NOT NULL,
  secret_id UUID NOT NULL,
  last4 TEXT NOT NULL DEFAULT '',
  status TEXT NOT NULL DEFAULT 'ok',
  last_error TEXT,
  verified_at TIMESTAMPTZ,
  created_at TIMESTAMPTZ DEFAULT now(),
  updated_at TIMESTAMPTZ DEFAULT now(),
  PRIMARY KEY (user_id, provider)
);

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'user_ai_keys_provider_check') THEN
    ALTER TABLE public.user_ai_keys ADD CONSTRAINT user_ai_keys_provider_check
      CHECK (provider IN ('groq', 'groq_vision', 'jina', 'tavily'));
  END IF;
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'user_ai_keys_status_check') THEN
    ALTER TABLE public.user_ai_keys ADD CONSTRAINT user_ai_keys_status_check
      CHECK (status IN ('ok', 'invalid', 'limited'));
  END IF;
END $$;

-- RLS on, no policies: only the backend (service_role) reads or writes.
ALTER TABLE public.user_ai_keys ENABLE ROW LEVEL SECURITY;

DROP TRIGGER IF EXISTS user_ai_keys_updated_at ON public.user_ai_keys;
CREATE TRIGGER user_ai_keys_updated_at
  BEFORE UPDATE ON public.user_ai_keys
  FOR EACH ROW EXECUTE FUNCTION public.update_updated_at();

-- ------------------------------------------------------------
-- 2. Free allowance on the app's keys
-- ------------------------------------------------------------
CREATE TABLE IF NOT EXISTS public.user_ai_usage (
  user_id UUID PRIMARY KEY REFERENCES auth.users(id) ON DELETE CASCADE,
  free_reels_used INTEGER NOT NULL DEFAULT 0,
  updated_at TIMESTAMPTZ DEFAULT now()
);
ALTER TABLE public.user_ai_usage ENABLE ROW LEVEL SECURITY;

ALTER TABLE public.notes
  ADD COLUMN IF NOT EXISTS ai_keys TEXT,      -- own | free: whose keys processed this note
  ADD COLUMN IF NOT EXISTS error_code TEXT;   -- needs_ai_key | ai_key_rejected | ai_key_limited

DO $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM pg_constraint WHERE conname = 'notes_ai_keys_check') THEN
    ALTER TABLE public.notes ADD CONSTRAINT notes_ai_keys_check
      CHECK (ai_keys IS NULL OR ai_keys IN ('own', 'free'));
  END IF;
END $$;

-- ------------------------------------------------------------
-- 3. Vault access, backend only
-- ------------------------------------------------------------
CREATE OR REPLACE FUNCTION public.set_user_ai_key(p_user_id UUID, p_provider TEXT, p_secret TEXT, p_last4 TEXT)
RETURNS VOID
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_secret_id UUID;
BEGIN
  SELECT k.secret_id INTO v_secret_id
  FROM public.user_ai_keys k WHERE k.user_id = p_user_id AND k.provider = p_provider;

  IF v_secret_id IS NOT NULL AND EXISTS (SELECT 1 FROM vault.secrets s WHERE s.id = v_secret_id) THEN
    PERFORM vault.update_secret(v_secret_id, p_secret);
  ELSE
    v_secret_id := vault.create_secret(
      p_secret,
      'reelsharing_ai_key:' || p_user_id || ':' || p_provider || ':' || gen_random_uuid(),
      'ReelSharing user AI key');
  END IF;

  INSERT INTO public.user_ai_keys (user_id, provider, secret_id, last4, status, last_error, verified_at)
  VALUES (p_user_id, p_provider, v_secret_id, p_last4, 'ok', NULL, now())
  ON CONFLICT (user_id, provider) DO UPDATE
    SET secret_id = EXCLUDED.secret_id, last4 = EXCLUDED.last4,
        status = 'ok', last_error = NULL, verified_at = now();
END;
$$;

CREATE OR REPLACE FUNCTION public.get_user_ai_keys(p_user_id UUID)
RETURNS TABLE(provider TEXT, secret TEXT, status TEXT)
LANGUAGE sql
STABLE
SECURITY DEFINER
SET search_path = public
AS $$
  SELECT k.provider, d.decrypted_secret, k.status
  FROM public.user_ai_keys k
  JOIN vault.decrypted_secrets d ON d.id = k.secret_id
  WHERE k.user_id = p_user_id;
$$;

CREATE OR REPLACE FUNCTION public.delete_user_ai_key(p_user_id UUID, p_provider TEXT)
RETURNS VOID
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_secret_id UUID;
BEGIN
  DELETE FROM public.user_ai_keys k
  WHERE k.user_id = p_user_id AND k.provider = p_provider
  RETURNING k.secret_id INTO v_secret_id;
  IF v_secret_id IS NOT NULL THEN
    DELETE FROM vault.secrets s WHERE s.id = v_secret_id;
  END IF;
END;
$$;

-- A user deleting their account must not leave secrets behind in the vault.
CREATE OR REPLACE FUNCTION public.forget_user_ai_key_secret()
RETURNS TRIGGER
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
BEGIN
  DELETE FROM vault.secrets s WHERE s.id = OLD.secret_id;
  RETURN OLD;
END;
$$;
DROP TRIGGER IF EXISTS user_ai_keys_forget_secret ON public.user_ai_keys;
CREATE TRIGGER user_ai_keys_forget_secret
  AFTER DELETE ON public.user_ai_keys
  FOR EACH ROW EXECUTE FUNCTION public.forget_user_ai_key_secret();

-- ------------------------------------------------------------
-- 4. Claim one free reel for a note, atomically. A note that was already
--    free stays free (retries never use a second reel).
-- ------------------------------------------------------------
CREATE OR REPLACE FUNCTION public.claim_free_reel(p_user_id UUID, p_note_id UUID, p_limit INTEGER)
RETURNS BOOLEAN
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public
AS $$
DECLARE
  v_marked TEXT;
  v_used INTEGER;
BEGIN
  SELECT n.ai_keys INTO v_marked FROM public.notes n
  WHERE n.id = p_note_id AND n.user_id = p_user_id FOR UPDATE;
  IF NOT FOUND THEN
    RETURN FALSE;
  END IF;
  IF v_marked = 'free' THEN
    RETURN TRUE;
  END IF;

  INSERT INTO public.user_ai_usage (user_id) VALUES (p_user_id) ON CONFLICT (user_id) DO NOTHING;
  UPDATE public.user_ai_usage u
    SET free_reels_used = u.free_reels_used + 1, updated_at = now()
  WHERE u.user_id = p_user_id AND u.free_reels_used < p_limit
  RETURNING u.free_reels_used INTO v_used;
  IF v_used IS NULL THEN
    RETURN FALSE;
  END IF;

  UPDATE public.notes SET ai_keys = 'free' WHERE id = p_note_id;
  RETURN TRUE;
END;
$$;

REVOKE EXECUTE ON FUNCTION public.set_user_ai_key(uuid, text, text, text) FROM PUBLIC, anon, authenticated;
REVOKE EXECUTE ON FUNCTION public.get_user_ai_keys(uuid) FROM PUBLIC, anon, authenticated;
REVOKE EXECUTE ON FUNCTION public.delete_user_ai_key(uuid, text) FROM PUBLIC, anon, authenticated;
REVOKE EXECUTE ON FUNCTION public.claim_free_reel(uuid, uuid, integer) FROM PUBLIC, anon, authenticated;
REVOKE EXECUTE ON FUNCTION public.forget_user_ai_key_secret() FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.set_user_ai_key(uuid, text, text, text) TO service_role;
GRANT EXECUTE ON FUNCTION public.get_user_ai_keys(uuid) TO service_role;
GRANT EXECUTE ON FUNCTION public.delete_user_ai_key(uuid, text) TO service_role;
GRANT EXECUTE ON FUNCTION public.claim_free_reel(uuid, uuid, integer) TO service_role;
