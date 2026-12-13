// Which model runs next: order, choice, limits, spend, and switching when one fails.
import { BETTER, cost, GROUPS, pickRoute, type Route } from "./models.ts";
import type { Settings } from "./settings.ts";
import type { CallModel, ModelReply, ModelRequest } from "./types.ts";
import { asProviderError, ProviderError } from "./errors.ts";

export interface Key {
  secret: string;
  status: string;
}

/** What the router needs stored. Every method is for one user. */
export interface RouterStore {
  rest(route: string, until: Date, reason: string): Promise<void>;
  flagKey(provider: string, message: string): Promise<void>;
  reserve(provider: string, amount: number, limit: number): Promise<string | null>;
  settle(provider: string, month: string, reserved: number, actual: number, tokensIn: number, tokensOut: number): Promise<void>;
}

export interface RouterOptions {
  keys: Record<string, Key>;
  settings: Settings;
  rests: Record<string, number>; // route -> epoch ms
  store: RouterStore;
  model: (r: Route) => CallModel;
  now?: () => number;
  sleep?: (ms: number) => Promise<void>;
  deadline: number; // epoch ms
  firstReplyMs?: number;
  quietMs?: number;
}

export interface Answer extends ModelReply {
  route: Route;
  /** The user's chosen model didn't write this one, and why. */
  instead: { wanted: string; why: string } | null;
}

/** Text was already on screen when the model stopped. */
export class CutOff extends Error {
  text: string;
  route: Route;
  constructor(text: string, r: Route) {
    super("Cut off");
    this.text = text;
    this.route = r;
  }
}

/** No model could answer. `code`: no_key | resting | failed. */
export class NoModel extends Error {
  code: string;
  retryAt: number | null;
  constructor(code: string, message: string, retryAt: number | null = null) {
    super(message);
    this.code = code;
    this.retryAt = retryAt;
  }
}

const SHORT_WAIT_S = 8;

const WHY: Record<string, string> = {
  limit: "reached its limit", spend: "reached its spend limit", key: "didn't accept your key", server: "didn't answer",
  model: "isn't available on your key", too_big: "can't read that much at once", refused: "declined the question",
  bad: "couldn't handle the question", off: "isn't set up", resting: "is resting after hitting a limit",
};

/** A rough count that errs high: Hindi and code take more tokens per letter than English. */
export function tokens(text: string): number {
  let ascii = 0;
  for (let i = 0; i < text.length; i++) if (text.charCodeAt(i) < 128) ascii++;
  return Math.ceil(ascii / 3 + (text.length - ascii));
}

export class Router {
  o: RouterOptions;
  now: () => number;
  constructor(options: RouterOptions) {
    this.o = options;
    this.now = options.now ?? Date.now;
  }

  private sleep(ms: number): Promise<void> {
    return this.o.sleep ? this.o.sleep(ms) : new Promise((done) => setTimeout(done, ms));
  }

  /** Can this model be used at all? null, or why not. */
  closed(r: Route): string | null {
    const key = this.o.keys[r.provider];
    if (!key || key.status === "invalid") return "off";
    if (r.price && !this.o.settings.limits[r.provider]) return "off"; // paid keys need a limit first
    if ((this.o.rests[r.id] ?? 0) > this.now()) return "resting";
    return null;
  }

  /** A group's routes are the models its owner picked, in their order. Nothing picked: the group isn't used. */
  routesOf(id: string): Route[] {
    if (id === BETTER.id) return [BETTER];
    const paid = GROUPS.find((g) => g.id === id)?.paid;
    // A paid model without a price could never be kept under the monthly limit.
    return (this.o.settings.models[id] ?? []).filter((pick) => !paid || pick.price).map((pick) => pickRoute(id, pick));
  }

  candidates(choice: string | null): Route[] {
    const of = (id: string) => this.routesOf(id);
    const chosen = choice ? of(choice) : [];
    if (choice && this.o.settings.only_chosen) return chosen;
    const rest = this.o.settings.order.filter((id) => !this.o.settings.off.includes(id)).flatMap(of);
    return [...chosen, ...rest.filter((r) => !chosen.some((c) => c.id === r.id))];
  }

  async run(choice: string | null, build: (r: Route) => ModelRequest, onText: (delta: string) => void): Promise<Answer> {
    const all = this.candidates(choice);
    const usable = all.filter((r) => this.closed(r) !== "off");
    if (!usable.length) {
      throw new NoModel("no_key", choice && this.o.settings.only_chosen
        ? "The model you chose isn't set up. Add its key, or turn off “Only use this model”."
        : "Chat needs an AI key. Groq's is free: add it in AI keys.");
    }
    const wanted = choice ? all[0] : null;
    let why = wanted ? this.closed(wanted) : null;
    for (let round = 0; ; round++) {
      for (const r of usable) {
        if (this.closed(r)) continue;
        for (let attempt = 0; attempt < 2; attempt++) {
          if (this.o.deadline - this.now() < 3000) throw new NoModel("failed", "That took too long. Try again.");
          try {
            const reply = await this.once(r, build(r), onText);
            const other = wanted && !this.candidates(choice).slice(0, this.chosenCount(choice)).some((c) => c.id === r.id);
            return { ...reply, route: r, instead: other ? { wanted: wanted.label, why: WHY[why ?? "server"] } : null };
          } catch (e) {
            if (e instanceof CutOff) throw e;
            const trouble = asProviderError(e);
            console.warn(`chat: ${r.id} ${trouble.kind}: ${trouble.message.slice(0, 160)}`);
            if (wanted === r) why = trouble.kind;
            // A small model now and then writes a tool call the provider can't read: once more.
            if (trouble.kind === "bad" && attempt === 0 && /tool_use_failed|failed to call/i.test(trouble.message)) continue;
            // Groq's limit is per minute and often clears in seconds: better than a weaker model.
            if (trouble.kind === "limit" && attempt === 0 && trouble.rest <= SHORT_WAIT_S && this.o.deadline - this.now() > 40_000) {
              await this.sleep(trouble.rest * 1000 + 250);
              continue;
            }
            if (trouble.kind === "key") await this.o.store.flagKey(r.provider, trouble.message);
            if (trouble.rest > 0) {
              const until = this.now() + trouble.rest * 1000;
              this.o.rests[r.id] = until;
              await this.o.store.rest(r.id, new Date(until), trouble.kind);
              // A refused key, or money used up, is the same for all of the provider's models on it.
              if (trouble.kind === "key" || (trouble.kind === "spend" && r.price)) {
                for (const other of usable) {
                  if (other.provider === r.provider && (trouble.kind === "key" || other.price)) this.o.rests[other.id] = until;
                }
              }
            }
            break;
          }
        }
      }
      // Nothing left to switch to. A short limit (Groq's is per minute) is worth waiting out, once.
      const soonest = Math.min(...usable.map((r) => this.o.rests[r.id] ?? Infinity));
      const wait = soonest - this.now();
      if (round === 0 && wait > 0 && wait <= 25_000 && this.o.deadline - this.now() > wait + 15_000) {
        await this.sleep(wait + 250);
        continue;
      }
      if (Number.isFinite(soonest) && wait > 0) {
        throw new NoModel("resting", "Every AI key you've added has reached a limit for now.", soonest);
      }
      throw new NoModel("failed", "None of your AI models could answer just now. Try again in a minute.");
    }
  }

  /** A small side job that may fail: no waiting, at most two tries, and a smaller model with its own limit first. */
  async quick(choice: string | null, request: ModelRequest): Promise<ModelReply | null> {
    const open = this.candidates(choice).filter((r) => !this.closed(r));
    open.sort((a, b) => Number(b.id === "groq_small") - Number(a.id === "groq_small"));
    for (const r of open.slice(0, 2)) {
      if (this.o.deadline - this.now() < 5000) return null;
      try {
        return await this.once(r, request, () => {});
      } catch (e) {
        console.warn(`chat: side job on ${r.id} failed`, String(e).slice(0, 120));
      }
    }
    return null;
  }

  private chosenCount(choice: string | null): number {
    return !choice ? 0 : this.routesOf(choice).length;
  }

  private async once(r: Route, request: ModelRequest, onText: (delta: string) => void): Promise<ModelReply> {
    let month: string | null = null;
    let reserved = 0;
    if (r.price) {
      const size = tokens(request.system + request.question + JSON.stringify([request.history, request.tools, request.steps]));
      reserved = Math.ceil(cost(r.price, size, request.maxTokens) * 1e6) / 1e6;
      month = await this.o.store.reserve(r.provider, reserved, this.o.settings.limits[r.provider]);
      if (!month) throw new ProviderError("spend", "The monthly limit set in the app", 600);
    }

    const stop = new AbortController();
    const left = this.o.deadline - this.now();
    let timer = setTimeout(() => stop.abort(), Math.min(this.o.firstReplyMs ?? 15_000, left));
    const overall = setTimeout(() => stop.abort(), left);
    let shown = "";
    let usage: ModelReply["usage"] = null;
    let outcome: "ok" | "failed" = "failed";
    try {
      const reply = await this.o.model(r)(this.o.keys[r.provider].secret, request, (delta) => {
        clearTimeout(timer);
        timer = setTimeout(() => stop.abort(), this.o.quietMs ?? 20_000);
        shown += delta;
        onText(delta);
      }, stop.signal);
      usage = reply.usage;
      outcome = "ok";
      return reply;
    } catch (e) {
      if (shown.trim()) {
        outcome = "ok"; // it produced text, so it cost something: keep the reservation as the cost
        throw new CutOff(shown, r);
      }
      throw e;
    } finally {
      clearTimeout(timer);
      clearTimeout(overall);
      if (month) {
        const actual = outcome === "failed" ? 0 : usage ? cost(r.price, usage.in, usage.out) : reserved;
        await this.o.store.settle(r.provider, month, reserved, actual, usage?.in ?? 0, usage?.out ?? 0)
          .catch((e) => console.error("chat: couldn't settle spend", e)); // it then counts as spent in full
      }
    }
  }
}
