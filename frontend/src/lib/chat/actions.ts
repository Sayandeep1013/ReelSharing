// Carrying out what an answer asks for (data.actions), the way a tap would: through the backend's
// change queue (POST /sync/ops), with an op id made from (message id, action id) so doing it twice
// is harmless. A delete only happens when the user presses the button. Each has Undo.
import { syncOps, type SyncOp } from "@/lib/api";
import type { Note } from "@/types";
import { chatCall } from "./api";
import { stableUuid, uuid } from "./ids";
import type { ChatAction, Outcome } from "./types";

const KNOWN = new Set(["action_add", "action_done", "remind", "collection_add", "collection_remove", "state", "delete", "remember", "forget"]);

async function send(token: string, op: SyncOp): Promise<{ ok: true; collectionId?: string } | { ok: false; why: string }> {
  const { results } = await syncOps(token, [op]);
  const r = results?.find((x) => x.id === op.id) ?? results?.[0];
  if (!r || r.outcome === "applied" || r.outcome === "duplicate") return { ok: true, collectionId: r?.collection_id };
  if (r.outcome === "gone") return { ok: false, why: "That save or collection isn’t there any more." };
  return { ok: false, why: r.detail || "This change couldn’t be saved." };
}

/** Do one action. `note` is the save as it was before, for Undo. */
export async function carryOut(token: string, messageId: string, action: ChatAction, note: Note | undefined): Promise<Outcome> {
  const type = action.type;
  if (!KNOWN.has(type)) return { s: "failed", why: "The website can’t do this one yet. The Android app can." };
  if (type === "delete") return { s: "ask" };
  // Facts about the user are already stored by the chat when the answer arrives.
  if (type === "remember" || type === "forget") return { s: "done" };
  const undo: Record<string, unknown> = {};
  if (type === "remind") undo.at = note?.remind_at ?? null;
  if (type === "state") undo.user_state = note?.user_state ?? "opened";
  const op: SyncOp = {
    id: await stableUuid(messageId, action.id), type, note_id: action.note_id, args: action.args ?? {}, at: new Date().toISOString(),
  };
  const r = await send(token, op);
  if (!r.ok) return { s: "failed", why: r.why };
  if (type === "collection_add") undo.collection_id = r.collectionId ?? action.args?.collection_id ?? null;
  return { s: "done", undo };
}

/** The delete the user pressed. */
export async function deleteSave(token: string, messageId: string, action: ChatAction): Promise<Outcome> {
  const r = await send(token, { id: await stableUuid(messageId, action.id), type: "delete", note_id: action.note_id, args: {}, at: new Date().toISOString() });
  return r.ok ? { s: "deleted" } : { s: "failed", why: r.why };
}

/** Puts it back. */
export async function undo(token: string, action: ChatAction, outcome: Outcome): Promise<void> {
  const a = action.args ?? {};
  const u = outcome.undo ?? {};
  const op = (type: string, args: Record<string, unknown>): SyncOp => ({ id: uuid(), type, note_id: action.note_id, args, at: new Date().toISOString() });
  let change: SyncOp | null = null;
  switch (action.type) {
    case "action_add": change = op("action_delete", { action_id: a.action_id }); break;
    case "action_done": change = op("action_done", { action_id: a.action_id, done: !a.done }); break;
    case "remind": change = op("remind", { remind_at: u.at ?? null }); break;
    case "state": change = op("state", { user_state: u.user_state ?? "opened" }); break;
    case "collection_add": change = op("collection_remove", { collection_id: u.collection_id ?? a.collection_id }); break;
    case "collection_remove": change = op("collection_add", { collection_id: a.collection_id, ...(a.name ? { name: a.name } : {}) }); break;
    case "remember":
      if (typeof a.memory_id === "string") await chatCall(token, { action: "memory_delete", id: a.memory_id });
      if (typeof a.replaced === "string" && a.replaced) await remember(token, a.replaced);
      return;
    case "forget":
      if (typeof a.text === "string") await remember(token, a.text);
      return;
    default:
      return;
  }
  const r = await send(token, change);
  if (!r.ok) throw new Error(r.why);
}

async function remember(token: string, text: string) {
  try {
    await chatCall(token, { action: "memory_save", text });
  } catch (e) {
    // Already back on the list.
    if (!(e instanceof Error && "status" in e && (e as { status: number }).status === 409)) throw e;
  }
}
