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

// ── Models picked for the user's own keys (docs/model-picking.md) ─────────────

export type ModelProvider = "groq" | "gemini" | "openrouter" | "anthropic" | "openai" | "mistral";
export const MODEL_PROVIDERS: ModelProvider[] = ["groq", "gemini", "openrouter", "anthropic", "openai", "mistral"];
export const PROVIDER_NAMES: Record<ModelProvider, string> = {
  groq: "Groq", gemini: "Gemini", openrouter: "OpenRouter", anthropic: "Claude", openai: "OpenAI", mistral: "Mistral",
};

export function isModelProvider(p: string): p is ModelProvider {
  return (MODEL_PROVIDERS as string[]).includes(p);
}

/** US dollars per million tokens, in and out. */
export interface ModelPrice { in: number; out: number }

/** One model a key can reach, from the `models` action. */
export interface CatalogModel {
  id: string;
  name: string;
  free: boolean;
  price: ModelPrice | null;
  context: number | null;
  chat: boolean; // can be picked for chat (it can call tools)
  text: boolean; // can write a reel's summary
  vision: boolean; // can read frames
  why: string | null; // set when it can't be picked at all
}

/** A stored pick. Name and price are filled in by the server. */
export interface ModelPick { model: string; name: string; price?: ModelPrice }
export interface SavePick extends ModelPick { provider: ModelProvider }
export type SaveKind = "text" | "vision";

export interface ModelSettings {
  order: string[];
  off: string[];
  limits: Record<string, number>; // provider -> dollars a month
  purposes: Record<string, string>;
  only_chosen: boolean;
  models: Record<string, ModelPick[]>; // chat group id -> picks, first tried first
  saving: Record<SaveKind, SavePick[]>;
}

export interface ChatGroupView {
  id: string;
  name: string;
  provider: string;
  paid: boolean;
  model: string;
  needs_pick?: boolean;
  key: "missing" | "invalid" | "ok";
  resting_until: string | null;
}

export interface ModelSettingsView {
  settings: ModelSettings;
  spent: Record<string, number>;
  max_limit: number;
  max_picks: number;
  max_save_picks: number;
  models: ChatGroupView[];
  dropped?: string[];
}

function asView(data: Partial<ModelSettingsView>): ModelSettingsView {
  const s = (data.settings ?? {}) as Partial<ModelSettings>;
  const saving = (s.saving ?? {}) as Partial<ModelSettings["saving"]>;
  return {
    settings: {
      order: Array.isArray(s.order) ? s.order : [],
      off: Array.isArray(s.off) ? s.off : [],
      limits: s.limits && typeof s.limits === "object" ? s.limits : {},
      purposes: s.purposes && typeof s.purposes === "object" ? s.purposes : {},
      only_chosen: s.only_chosen === true,
      models: s.models && typeof s.models === "object" ? s.models : {},
      saving: { text: Array.isArray(saving.text) ? saving.text : [], vision: Array.isArray(saving.vision) ? saving.vision : [] },
    },
    spent: data.spent && typeof data.spent === "object" ? data.spent : {},
    max_limit: typeof data.max_limit === "number" ? data.max_limit : 100,
    max_picks: typeof data.max_picks === "number" ? data.max_picks : 3,
    max_save_picks: typeof data.max_save_picks === "number" ? data.max_save_picks : 5,
    models: Array.isArray(data.models) ? data.models : [],
    ...(Array.isArray(data.dropped) ? { dropped: data.dropped.filter((d): d is string => typeof d === "string") } : {}),
  };
}

export async function fetchModelSettings(token: string): Promise<ModelSettingsView> {
  return asView(await chatCall(token, { action: "settings" }) as Partial<ModelSettingsView>);
}

/**
 * Saves the whole settings object (order, limits and the rest come back unchanged). Picks need
 * only `model` (and `provider` for saving): the server checks them against the key's list, fills
 * in name and price, and explains any it refused in `dropped`.
 */
export async function saveModelSettings(token: string, settings: ModelSettings): Promise<ModelSettingsView> {
  const models = Object.fromEntries(Object.entries(settings.models).map(([id, picks]) => [id, picks.map((p) => ({ model: p.model }))]));
  const saving = {
    text: settings.saving.text.map((p) => ({ provider: p.provider, model: p.model })),
    vision: settings.saving.vision.map((p) => ({ provider: p.provider, model: p.model })),
  };
  return asView(await chatCall(token, { action: "settings_save", settings: { ...settings, models, saving } }) as Partial<ModelSettingsView>);
}

/** The models the user's key for `provider` can use. ChatError codes: no_key, key, failed. */
export async function fetchModels(token: string, provider: ModelProvider): Promise<CatalogModel[]> {
  const data = await chatCall(token, { action: "models", provider }) as { models?: unknown };
  return Array.isArray(data.models) ? data.models as CatalogModel[] : [];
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
