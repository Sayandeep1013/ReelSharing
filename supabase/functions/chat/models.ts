// Every model the chat can use, in the order it is tried. The one place model names and prices live.

export type Provider = "groq" | "gemini" | "openrouter" | "anthropic" | "openai" | "mistral";

export interface Route {
  id: string; // what settings, rests and the phone call it
  provider: Provider;
  model: string;
  label: string; // shown under an answer
  /** US dollars per million tokens. Absent: the provider's free tier. */
  price?: { in: number; out: number };
  /** How much reel text fits in one question: Groq's free tier allows 8K tokens a minute. */
  room: "small" | "large";
  url?: string; // OpenAI-compatible providers
  extra?: Record<string, unknown>;
}

const GROQ = "https://api.groq.com/openai/v1/chat/completions";
const GEMINI = "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions";
const OPENROUTER = "https://openrouter.ai/api/v1/chat/completions";
const OPENAI = "https://api.openai.com/v1/chat/completions";
const MISTRAL = "https://api.mistral.ai/v1/chat/completions";

export const ROUTES: Route[] = [
  { id: "groq", provider: "groq", model: "openai/gpt-oss-120b", label: "Groq · GPT-OSS 120B", room: "small", url: GROQ, extra: { reasoning_effort: "medium" } },
  { id: "groq_small", provider: "groq", model: "openai/gpt-oss-20b", label: "Groq · GPT-OSS 20B", room: "small", url: GROQ, extra: { reasoning_effort: "low" } },
  { id: "gemini", provider: "gemini", model: "gemini-3.5-flash-lite", label: "Gemini 3.5 Flash-Lite", room: "large", url: GEMINI },
  { id: "openrouter_free", provider: "openrouter", model: "google/gemma-4-31b-it:free", label: "OpenRouter · Gemma 4 (free)", room: "large", url: OPENROUTER },
  { id: "openrouter_free_any", provider: "openrouter", model: "openrouter/free", label: "OpenRouter · free model", room: "large", url: OPENROUTER },
  { id: "anthropic", provider: "anthropic", model: "claude-haiku-5-5", label: "Claude Haiku 5.5", price: { in: 0.1, out: 0.5 }, room: "large" },
  { id: "openai", provider: "openai", model: "gpt-6-luna", label: "GPT-6 Luna", price: { in: 0.1, out: 0.5 }, room: "large", url: OPENAI, extra: { reasoning_effort: "none" } },
  { id: "openrouter", provider: "openrouter", model: "anthropic/claude-haiku-5.5", label: "OpenRouter · Claude Haiku 5.5", price: { in: 0.1, out: 0.5 }, room: "large", url: OPENROUTER },
  { id: "openrouter_second", provider: "openrouter", model: "openai/gpt-oss-120b", label: "OpenRouter · GPT-OSS 120B", price: { in: 0.09, out: 0.36 }, room: "large", url: OPENROUTER },
  { id: "mistral", provider: "mistral", model: "mistral-small-latest", label: "Mistral Small", price: { in: 0.15, out: 0.6 }, room: "large", url: MISTRAL },
];

/** Only used when chosen: never part of the automatic order. */
export const BETTER: Route = {
  id: "anthropic_better", provider: "anthropic", model: "claude-sonnet-5-5", label: "Claude Sonnet 5.5",
  price: { in: 2, out: 10 }, room: "large",
};

export const VISION = { url: GROQ, model: "qwen/qwen3.8-27b" };

/** What the user orders, turns on and sets limits for. A group's second model is its own fallback. */
export const GROUPS: { id: string; routes: string[]; paid: boolean; provider: Provider; name: string; aliases: string[] }[] = [
  { id: "groq", routes: ["groq", "groq_small"], paid: false, provider: "groq", name: "Groq", aliases: ["groq"] },
  { id: "gemini", routes: ["gemini"], paid: false, provider: "gemini", name: "Gemini", aliases: ["gemini", "google"] },
  { id: "openrouter_free", routes: ["openrouter_free", "openrouter_free_any"], paid: false, provider: "openrouter", name: "OpenRouter (free models)", aliases: ["free"] },
  { id: "anthropic", routes: ["anthropic"], paid: true, provider: "anthropic", name: "Claude Haiku", aliases: ["haiku", "claude", "anthropic"] },
  { id: "openai", routes: ["openai"], paid: true, provider: "openai", name: "OpenAI", aliases: ["openai", "gpt", "luna"] },
  { id: "openrouter", routes: ["openrouter", "openrouter_second"], paid: true, provider: "openrouter", name: "OpenRouter", aliases: ["openrouter"] },
  { id: "mistral", routes: ["mistral"], paid: true, provider: "mistral", name: "Mistral", aliases: ["mistral"] },
];

export const SONNET = { id: "anthropic_better", name: "Claude Sonnet", provider: "anthropic" as Provider, aliases: ["sonnet"] };

export function route(id: string): Route {
  const found = id === BETTER.id ? BETTER : ROUTES.find((r) => r.id === id);
  if (!found) throw new Error(`Unknown route ${id}`);
  return found;
}

/** "@haiku who played?" → the choice and the question without it. Unknown names stay in the text. */
export function mention(text: string): { choice: string | null; text: string } {
  const match = text.match(/^\s*@([a-z]+)[\s,:]+(\S[\s\S]*)$/i);
  const name = match?.[1].toLowerCase();
  const hit = name && (GROUPS.find((g) => g.aliases.includes(name))?.id ?? (SONNET.aliases.includes(name) ? SONNET.id : null));
  return hit ? { choice: hit, text: match![2].trim() } : { choice: null, text: text.trim() };
}

export function cost(price: Route["price"], tokensIn: number, tokensOut: number): number {
  return price ? (tokensIn * price.in + tokensOut * price.out) / 1_000_000 : 0;
}
