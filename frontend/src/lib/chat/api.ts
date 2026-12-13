// The Supabase function `chat` (docs/ai-chat.md): `sync` keeps this browser's copy, `ask` streams
// an answer as server-sent events.
import type { AskEvent, Chat, ChatMessage, ChatOp } from "./types";

const URL_ = `${process.env.NEXT_PUBLIC_SUPABASE_URL}/functions/v1/chat`;
const ANON = process.env.NEXT_PUBLIC_SUPABASE_ANON_KEY ?? "";

/** The chat can't be reached from the website: the function is too old, or it doesn't let this site in yet. */
export class ChatUnavailable extends Error {
  constructor() { super("Chat isn’t on the website yet."); this.name = "ChatUnavailable"; }
}

export class ChatError extends Error {
  status: number;
  code: string;
  retryAt: string | null;
  constructor(status: number, code: string, message: string, retryAt: string | null = null) {
    super(message);
    this.name = "ChatError";
    this.status = status;
    this.code = code;
    this.retryAt = retryAt;
  }
}

async function post(token: string, body: unknown, accept = "application/json"): Promise<Response> {
  let res: Response;
  try {
    res = await fetch(URL_, {
      method: "POST",
      headers: { Authorization: `Bearer ${token}`, apikey: ANON, "Content-Type": "application/json", Accept: accept },
      body: JSON.stringify(body),
    });
  } catch {
    // A browser can't tell a refused cross-site request from a lost connection; the device can.
    if (typeof navigator !== "undefined" && navigator.onLine === false) {
      throw new ChatError(0, "offline", "You’re offline. Asking needs the internet.");
    }
    throw new ChatUnavailable();
  }
  if (res.ok) return res;
  const err = await res.json().catch(() => ({})) as { error?: { code?: string; message?: string; retry_at?: string } };
  const code = err.error?.code ?? "";
  const message = err.error?.message ?? "";
  if (res.status === 404 || (res.status === 400 && /unknown action/i.test(message))) throw new ChatUnavailable();
  if (res.status === 401) throw new ChatError(401, "signin", "Sign in again to use the chat.");
  throw new ChatError(res.status, code || "failed", message || `The chat didn’t accept that (error ${res.status}).`, err.error?.retry_at ?? null);
}

export interface SyncPage { chats: Chat[]; messages: ChatMessage[]; cursor: string; more: boolean }

export async function syncPage(token: string, since: string | null, ops: ChatOp[]): Promise<SyncPage> {
  const res = await post(token, { action: "sync", since, ops });
  const data = await res.json() as Partial<SyncPage>;
  return {
    chats: Array.isArray(data.chats) ? data.chats : [],
    messages: Array.isArray(data.messages) ? data.messages : [],
    cursor: typeof data.cursor === "string" ? data.cursor : since ?? "",
    more: data.more === true,
  };
}

export async function chatCall(token: string, body: Record<string, unknown>) {
  return (await post(token, body)).json();
}

/**
 * Asks once. Streams status/text/reset to `onEvent` and returns the closing done/error event,
 * or null when the line dropped before it (ask again with the same id for the stored answer).
 */
export async function askOnce(
  token: string,
  body: { id: string; chat_id: string; text: string; note_id?: string; zone: string },
  onEvent: (e: AskEvent) => void,
  signal?: AbortSignal,
): Promise<AskEvent | null> {
  const res = await post(token, { action: "ask", pending: [], ...body }, "text/event-stream");
  if (!res.body) return null;
  const reader = res.body.getReader();
  const decoder = new TextDecoder();
  let buffer = "";
  const onAbort = () => { reader.cancel().catch(() => {}); };
  signal?.addEventListener("abort", onAbort);
  try {
    while (true) {
      const { value, done } = await reader.read();
      if (done) break;
      buffer += decoder.decode(value, { stream: true });
      let nl: number;
      while ((nl = buffer.indexOf("\n")) >= 0) {
        const line = buffer.slice(0, nl).replace(/\r$/, "");
        buffer = buffer.slice(nl + 1);
        if (!line.startsWith("data:")) continue; // blank lines and ": here" signs of life
        let event: AskEvent;
        try { event = JSON.parse(line.slice(5).trim()); } catch { continue; }
        if (event.type === "done" || event.type === "error") return event;
        onEvent(event);
      }
    }
  } catch {
    // The line dropped.
  } finally {
    signal?.removeEventListener("abort", onAbort);
  }
  return null;
}
