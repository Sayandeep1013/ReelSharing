"use client";

import { createClient } from "@/lib/supabase/client";
import { wipeChats } from "@/lib/chat/store";

/** Sign in with Google through Supabase, back to /auth/callback. */
export async function signInWithGoogle(): Promise<string | null> {
  const supabase = createClient();
  const { error } = await supabase.auth.signInWithOAuth({
    provider: "google",
    options: { redirectTo: `${window.location.origin}/auth/callback` },
  });
  return error ? error.message : null;
}

/** Signs out and wipes this browser's copy of the chats, so the next person never sees them. */
export async function signOut() {
  await wipeChats().catch(() => {});
  await createClient().auth.signOut().catch(() => {});
  window.location.href = "/";
}
