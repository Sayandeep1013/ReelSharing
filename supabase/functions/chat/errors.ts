// What a provider's error means for the next step (the switching table in docs/ai-chat.md).

export type Trouble = "limit" | "spend" | "key" | "server" | "model" | "too_big" | "refused" | "bad";

export class ProviderError extends Error {
  kind: Trouble;
  rest: number; // seconds to leave this model alone
  constructor(kind: Trouble, message: string, rest = 0) {
    super(message);
    this.kind = kind;
    this.rest = rest;
  }
}

const HOUR = 3600;
const DAY = 24 * HOUR;

/** "Please try again in 1h2m3.5s" / "in 820ms" → seconds. */
export function waitIn(text: string): number | null {
  const match = text.match(/(?:try again|retry) in ((?:\d+(?:\.\d+)?(?:ms|h|m|s)\s*)+)/i);
  if (!match) return null;
  let seconds = 0;
  for (const [, n, unit] of match[1].matchAll(/(\d+(?:\.\d+)?)(ms|h|m|s)/gi)) {
    seconds += Number(n) * ({ ms: 0.001, s: 1, m: 60, h: HOUR } as Record<string, number>)[unit.toLowerCase()];
  }
  return Math.ceil(seconds);
}

export function classify(status: number, body: string, headers: { get(name: string): string | null }): ProviderError {
  const text = body.slice(0, 2000);
  const message = `HTTP ${status} ${text.slice(0, 200)}`;
  const header = Number(headers.get("retry-after"));
  const wait = waitIn(text) ?? (Number.isFinite(header) && header > 0 ? Math.ceil(header) : null);

  const spent = /spend_limit|insufficient_quota|credit balance|usage limits|key limit exceeded|insufficient credits/i.test(text);
  if (status === 402 || (spent && [400, 403, 429].includes(status))) return new ProviderError("spend", message, wait ?? 6 * HOUR);
  if (status === 401 || /api[ _]key not valid|invalid[ _]api[ _]key/i.test(text)) return new ProviderError("key", message, HOUR);
  if (status === 403) return new ProviderError("model", message, HOUR); // blocked here, but the key may be fine
  if (status === 413 || /request too large|context_length|too many tokens/i.test(text)) return new ProviderError("too_big", message);
  if (status === 429) return new ProviderError("limit", message, Math.min(wait ?? 60, DAY));
  if (status === 404 || /model_not_found|decommissioned/i.test(text)) return new ProviderError("model", message, DAY);
  if (status >= 500 || status === 408) return new ProviderError("server", message, wait ?? 30);
  return new ProviderError("bad", message);
}

/** Network trouble, time-outs and anything else that isn't already sorted. */
export function asProviderError(e: unknown): ProviderError {
  if (e instanceof ProviderError) return e;
  return new ProviderError("server", e instanceof Error ? `${e.name}: ${e.message}` : String(e), 30);
}
