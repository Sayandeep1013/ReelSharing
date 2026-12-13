// Every row of the switching table in docs/ai-chat.md, plus spend limits and model choice.
import { test } from "node:test";
import assert from "node:assert/strict";
import { provider, type Reply } from "./fakes.ts";
import { openaiCompatible } from "../chat/openai.ts";
import { CutOff, NoModel, Router, type RouterStore, tokens } from "../chat/router.ts";
import { cleanSettings } from "../chat/settings.ts";
import { classify, waitIn } from "../chat/errors.ts";
import { builtInPicks, GROUPS, mention, route } from "../chat/models.ts";
import type { ModelRequest } from "../chat/types.ts";

const ALL = { groq: "ok", gemini: "ok", openrouter: "ok", openai: "ok", mistral: "ok" };
// What migration 20261217_model_picks.sql gives keys saved before picking existed.
const PICKED = Object.fromEntries(GROUPS.map((g) => [g.id, builtInPicks(g.id)]));
const ASK = (): ModelRequest => ({ system: "s", history: [], question: "q", steps: [], tools: [], allowTools: true, maxTokens: 1000 });
const limited = (text: string): Reply => ({ status: 429, body: { error: { message: text, code: "rate_limit_exceeded" } } });

function setup(script: Parameters<typeof provider>[0], options: { keys?: Record<string, string>; settings?: unknown; rests?: Record<string, number>; room?: number } = {}) {
  const log: string[] = [];
  const spend = { spent: 0, reserved: 0 };
  const store: RouterStore = {
    rest: (r, _until, why) => (log.push(`rest ${r} ${why}`), Promise.resolve()),
    flagKey: (p) => (log.push(`flag ${p}`), Promise.resolve()),
    reserve: (_p, amount, limit) => {
      if (spend.spent + spend.reserved + amount > limit) return Promise.resolve(null);
      spend.reserved += amount;
      return Promise.resolve("2026-12-01");
    },
    settle: (_p, _m, reserved, actual) => (spend.reserved -= reserved, spend.spent += actual, Promise.resolve()),
  };
  const fake = provider(script);
  const slept: number[] = [];
  let clock = 1_000_000;
  const router = new Router({
    keys: Object.fromEntries(Object.entries(options.keys ?? ALL).map(([k, status]) => [k, { secret: `key-${k}`, status }])),
    settings: cleanSettings({ models: PICKED, ...(options.settings as object ?? {}) }), rests: options.rests ?? {}, store,
    model: (r) => openaiCompatible(r, fake.fetcher),
    now: () => clock, sleep: (ms) => (slept.push(ms), clock += ms, Promise.resolve()),
    deadline: clock + 100_000, firstReplyMs: 60, quietMs: 60,
  });
  let shown = "";
  const run = (choice: string | null = null) => router.run(choice, ASK, (d) => (shown += d));
  return { run, log, spend, slept, sent: fake.sent, shown: () => shown };
}

test("the free order: Groq first, with the user's own key", async () => {
  const t = setup([{ text: "Hello there, this is fine" }]);
  const a = await t.run();
  assert.equal(a.text, "Hello there, this is fine");
  assert.equal(t.shown(), a.text);
  assert.equal(a.route.id, "groq");
  assert.equal(a.instead, null);
  assert.equal(t.sent[0].auth, "Bearer key-groq");
  assert.deepEqual(a.usage, { in: 100, out: 20 });
});

test("a long limit switches, and rests that model only", async () => {
  const t = setup([limited("Please try again in 7m12s"), { text: "ok" }]);
  assert.equal((await t.run()).route.id, "groq_small");
  assert.deepEqual(t.log, ["rest groq limit"]);
  assert.deepEqual(t.slept, []);
});

test("a limit that clears in seconds is waited out", async () => {
  const t = setup([limited("Please try again in 4.2s"), { text: "ok" }]);
  assert.equal((await t.run()).route.id, "groq");
  assert.deepEqual(t.slept, [5250]);
  assert.deepEqual(t.log, []);
});

test("server errors, silence, missing models and big requests all move on", async () => {
  const t = setup([{ status: 503, body: "down" }, { hang: true }, { status: 404, body: { error: { code: "model_not_found" } } }, { status: 413, body: "Request too large" }, { text: "ok" }]);
  assert.equal((await t.run()).route.id, "openrouter_free_any");
  assert.deepEqual(t.log, ["rest groq server", "rest groq_small server", "rest gemini model"]);
});

test("a rejected key is marked and none of its models are tried again", async () => {
  const t = setup([{ status: 401, body: { error: { message: "Invalid API Key" } } }, { text: "ok" }]);
  assert.equal((await t.run()).route.id, "gemini");
  assert.deepEqual(t.log, ["flag groq", "rest groq key"]);
});

test("Gemini says a bad key with a 400", () => {
  const none = { get: () => null };
  assert.equal(classify(400, '{"error":{"message":"API key not valid. Please pass a valid API key."}}', none).kind, "key");
});

test("spend limits at each provider are told apart from rate limits", () => {
  const none = { get: () => null };
  assert.equal(classify(400, "You have reached your specified workspace API usage limits", none).kind, "spend");
  assert.equal(classify(429, '{"type":"error","error":{"message":"enforced_spend_limit_reached"}}', none).kind, "spend");
  assert.equal(classify(429, '{"error":{"code":"project_spend_limit_exceeded"}}', none).kind, "spend");
  assert.equal(classify(402, "Insufficient credits", none).kind, "spend");
  assert.equal(classify(403, "Key limit exceeded (total limit)", none).kind, "spend");
  assert.equal(classify(429, "Rate limit reached", none).kind, "limit");
  assert.equal(classify(403, "blocked by policy", none).kind, "model");
  assert.equal(waitIn("try again in 1h2m3.5s"), 3724);
  assert.equal(waitIn("try again in 820ms"), 1);
});

test("cut off after text has started: the text is kept and nobody else is asked", async () => {
  const t = setup([{ cut: "The flaws were" }]);
  await assert.rejects(t.run(), (e) => e instanceof CutOff && e.text === "The flaws were" && e.route.id === "groq");
  assert.equal(t.sent.length, 1);
});

test("everything at its limit: says so, and when to come back", async () => {
  const t = setup(() => limited("Please try again in 10m"), { keys: { groq: "ok", gemini: "ok" } });
  await assert.rejects(t.run(), (e) => e instanceof NoModel && e.code === "resting" && e.retryAt === 1_000_000 + 600_000);
  assert.equal(t.sent.length, 3);
});

test("no keys, or only a rejected one: says a key is needed", async () => {
  for (const keys of [{}, { groq: "invalid" }, { jina: "ok" }] as Record<string, string>[]) {
    await assert.rejects(setup([], { keys }).run(), (e) => e instanceof NoModel && e.code === "no_key");
  }
});

test("a paid key is never used until the user sets a limit", async () => {
  const keys = { openai: "ok", openrouter: "ok" };
  const t = setup([limited("in 9m"), limited("in 9m")].concat(Array(4).fill(limited("in 9m"))), { keys });
  await assert.rejects(t.run(), NoModel);
  assert.ok(t.sent.every((s) => /:free$|\/free$/.test(s.body.model)), "only OpenRouter's free models");
});

test("spend: the most a call can cost is held, then replaced by the real cost", async () => {
  const t = setup([{ text: "ok", usage: [1000, 200] }], { keys: { openai: "ok" }, settings: { limits: { openai: 1 } } });
  assert.equal((await t.run()).route.id, "openai");
  assert.ok(Math.abs(t.spend.spent - (1000 * 0.1 + 200 * 0.5) / 1e6) < 1e-12);
  assert.ok(Math.abs(t.spend.reserved) < 1e-12);
});

test("spend: a call that could pass the limit isn't made", async () => {
  const t = setup([], { keys: { openai: "ok" }, settings: { limits: { openai: 0.01 } } });
  t.spend.spent = 0.0099;
  await assert.rejects(t.run(), (e) => e instanceof NoModel && e.code === "resting");
  assert.equal(t.sent.length, 0);
});

test("spend: a failed call costs nothing; a cut-off one counts in full", async () => {
  const one = { keys: { openai: "ok" }, settings: { limits: { openai: 1 } } };
  const failed = setup([{ status: 500, body: "x" }], one);
  await assert.rejects(failed.run());
  assert.equal(failed.spend.spent, 0);
  const cut = setup([{ cut: "half" }], one);
  await assert.rejects(cut.run(), CutOff);
  assert.ok(cut.spend.spent > 0.0004);
});

test("the user's order and switched-off providers", async () => {
  const t = setup([{ text: "ok" }], { settings: { order: ["gemini", "groq"], off: ["groq"] } });
  assert.equal((await t.run()).route.id, "gemini");
});

test("a chosen model goes first, and the answer says when another stepped in", async () => {
  const settings = { limits: { openai: 1 } };
  assert.equal((await setup([{ text: "ok" }], { settings }).run("openai")).route.id, "openai");
  const t = setup([{ status: 500, body: "x" }, { text: "ok" }], { settings });
  const a = await t.run("openai");
  assert.equal(a.route.id, "groq");
  assert.deepEqual(a.instead, { wanted: "GPT-6 Luna", why: "didn't answer" });
});

test("a chosen model that isn't set up is skipped, and said", async () => {
  assert.deepEqual((await setup([{ text: "ok" }]).run("openai")).instead, { wanted: "GPT-6 Luna", why: "isn't set up" });
});

test("only use this model: nothing else is tried", async () => {
  const t = setup([{ status: 500, body: "x" }], { settings: { only_chosen: true, limits: { openai: 1 } } });
  await assert.rejects(t.run("openai"), NoModel);
  assert.equal(t.sent.length, 1);
  await assert.rejects(setup([], { settings: { only_chosen: true } }).run("openai"), (e) => e instanceof NoModel && e.code === "no_key");
});

test("a tool call the provider couldn't read is tried once more", async () => {
  const t = setup([{ status: 400, body: { error: { code: "tool_use_failed", message: "Failed to call a function" } } }, { text: "ok" }]);
  assert.equal((await t.run()).route.id, "groq");
});

test("tool calls arrive in pieces and are put together", async () => {
  const a = await setup([{ calls: [["read_save", { save: "S1" }], ["list_todos", {}]] }]).run();
  assert.deepEqual(a.calls.map((c) => [c.name, c.args]), [["read_save", { save: "S1" }], ["list_todos", {}]]);
});

test("what one model looked up is told to the next, without asking again", async () => {
  const fake = provider([{ text: "ok" }]);
  await openaiCompatible(route("gemini"), fake.fetcher)("k", {
    ...ASK(), steps: [{ route: "groq", raw: { role: "assistant", secret: 1 }, calls: [{ id: "c0", name: "read_save", args: { save: "S1" } }], results: ["The flaws are X"] }],
  }, () => {}, new AbortController().signal);
  const messages = fake.sent[0].body.messages;
  assert.equal(messages.length, 3);
  assert.match(messages[2].content, /Don't repeat them[\s\S]*read_save[\s\S]*The flaws are X/);
  assert.ok(!JSON.stringify(messages).includes("secret"));
});

test("@names pick a model for one question; other @words stay", () => {
  assert.deepEqual(mention("@haiku who played?"), { choice: "anthropic", text: "who played?" });
  assert.deepEqual(mention("@Sonnet, compare these"), { choice: "anthropic_better", text: "compare these" });
  assert.deepEqual(mention("@mkbhd reels I saved"), { choice: null, text: "@mkbhd reels I saved" });
  assert.deepEqual(mention("mail me @groq"), { choice: null, text: "mail me @groq" });
  assert.deepEqual(mention("@groq"), { choice: null, text: "@groq" });
});

test("settings: anything odd is dropped", () => {
  const s = cleanSettings({ order: ["mistral", "evil", "mistral"], off: "x", limits: { openai: 500, groq: 5, anthropic: -1, mistral: "9" }, purposes: { big: "anthropic_better", everyday: "nope" }, only_chosen: "yes" });
  assert.equal(s.order[0], "mistral");
  assert.equal(s.order.length, 7);
  assert.deepEqual(s.off, []);
  assert.deepEqual(s.limits, { openai: 100 });
  assert.deepEqual(s.purposes, { big: "anthropic_better" });
  assert.equal(s.only_chosen, false);
  assert.deepEqual(cleanSettings(null).limits, {});
});

test("a key is only used with models picked for it", async () => {
  const t = setup([{ text: "ok" }], { settings: { models: { gemini: builtInPicks("gemini") } } });
  assert.equal((await t.run()).route.id, "gemini");
  await assert.rejects(setup([], { settings: { models: {} } }).run(), (e) => e instanceof NoModel && e.code === "no_key");
});

test("a picked model runs as picked, with its own price, and switches to the group's next pick", async () => {
  const models = { openrouter: [{ model: "x-ai/grok-5", name: "Grok 5", price: { in: 3, out: 15 } }, ...builtInPicks("openrouter")] };
  const t = setup([{ status: 503, body: "down" }, { text: "ok", usage: [1000, 100] }],
    { keys: { openrouter: "ok" }, settings: { models, limits: { openrouter: 1 }, order: ["openrouter"] } });
  const a = await t.run("openrouter");
  assert.equal(t.sent[0].body.model, "x-ai/grok-5");
  assert.equal(a.route.id, "openrouter");
  assert.equal(a.instead, null, "the group's second pick is still the chosen group");
  assert.deepEqual(t.log, ["rest openrouter:x-ai/grok-5 server"]);
});

test("settings keep well-formed picks only", () => {
  const s = cleanSettings({
    models: { groq: [{ model: "a", name: "A" }, { model: "a" }, { name: "no id" }, "x"], evil: [{ model: "b" }] },
    saving: { text: [{ provider: "groq", model: "a", price: { in: -1, out: 1 } }, { provider: "nope", model: "b" }], vision: "x" },
  });
  assert.deepEqual(s.models, { groq: [{ model: "a", name: "A" }] });
  assert.deepEqual(s.saving, { text: [{ provider: "groq", model: "a", name: "a" }], vision: [] });
});

test("token guesses err high, for Hindi too", () => {
  assert.ok(tokens("a".repeat(300)) >= 100);
  assert.ok(tokens("नमस्ते दुनिया") >= 10);
});
