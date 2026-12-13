// The "chat" function on Supabase (docs/ai-chat.md). Supabase checks the login before this runs;
// getUser then says whose it is.
import { createClient } from "@supabase/supabase-js";
import { anthropic } from "./anthropic.ts";
import { openaiCompatible } from "./openai.ts";
import { handle } from "./handler.ts";
import type { Embed } from "./search.ts";
import { Store } from "./store.ts";
import { withCors } from "./cors.ts";

// Supabase's runtime provides these.
declare const EdgeRuntime: { waitUntil(work: Promise<unknown>): void } | undefined;
declare const Supabase: {
  ai: { Session: new (model: string) => { run(text: string, options: { mean_pool: boolean; normalize: boolean }): Promise<number[]> } };
} | undefined;

const admin = createClient(Deno.env.get("SUPABASE_URL")!, Deno.env.get("SUPABASE_SERVICE_ROLE_KEY")!, {
  auth: { persistSession: false, autoRefreshToken: false },
});
const session = typeof Supabase === "undefined" ? null : new Supabase.ai.Session("gte-small");
const embed: Embed | null = session ? async (text) => Array.from(await session.run(text, { mean_pool: true, normalize: true })) : null;

Deno.serve(async (request) => withCors(request, await serve(request)));

async function serve(request: Request): Promise<Response> {
  if (request.method === "OPTIONS") return new Response(null, { status: 204 });
  if (request.method !== "POST") return Response.json({ error: { code: "bad", message: "POST only" } }, { status: 405 });
  try {
    const token = request.headers.get("Authorization")?.replace(/^Bearer\s+/i, "") ?? "";
    const { data, error } = await admin.auth.getUser(token);
    if (error || !data.user) return Response.json({ error: { code: "signin", message: "Sign in again." } }, { status: 401 });
    const body = await request.json().catch(() => null);
    if (!body || typeof body !== "object") return Response.json({ error: { code: "bad", message: "Send JSON" } }, { status: 400 });
    return await handle(body, {
      store: new Store(admin, data.user.id),
      model: (r) => (r.provider === "anthropic" ? anthropic(r) : openaiCompatible(r)),
      embed,
      fetcher: fetch,
      background: (work) => (typeof EdgeRuntime === "undefined" ? void work : EdgeRuntime.waitUntil(work)),
    });
  } catch (e) {
    console.error("chat: request failed", e);
    return Response.json({ error: { code: "failed", message: "Something went wrong. Try again." } }, { status: 500 });
  }
}
