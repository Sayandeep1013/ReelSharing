// Requests from the app. The user is whoever the login says, never who the request says.
import { SONNET, GROUPS, mention, pickRoute, type Provider, PROVIDERS, type Route, route } from "./models.ts";
import { cleanSettings, MAX_LIMIT, MAX_PICKS, MAX_SAVE_PICKS, PURPOSES } from "./settings.ts";
import { CatalogError, listModels } from "./catalog.ts";
import { resolvePicks } from "./picks.ts";
import { type ChatOp, MAX_MEMORIES, type Message, type Store } from "./store.ts";
import { NoModel, Router } from "./router.ts";
import { type Answered, answer, type Event } from "./agent.ts";
import type { CallModel } from "./types.ts";
import type { PendingOp } from "./tools.ts";
import type { Embed } from "./search.ts";
import { clip, isUuid, oneLine, zoneOr } from "./text.ts";

export const MAX_QUESTION = 2000;
export const MAX_PER_DAY = 100; // far above normal use; stops a runaway loop
const DEADLINE_MS = 100_000;

export interface Deps {
  store: Store;
  model: (r: Route) => CallModel;
  embed: Embed | null;
  fetcher: typeof fetch;
  background: (work: Promise<unknown>) => void;
  now?: () => number;
}

type Body = Record<string, unknown>;
const json = (body: unknown, status = 200) => Response.json(body, { status });
const fail = (status: number, code: string, message: string) => json({ error: { code, message } }, status);

export async function handle(body: Body, d: Deps): Promise<Response> {
  const { store } = d;
  const id = isUuid(body.id) ? body.id : null;
  switch (body.action) {
    case "ask": return await ask(body, d);
    case "chats": return json({ chats: await store.chats() });
    case "sync": return await sync(body, store);
    case "messages": return id ? json({ messages: await store.messages(id) }) : fail(400, "bad", "id is required");
    case "delete_chat":
      if (!id) return fail(400, "bad", "id is required");
      await store.deleteChat(id);
      return json({ ok: true });
    case "clear_chats":
      await store.deleteChat(null);
      return json({ ok: true });
    case "memory": return json({ items: await store.memories() });
    case "memory_save": return await saveMemory(body, id, store);
    case "memory_delete":
      if (!id) return fail(400, "bad", "id is required");
      await store.deleteMemory(id);
      return json({ ok: true });
    case "memory_clear":
      await store.clearMemories();
      return json({ ok: true });
    case "settings": return json(await settingsView(store));
    case "settings_save": return await saveSettings(body, d);
    case "models": return await models(body, d);
    case "prepare": return await prepare(d);
    default: return fail(400, "bad", "Unknown action");
  }
}

async function saveMemory(body: Body, id: string | null, store: Store): Promise<Response> {
  const text = clip(oneLine(body.text), 200);
  if (!text) return fail(400, "bad", "Write something to remember.");
  if (id) return await store.editMemory(id, text) ? json({ ok: true }) : fail(404, "gone", "That was already deleted.");
  if ((await store.memories()).length >= MAX_MEMORIES) return fail(409, "full", `The list is full (${MAX_MEMORIES}). Delete something first.`);
  const item = await store.addMemory(text, "user");
  return item ? json({ item }) : fail(409, "same", "That's already on the list.");
}

async function settingsView(store: Store) {
  const [settings, keys, rests, spent] = await Promise.all([store.settings(), store.keys(), store.rests(), store.spent()]);
  const view = (g: { id: string; name: string; provider: string }, first: Route | null, paid: boolean) => ({
    id: g.id, name: g.name, provider: g.provider, paid,
    model: first?.label ?? "Pick a model",
    needs_pick: !first,
    key: !keys[g.provider] ? "missing" : keys[g.provider].status === "invalid" ? "invalid" : "ok",
    resting_until: first && rests[first.id] ? new Date(rests[first.id]).toISOString() : null,
  });
  const firstPick = (id: string) => {
    const pick = settings.models[id]?.[0];
    return pick ? pickRoute(id, pick) : null;
  };
  return {
    settings, spent, max_limit: MAX_LIMIT, purposes: PURPOSES, max_picks: MAX_PICKS, max_save_picks: MAX_SAVE_PICKS,
    models: [...GROUPS.map((g) => view(g, firstPick(g.id), g.paid)), view(SONNET, route(SONNET.id), true)],
  };
}

/** Saves what the app sent. Picked models are checked against the key's own list first. */
async function saveSettings(body: Body, d: Deps): Promise<Response> {
  const [stored, keys] = await Promise.all([d.store.settings(), d.store.keys()]);
  const list = (provider: Provider) => listModels(provider, keys[provider].secret, d.fetcher);
  const { models, saving, dropped } = await resolvePicks(body.settings, stored, keys, list);
  // Parts the app didn't send stay as they were.
  const sent = body.settings && typeof body.settings === "object" && !Array.isArray(body.settings) ? body.settings : {};
  await d.store.saveSettings({ ...cleanSettings({ ...stored, ...sent }), models, saving });
  return json({ ...await settingsView(d.store), dropped });
}

/** The models the user's key for one provider can use, and what each can do. */
async function models(body: Body, d: Deps): Promise<Response> {
  const provider = body.provider as Provider;
  if (!PROVIDERS.includes(provider)) return fail(400, "bad", "Unknown provider.");
  const key = (await d.store.keys())[provider];
  if (!key) return fail(400, "no_key", "Add this key first.");
  try {
    return json({ provider, models: await listModels(provider, key.secret, d.fetcher) });
  } catch (e) {
    if (e instanceof CatalogError) return fail(e.code === "key" ? 400 : 502, e.code, e.message);
    throw e;
  }
}

/** Makes the meaning-search numbers for a few saves. The app calls it until nothing is left. */
async function prepare(d: Deps): Promise<Response> {
  if (!d.embed) return json({ left: 0 });
  const BATCH = 4; // each request may use 2 seconds of processor time
  const rows = await d.store.toEmbed(50);
  for (const row of rows.slice(0, BATCH)) {
    await d.store.saveVector(row.note_id, row.facts_version, await d.embed(row.content));
  }
  return json({ left: Math.max(0, rows.length - BATCH) });
}

const SYNC_PAGE = 200;

/** The device's renames, pins and deletes, then everything after its cursor (docs/ai-chat.md, "Chats on every device"). */
async function sync(body: Body, store: Store): Promise<Response> {
  const ops = (Array.isArray(body.ops) ? body.ops : []).slice(0, 100) as Partial<ChatOp>[];
  for (const op of ops) {
    if (!op || typeof op !== "object" || !isUuid(op.chat_id)) continue;
    if (op.type === "rename") {
      const title = clip(oneLine(op.title), 120);
      if (title) await store.renameChat(op.chat_id, title);
    } else if (op.type === "pin") await store.pinChat(op.chat_id, op.pinned === true);
    else if (op.type === "delete") await store.deleteChat(op.chat_id);
  }
  return json(await store.changes(typeof body.since === "string" ? body.since : null, SYNC_PAGE));
}

const NEXT: Record<string, [string, string]> = {
  remind: ["Remind me about it tomorrow at 9", "इसके बारे में कल सुबह 9 बजे याद दिलाना"],
  try: ["What can I try from it?", "मैं इससे क्या आज़मा सकता हूँ?"],
  like: ["Anything else like it?", "इसके जैसा और कुछ?"],
  first: ["Which one should I open first?", "पहले कौन सा खोलूँ?"],
  collect: ["Put these in one collection", "इन्हें एक कलेक्शन में रखो"],
  todos: ["What's still open on my to-dos?", "मेरे कौन से काम बाकी हैं?"],
  week: ["What did I save this week?", "इस हफ़्ते मैंने क्या सेव किया?"],
};

/**
 * Up to three questions to ask next, from what the answer was about. Made by rules, not a model:
 * free, instant, and never about something that isn't there.
 */
export function nextQuestions(asked: string, result: Answered): string[] {
  const hindi = /[\u0900-\u097F]/.test(asked);
  const saves = (result.data.saves as unknown[] | undefined)?.length ?? 0;
  const did = new Set(((result.data.actions as { type: string }[] | undefined) ?? []).map((a) => a.type));
  const keys = saves === 1
    ? [...(did.has("action_add") ? [] : ["try"]), "like", ...(did.has("remind") ? ["todos"] : ["remind"])]
    : saves > 1 ? ["first", ...(did.has("collection_add") ? [] : ["collect"]), "todos"]
    : did.size ? ["todos"] : ["todos", "week"];
  const same = (a: string) => a.toLowerCase().replace(/[^\p{L}\p{N}]/gu, "") === asked.toLowerCase().replace(/[^\p{L}\p{N}]/gu, "");
  return keys.map((k) => NEXT[k][hindi ? 1 : 0]).filter((q) => !same(q)).slice(0, 3);
}

function pendingOps(raw: unknown): PendingOp[] {
  if (!Array.isArray(raw)) return [];
  return raw.slice(0, 200).flatMap((op) => {
    if (!op || typeof op !== "object" || typeof op.type !== "string") return [];
    const args = op.args && typeof op.args === "object" && !Array.isArray(op.args) ? op.args : {};
    return [{ type: op.type, note_id: String(op.note_id ?? ""), args }];
  });
}

async function ask(body: Body, d: Deps): Promise<Response> {
  const { store } = d;
  const now = d.now ?? Date.now;
  const started = now();
  const typed = typeof body.text === "string" ? body.text.trim() : "";
  const asked = mention(typed);
  const chatId = body.chat_id;
  const id = body.id;
  if (!isUuid(id) || !isUuid(chatId)) return fail(400, "bad", "id and chat_id are required");
  if (!asked.text) return fail(400, "bad", "Write a question first.");
  if (typed.length > MAX_QUESTION) return fail(400, "long", `Keep it under ${MAX_QUESTION} characters.`);

  // The app sends a question again when the connection dropped: hand back the answer if there is one.
  const earlier = await store.question(id);
  if (earlier) {
    const done = await store.answerTo(id);
    if (done) return stream((send) => Promise.resolve(send({ type: "done", message: done })), d);
    if (now() - Date.parse(earlier.created_at) < DEADLINE_MS + 15_000) return fail(409, "busy", "Still working on it.");
    await store.dropQuestion(earlier.chat_id, id); // the server stopped halfway: start again
  }
  if (await store.questionsToday() >= MAX_PER_DAY) return fail(429, "daily", "That's a lot of questions for one day. Try again tomorrow.");

  const history = await store.messages(chatId, 40); // older ones are carried as a short list
  const noteId = isUuid(body.note_id) ? body.note_id : null;
  if (!await store.addQuestion(chatId, id, typed, noteId ? { note_id: noteId } : {})) return fail(409, "busy", "Still working on it.");

  return stream(async (send) => {
    try {
      const [keys, settings, rests, memories] = await Promise.all([store.keys(), store.settings(), store.rests(), store.memories()]);
      const ok = (name: string) => (keys[name] && keys[name].status !== "invalid" ? keys[name].secret : null);
      const chosen = typeof body.choice === "string" && [...GROUPS.map((g) => g.id), SONNET.id].includes(body.choice) ? body.choice : null;
      const router = new Router({ keys, settings, rests, store, model: d.model, now, deadline: started + DEADLINE_MS });
      const lastTyped = [...history].reverse().find((m) => m.role === "user")?.text;
      const result = await answer(
        { text: asked.text, noteId, choice: asked.choice ?? chosen, history },
        {
          store, fetcher: d.fetcher, embed: d.embed, memories,
          jinaKey: ok("jina"), tavilyKey: ok("tavily"), visionKey: ok("groq_vision") ?? ok("groq"),
          zone: zoneOr(body.zone), now: new Date(started), typed: [asked.text, ...(lastTyped ? [lastTyped] : [])], pending: pendingOps(body.pending),
        },
        router, settings, send,
      );
      const message = await store.addAnswer(chatId, id, result.text, { ...result.data, next: nextQuestions(asked.text, result) });
      send({ type: "done", message });
    } catch (e) {
      await store.dropQuestion(chatId, id).catch((x) => console.error("chat: couldn't take the question back", x));
      if (e instanceof NoModel) {
        send({ type: "error", code: e.code, message: e.message, retry_at: e.retryAt ? new Date(e.retryAt).toISOString() : null });
      } else {
        console.error("chat: failed", e);
        send({ type: "error", code: "failed", message: "Something went wrong. Try again.", retry_at: null });
      }
    }
  }, d);
}

type Sent = Event | { type: "done"; message: Message } | { type: "error"; code: string; message: string; retry_at: string | null };

const SIGN_OF_LIFE_MS = 5000;

/**
 * Server-sent events. The work goes on if the phone goes away, so the answer is there when it's back.
 * A comment now and then says the line is alive: the phone gives up on one that is silent for 20 s.
 */
function stream(work: (send: (event: Sent) => void) => Promise<void>, d: Deps): Response {
  const encoder = new TextEncoder();
  let open = true;
  let pulse: ReturnType<typeof setInterval> | undefined;
  const body = new ReadableStream<Uint8Array>({
    start(controller) {
      const write = (text: string) => {
        if (!open) return;
        try {
          controller.enqueue(encoder.encode(text));
        } catch {
          open = false;
        }
      };
      const send = (event: Sent) => write(`data: ${JSON.stringify(event)}\n\n`);
      write(": here\n\n");
      pulse = setInterval(() => write(": here\n\n"), SIGN_OF_LIFE_MS);
      d.background(work(send).finally(() => {
        clearInterval(pulse);
        if (open) controller.close();
        open = false;
      }));
    },
    cancel() {
      clearInterval(pulse);
      open = false;
    },
  });
  return new Response(body, { headers: { "Content-Type": "text/event-stream", "Cache-Control": "no-store" } });
}
