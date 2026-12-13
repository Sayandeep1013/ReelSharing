// The models a key can use, what each can do and what it costs (docs/model-picking.md).
// Each provider's own list says which models the key reaches. Prices, and abilities a provider
// doesn't list, come from OpenRouter's public catalog, matched by name.
import { FREE_PROVIDERS, type Provider, PROVIDER_NAMES } from "./models.ts";

export interface CatalogModel {
  id: string;
  name: string;
  free: boolean;
  price: { in: number; out: number } | null; // dollars per million tokens; null: not listed
  context: number | null;
  chat: boolean; // can call the chat's tools
  text: boolean; // can read a whole reel and write its note
  vision: boolean; // can look at video frames
  why: string | null; // why it can't be picked at all
}

export class CatalogError extends Error {
  code: "key" | "failed";
  constructor(code: "key" | "failed", message: string) {
    super(message);
    this.code = code;
  }
}

type Fetch = typeof fetch;
const TIMEOUT_MS = 12_000;
/** A reel's transcript, frames and instructions fit in this. */
export const MIN_CONTEXT = 32_000;
export const NO_PRICE = "Its price isn't listed, so a monthly limit can't be kept";

// ---- OpenRouter's public catalog, shared by every key and kept for an hour ----

interface OrModel {
  id: string;
  name?: string;
  context_length?: number;
  pricing?: { prompt?: string; completion?: string };
  architecture?: { input_modalities?: string[]; output_modalities?: string[] };
  supported_parameters?: string[];
}

const HOUR = 3_600_000;
let shared: { at: number; byKey: Map<string, OrModel> } | null = null;

/** "anthropic", "claude-haiku-5-5-20261001" and "anthropic/claude-haiku-5.5" meet at one key. */
export function matchKey(vendor: string, id: string): string {
  const tail = id.toLowerCase().split("/").pop()!.replace(/\./g, "-")
    .replace(/-(\d{8}|\d{4}-\d{2}-\d{2}|latest)$/, "");
  return `${vendor.toLowerCase()}/${tail}`;
}

async function getJson(fetcher: Fetch, url: string, headers: Record<string, string>, provider: Provider): Promise<unknown> {
  let response: Response;
  try {
    response = await fetcher(url, { headers, signal: AbortSignal.timeout(TIMEOUT_MS) });
  } catch {
    throw new CatalogError("failed", `Couldn't reach ${PROVIDER_NAMES[provider]}. Try again in a minute.`);
  }
  if (response.status === 401 || response.status === 403) {
    await response.body?.cancel();
    throw new CatalogError("key", `${PROVIDER_NAMES[provider]} didn't accept the key. Check it in AI keys.`);
  }
  if (!response.ok) {
    await response.body?.cancel();
    throw new CatalogError("failed", `Couldn't get ${PROVIDER_NAMES[provider]}'s list of models (HTTP ${response.status}). Try again in a minute.`);
  }
  return await response.json();
}

async function catalog(fetcher: Fetch, now: number): Promise<Map<string, OrModel>> {
  if (shared && now - shared.at < HOUR) return shared.byKey;
  try {
    const body = await getJson(fetcher, "https://openrouter.ai/api/v1/models", {}, "openrouter") as { data?: OrModel[] };
    const byKey = new Map<string, OrModel>();
    for (const m of body.data ?? []) {
      if (typeof m?.id !== "string" || m.id.includes(":")) continue; // ":free" copies carry no price
      const [vendor] = m.id.split("/");
      byKey.set(matchKey(vendor, m.id), m);
    }
    shared = { at: now, byKey };
  } catch (e) {
    console.warn("catalog: OpenRouter's public list failed", String(e).slice(0, 120));
    if (!shared) return new Map(); // prices unknown for now: paid models can't be picked
  }
  return shared!.byKey;
}

/** For tests. */
export function forgetCatalog() {
  shared = null;
}

function perMillion(value: unknown): number | null {
  const n = Number(value);
  return typeof value === "string" && value.trim() !== "" && Number.isFinite(n) && n >= 0 ? Math.round(n * 1e6 * 1e4) / 1e4 : null;
}

function priceOf(m: OrModel | undefined): CatalogModel["price"] {
  const input = perMillion(m?.pricing?.prompt);
  const output = perMillion(m?.pricing?.completion);
  return input === null || output === null ? null : { in: input, out: output };
}

function finish(m: Omit<CatalogModel, "why">): CatalogModel {
  return { ...m, why: !m.free && !m.price ? NO_PRICE : null };
}

// ---- each provider's list ----

function fromOpenRouter(m: OrModel): CatalogModel | null {
  if (typeof m?.id !== "string" || !(m.architecture?.output_modalities ?? ["text"]).includes("text")) return null;
  const price = priceOf(m);
  const context = typeof m.context_length === "number" ? m.context_length : null;
  return finish({
    id: m.id, name: m.name || m.id,
    free: m.id.endsWith(":free") || (price !== null && price.in === 0 && price.out === 0),
    price, context,
    chat: (m.supported_parameters ?? []).includes("tools"),
    text: (context ?? 0) >= MIN_CONTEXT,
    vision: (m.architecture?.input_modalities ?? []).includes("image"),
  });
}

async function openrouter(key: string, fetcher: Fetch): Promise<CatalogModel[]> {
  const auth = { Authorization: `Bearer ${key}` };
  // The key's own list follows its account's privacy and provider settings.
  let body: { data?: OrModel[] };
  try {
    body = await getJson(fetcher, "https://openrouter.ai/api/v1/models/user", auth, "openrouter") as typeof body;
  } catch (e) {
    if (e instanceof CatalogError && e.code === "key") {
      await getJson(fetcher, "https://openrouter.ai/api/v1/key", auth, "openrouter"); // a key that works but can't list
      body = await getJson(fetcher, "https://openrouter.ai/api/v1/models", {}, "openrouter") as typeof body;
    } else throw e;
  }
  return (body.data ?? []).map(fromOpenRouter).filter((m): m is CatalogModel => m !== null);
}

const NOT_CHAT = /(audio|realtime|tts|transcribe|whisper|search|image|dall-e|embed|moderation|instruct|codex|computer|davinci|babbage)/i;

async function openai(key: string, fetcher: Fetch, now: number): Promise<CatalogModel[]> {
  const body = await getJson(fetcher, "https://api.openai.com/v1/models", { Authorization: `Bearer ${key}` }, "openai") as { data?: { id: string }[] };
  const known = await catalog(fetcher, now);
  return (body.data ?? []).filter((m) => typeof m?.id === "string" && /^(gpt-|o\d|chatgpt)/i.test(m.id) && !NOT_CHAT.test(m.id))
    .map((m) => {
      const or = known.get(matchKey("openai", m.id));
      const context = or?.context_length ?? null;
      return finish({
        id: m.id, name: or?.name?.replace(/^OpenAI:\s*/, "") || m.id, free: false, price: priceOf(or), context,
        chat: or ? (or.supported_parameters ?? []).includes("tools") : true,
        text: context === null || context >= MIN_CONTEXT,
        vision: (or?.architecture?.input_modalities ?? []).includes("image"),
      });
    });
}

interface AnthropicModel {
  id: string;
  display_name?: string;
  max_input_tokens?: number;
  capabilities?: { image_input?: { supported?: boolean } };
}

async function anthropic(key: string, fetcher: Fetch, now: number): Promise<CatalogModel[]> {
  const body = await getJson(fetcher, "https://api.anthropic.com/v1/models?limit=1000",
    { "x-api-key": key, "anthropic-version": "2023-06-01" }, "anthropic") as { data?: AnthropicModel[] };
  const known = await catalog(fetcher, now);
  return (body.data ?? []).filter((m) => typeof m?.id === "string").map((m) => {
    const or = known.get(matchKey("anthropic", m.id));
    const context = m.max_input_tokens ?? or?.context_length ?? null;
    return finish({
      id: m.id, name: m.display_name || m.id, free: false, price: priceOf(or), context,
      chat: true,
      text: context === null || context >= MIN_CONTEXT,
      vision: m.capabilities?.image_input?.supported ?? (or?.architecture?.input_modalities ?? ["image"]).includes("image"),
    });
  });
}

interface MistralModel {
  id: string;
  name?: string;
  max_context_length?: number;
  deprecation?: string | null;
  capabilities?: { completion_chat?: boolean; function_calling?: boolean; vision?: boolean };
}

async function mistral(key: string, fetcher: Fetch, now: number): Promise<CatalogModel[]> {
  const body = await getJson(fetcher, "https://api.mistral.ai/v1/models", { Authorization: `Bearer ${key}` }, "mistral") as { data?: MistralModel[] };
  const known = await catalog(fetcher, now);
  return (body.data ?? []).filter((m) => typeof m?.id === "string" && m.capabilities?.completion_chat !== false
    && !(m.deprecation && Date.parse(m.deprecation) < now))
    .map((m) => {
      const or = known.get(matchKey("mistralai", m.id));
      const context = m.max_context_length ?? or?.context_length ?? null;
      return finish({
        id: m.id, name: m.name || m.id, free: false, price: priceOf(or), context,
        chat: m.capabilities?.function_calling ?? true,
        text: context === null || context >= MIN_CONTEXT,
        vision: m.capabilities?.vision ?? false,
      });
    });
}

interface GeminiModel {
  name: string;
  displayName?: string;
  inputTokenLimit?: number;
  supportedGenerationMethods?: string[];
}

async function gemini(key: string, fetcher: Fetch): Promise<CatalogModel[]> {
  const body = await getJson(fetcher, "https://generativelanguage.googleapis.com/v1beta/models?pageSize=1000",
    { "x-goog-api-key": key }, "gemini") as { models?: GeminiModel[] };
  return (body.models ?? []).filter((m) => typeof m?.name === "string" && /gemini/i.test(m.name)
    && (m.supportedGenerationMethods ?? []).includes("generateContent") && !/(embedding|tts|image|live|audio|aqa)/i.test(m.name))
    .map((m) => finish({
      id: m.name.replace(/^models\//, ""), name: m.displayName || m.name, free: true, price: null,
      context: m.inputTokenLimit ?? null, chat: true,
      text: (m.inputTokenLimit ?? MIN_CONTEXT) >= MIN_CONTEXT, vision: true,
    }));
}

/** Groq doesn't list what its models can do. This one already reads frames for the app (backend/config.py). */
const GROQ_VISION = ["qwen/qwen3.8-27b"];

async function groq(key: string, fetcher: Fetch, now: number): Promise<CatalogModel[]> {
  const body = await getJson(fetcher, "https://api.groq.com/openai/v1/models", { Authorization: `Bearer ${key}` }, "groq") as
    { data?: { id: string; context_window?: number; active?: boolean }[] };
  const known = await catalog(fetcher, now);
  return (body.data ?? []).filter((m) => typeof m?.id === "string" && m.active !== false
    && !/(whisper|tts|playai|orpheus|guard|distil|compound|prompt)/i.test(m.id))
    .map((m) => {
      const or = m.id.includes("/") ? known.get(matchKey(m.id.split("/")[0], m.id)) : undefined;
      const context = m.context_window ?? or?.context_length ?? null;
      return finish({
        id: m.id, name: or?.name || m.id, free: true, price: null, context,
        chat: or ? (or.supported_parameters ?? []).includes("tools") : true,
        text: context === null || context >= MIN_CONTEXT,
        vision: GROQ_VISION.includes(m.id) || (or?.architecture?.input_modalities ?? []).includes("image"),
      });
    });
}

/** Every model the key can use for something here, by name. Throws CatalogError. */
export async function listModels(provider: Provider, key: string, fetcher: Fetch, now = Date.now()): Promise<CatalogModel[]> {
  const all = provider === "openrouter" ? await openrouter(key, fetcher)
    : provider === "openai" ? await openai(key, fetcher, now)
    : provider === "anthropic" ? await anthropic(key, fetcher, now)
    : provider === "mistral" ? await mistral(key, fetcher, now)
    : provider === "gemini" ? await gemini(key, fetcher)
    : await groq(key, fetcher, now);
  const seen = new Set<string>();
  return all.filter((m) => (m.chat || m.text || m.vision) && !seen.has(m.id) && seen.add(m.id))
    .map((m) => (FREE_PROVIDERS.includes(provider) ? { ...m, free: true, why: null } : m))
    .sort((a, b) => a.name.localeCompare(b.name));
}
