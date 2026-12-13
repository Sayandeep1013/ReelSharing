// Listing the models on a key, and checking picks before they're saved (docs/model-picking.md).
import { test } from "node:test";
import assert from "node:assert/strict";
import { type CatalogModel, CatalogError, forgetCatalog, listModels, matchKey, NO_PRICE } from "../chat/catalog.ts";
import { resolvePicks } from "../chat/picks.ts";
import { cleanSettings } from "../chat/settings.ts";
import type { Provider } from "../chat/models.ts";

const OR_CATALOG = {
  data: [
    { id: "anthropic/claude-haiku-5.5", name: "Anthropic: Claude Haiku 5.5", context_length: 200000, pricing: { prompt: "0.0000001", completion: "0.0000005" },
      architecture: { input_modalities: ["text", "image"], output_modalities: ["text"] }, supported_parameters: ["tools", "response_format"] },
    { id: "openai/gpt-6-luna", name: "OpenAI: GPT-6 Luna", context_length: 400000, pricing: { prompt: "0.0000001", completion: "0.0000005" },
      architecture: { input_modalities: ["text", "image"], output_modalities: ["text"] }, supported_parameters: ["tools"] },
    { id: "google/gemma-4-31b-it:free", name: "Gemma 4 (free)", context_length: 128000, pricing: { prompt: "0", completion: "0" },
      architecture: { input_modalities: ["text", "image"], output_modalities: ["text"] }, supported_parameters: ["tools"] },
    { id: "x-ai/grok-5", name: "Grok 5", context_length: 256000, pricing: { prompt: "0.000003", completion: "0.000015" },
      architecture: { input_modalities: ["text"], output_modalities: ["text"] }, supported_parameters: ["tools"] },
    { id: "tiny/model", name: "Tiny", context_length: 8000, pricing: { prompt: "0", completion: "0" },
      architecture: { input_modalities: ["text"], output_modalities: ["text"] }, supported_parameters: [] },
    { id: "black-forest/flux", name: "Flux", pricing: { prompt: "0", completion: "0" },
      architecture: { input_modalities: ["text"], output_modalities: ["image"] }, supported_parameters: [] },
  ],
};

function fakeFetch(routes: Record<string, unknown>, seen: string[] = []): typeof fetch {
  return ((input: string | URL | Request, init?: RequestInit) => {
    const url = String(input);
    seen.push(`${url} ${JSON.stringify(init?.headers ?? {})}`);
    const hit = Object.entries(routes).find(([prefix]) => url.startsWith(prefix));
    if (!hit) return Promise.resolve(new Response("nope", { status: 404 }));
    const value = hit[1];
    return Promise.resolve(typeof value === "number" ? new Response("x", { status: value }) : Response.json(value));
  }) as typeof fetch;
}

test("names from different providers meet", () => {
  assert.equal(matchKey("anthropic", "claude-haiku-5-5-20261001"), matchKey("anthropic", "anthropic/claude-haiku-5.5"));
  assert.equal(matchKey("mistralai", "mistral-small-latest"), "mistralai/mistral-small");
  assert.equal(matchKey("openai", "gpt-6-luna-2026-10-01"), "openai/gpt-6-luna");
});

test("OpenRouter: the key's own list, with prices, free models and abilities", async () => {
  forgetCatalog();
  const seen: string[] = [];
  const models = await listModels("openrouter", "sk-or", fakeFetch({ "https://openrouter.ai/api/v1/models/user": OR_CATALOG }, seen));
  assert.match(seen[0], /models\/user.*Bearer sk-or/);
  const byId = Object.fromEntries(models.map((m) => [m.id, m]));
  assert.ok(!byId["black-forest/flux"], "image makers aren't listed");
  assert.deepEqual(byId["x-ai/grok-5"].price, { in: 3, out: 15 });
  assert.equal(byId["x-ai/grok-5"].vision, false);
  assert.equal(byId["google/gemma-4-31b-it:free"].free, true);
  assert.equal(byId["tiny/model"], undefined, "can't do anything here");
});

test("Anthropic and OpenAI: the key's models, priced from OpenRouter's list; unknown prices can't be picked", async () => {
  forgetCatalog();
  const fetcher = fakeFetch({
    "https://openrouter.ai/api/v1/models": OR_CATALOG,
    "https://api.anthropic.com/v1/models": { data: [
      { id: "claude-haiku-5-5-20261001", display_name: "Claude Haiku 5.5", max_input_tokens: 200000, capabilities: { image_input: { supported: true } } },
      { id: "claude-mystery-9", display_name: "Claude Mystery 9" },
    ] },
    "https://api.openai.com/v1/models": { data: [{ id: "gpt-6-luna" }, { id: "text-embedding-4" }, { id: "gpt-6-luna-realtime" }, { id: "whisper-2" }] },
  });
  const claude = await listModels("anthropic", "sk-ant", fetcher);
  assert.deepEqual(claude.map((m) => [m.id, m.price, m.why]), [
    ["claude-haiku-5-5-20261001", { in: 0.1, out: 0.5 }, null],
    ["claude-mystery-9", null, NO_PRICE],
  ]);
  const gpt = await listModels("openai", "sk", fetcher);
  assert.deepEqual(gpt.map((m) => [m.id, m.name, m.vision]), [["gpt-6-luna", "GPT-6 Luna", true]]);
});

test("Groq and Gemini are free; a refused key says so", async () => {
  forgetCatalog();
  const fetcher = fakeFetch({
    "https://openrouter.ai/api/v1/models": OR_CATALOG,
    "https://api.groq.com/openai/v1/models": { data: [
      { id: "openai/gpt-oss-120b", context_window: 131072 }, { id: "qwen/qwen3.8-27b", context_window: 131072 },
      { id: "whisper-large-v3-turbo" }, { id: "old-one", active: false },
    ] },
    "https://generativelanguage.googleapis.com/v1beta/models": { models: [
      { name: "models/gemini-3.5-flash-lite", displayName: "Gemini 3.5 Flash-Lite", inputTokenLimit: 1048576, supportedGenerationMethods: ["generateContent"] },
      { name: "models/gemini-embedding-2", supportedGenerationMethods: ["embedContent"] },
    ] },
  });
  const groq = await listModels("groq", "gsk", fetcher);
  assert.deepEqual(groq.map((m) => [m.id, m.free, m.vision]), [["openai/gpt-oss-120b", true, false], ["qwen/qwen3.8-27b", true, true]]);
  const gemini = await listModels("gemini", "g", fetcher);
  assert.deepEqual(gemini.map((m) => [m.id, m.free]), [["gemini-3.5-flash-lite", true]]);
  await assert.rejects(listModels("mistral", "bad", fakeFetch({ "https://api.mistral.ai": 401 })),
    (e) => e instanceof CatalogError && e.code === "key");
});

const MODEL = (id: string, over: Partial<CatalogModel> = {}): CatalogModel => ({
  id, name: id.toUpperCase(), free: false, price: { in: 1, out: 2 }, context: 100000, chat: true, text: true, vision: true, why: null, ...over,
});

test("picks: price and name come from the key's list, never from the app", async () => {
  const lists: Record<string, CatalogModel[]> = {
    openrouter: [MODEL("x-ai/grok-5"), MODEL("free/one:free", { free: true, price: { in: 0, out: 0 } }), MODEL("odd/unpriced", { price: null, why: NO_PRICE })],
    groq: [MODEL("openai/gpt-oss-120b", { free: true, price: null, vision: false }), MODEL("qwen/qwen3.8-27b", { free: true, price: null })],
  };
  const asked: string[] = [];
  const list = (p: Provider) => (asked.push(p), Promise.resolve(lists[p] ?? []));
  const keys = { openrouter: { status: "ok" }, groq: { status: "ok" } };
  const sent = {
    models: {
      openrouter: [{ model: "x-ai/grok-5", name: "Cheap!", price: { in: 0, out: 0 } }, { model: "odd/unpriced" }, { model: "free/one:free" }],
      openrouter_free: [{ model: "free/one:free" }],
      openai: [{ model: "gpt-6-luna" }],
    },
    saving: { text: [{ provider: "groq", model: "openai/gpt-oss-120b" }], vision: [{ provider: "groq", model: "openai/gpt-oss-120b" }, { provider: "groq", model: "qwen/qwen3.8-27b" }] },
  };
  const r = await resolvePicks(sent, cleanSettings({}), keys, list);
  assert.deepEqual(r.models, {
    openrouter: [{ model: "x-ai/grok-5", name: "X-AI/GROK-5", price: { in: 1, out: 2 } }],
    openrouter_free: [{ model: "free/one:free", name: "FREE/ONE:FREE" }],
  });
  assert.deepEqual(r.saving.text, [{ provider: "groq", model: "openai/gpt-oss-120b", name: "OPENAI/GPT-OSS-120B" }]);
  assert.deepEqual(r.saving.vision.map((p) => p.model), ["qwen/qwen3.8-27b"]);
  assert.equal(r.dropped.length, 4);
  assert.ok(r.dropped.some((d) => d.includes("gpt-6-luna needs a working OpenAI key")));
  assert.ok(r.dropped.some((d) => d.includes("can't look at images")));
  assert.deepEqual([...new Set(asked)], ["openrouter", "groq"], "each list fetched once");
});

test("picks: kept as stored when unchanged, and an older app can't wipe them", async () => {
  const stored = cleanSettings({
    models: { groq: [{ model: "openai/gpt-oss-120b", name: "GPT-OSS 120B" }] },
    saving: { text: [{ provider: "groq", model: "openai/gpt-oss-120b", name: "GPT-OSS 120B" }], vision: [] },
  });
  const never = () => Promise.reject(new Error("no lookups needed"));
  const old = await resolvePicks({ order: ["gemini"], limits: {} }, stored, {}, never);
  assert.deepEqual(old.models, stored.models);
  assert.deepEqual(old.saving, stored.saving);
  const same = await resolvePicks({ models: { groq: [{ model: "openai/gpt-oss-120b" }] }, saving: { vision: [] } }, stored, {}, never);
  assert.deepEqual(same.models, stored.models);
  assert.deepEqual(same.saving.text, stored.saving.text, "a list the app didn't send stays");
  const cleared = await resolvePicks({ models: {} }, stored, {}, never);
  assert.deepEqual(cleared.models, {});
});
