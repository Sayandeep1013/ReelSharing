"use client";

import { useEffect, useMemo, useState } from "react";
import { createClient } from "@/lib/supabase/client";

/**
 * The Supabase access token, kept current.
 * Reading it once with getSession() (as before) went stale after ~1 hour,
 * so a tab left open started failing every API call with 401.
 */
export function useAccessToken() {
  const supabase = useMemo(() => createClient(), []);
  const [token, setToken] = useState("");

  useEffect(() => {
    supabase.auth.getSession().then(({ data: { session } }) => {
      if (session?.access_token) setToken(session.access_token);
    });
    const { data: { subscription } } = supabase.auth.onAuthStateChange((_event, session) => {
      setToken(session?.access_token ?? "");
    });
    return () => subscription.unsubscribe();
  }, [supabase]);

  return { token, supabase };
}
