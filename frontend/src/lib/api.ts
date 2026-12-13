import type {
  AiAccount, Collection, CollectionCommandResult, NextAction, Note, ProcessResponse, Recap, RelatedNote, UserState,
} from "@/types";

const API_URL = process.env.NEXT_PUBLIC_API_URL || "http://localhost:8000";

async function authFetch(
  path: string,
  token: string,
  options: RequestInit = {}
) {
  const res = await fetch(`${API_URL}${path}`, {
    ...options,
    headers: {
      "Content-Type": "application/json",
      Authorization: `Bearer ${token}`,
      ...(options.headers || {}),
    },
  });
  if (!res.ok) {
    const err = await res.json().catch(() => ({ detail: res.statusText }));
    throw new ApiError(res.status, err);
  }
  return res.json();
}

/**
 * A failed API call. `message` is a sentence that can be shown to the user; `code` is a
 * machine-readable reason (e.g. "needs_ai_key") when the server sent one, either as
 * `detail.code` or a top-level `code`; `detail` is the raw `detail` for callers that need
 * more (a 409 on POST /collections carries the existing collection in `detail.collection`).
 */
export class ApiError extends Error {
  status: number;
  code: string | null;
  detail: unknown;

  constructor(status: number, body: unknown) {
    const b = (typeof body === "object" && body !== null ? body : {}) as Record<string, unknown>;
    const detail = b.detail;
    const d = (typeof detail === "object" && detail !== null && !Array.isArray(detail)
      ? detail : {}) as Record<string, unknown>;
    // FastAPI validation errors put a list in `detail`; only show sentences.
    const message = (typeof detail === "string" && detail)
      || (typeof d.message === "string" && d.message)
      || (typeof d.detail === "string" && d.detail)
      || (typeof b.message === "string" && b.message)
      || "API error";
    super(message);
    this.name = "ApiError";
    this.status = status;
    this.code = (typeof d.code === "string" && d.code) || (typeof b.code === "string" && b.code) || null;
    this.detail = detail;
  }
}

/** True when the call failed because the user has to add their own AI (Groq) key. */
export function needsAiKey(err: unknown): boolean {
  return err instanceof ApiError && (err.code === "needs_ai_key" || err.status === 402);
}

export type AiKeyProblem = "needs_ai_key" | "ai_key_rejected" | "ai_key_limited";

/**
 * Why an AI call was refused (a 402): no own key yet, or the key was rejected or hit its limit.
 * null when the error isn't about the AI key.
 */
export function aiKeyProblem(err: unknown): AiKeyProblem | null {
  if (!(err instanceof ApiError)) return null;
  if (err.code === "ai_key_rejected" || err.code === "ai_key_limited") return err.code;
  return err.code === "needs_ai_key" || err.status === 402 ? "needs_ai_key" : null;
}

/** A sentence for a failed call: the server's own message, or a plain one when the network failed. */
export function errorMessage(err: unknown, fallback: string): string {
  if (err instanceof ApiError) return err.message === "API error" ? fallback : err.message;
  // fetch() rejects with a TypeError ("Failed to fetch") when the server can't be reached.
  if (err instanceof TypeError) return "Couldn’t reach the server. Check your connection and try again.";
  return err instanceof Error && err.message ? err.message : fallback;
}

export async function pingServer() {
  try {
    await fetch(`${API_URL}/health`, { signal: AbortSignal.timeout(10000) });
  } catch {
    // Cold start — ignore, just wake it up
  }
}

export async function fetchNotes(
  token: string,
  params: { search?: string; category?: string; tag?: string } = {}
) {
  const q = new URLSearchParams();
  if (params.search) q.set("search", params.search);
  if (params.category) q.set("category", params.category);
  if (params.tag) q.set("tag", params.tag);
  return authFetch(`/notes/?${q}`, token);
}

export async function fetchNote(token: string, noteId: string) {
  return authFetch(`/notes/${noteId}`, token);
}

export async function deleteNote(token: string, noteId: string) {
  return authFetch(`/notes/${noteId}`, token, { method: "DELETE" });
}

export async function submitUrl(token: string, url: string): Promise<ProcessResponse> {
  const q = new URLSearchParams({ url });
  return authFetch(`/process/url?${q}`, token, { method: "POST" });
}

export async function submitUpload(token: string, file: File): Promise<ProcessResponse> {
  const form = new FormData();
  form.append("file", file);
  const res = await fetch(`${API_URL}/process/upload`, {
    method: "POST",
    headers: { Authorization: `Bearer ${token}` },
    body: form,
  });
  if (!res.ok) {
    const err = await res.json().catch(() => ({ detail: res.statusText }));
    throw new Error(err.detail || "Upload failed");
  }
  return res.json();
}

export async function addTag(token: string, noteId: string, tag: string) {
  const q = new URLSearchParams({ tag });
  return authFetch(`/notes/${noteId}/tags?${q}`, token, { method: "POST" });
}

export async function removeTag(token: string, noteId: string, tag: string) {
  return authFetch(`/notes/${noteId}/tags/${encodeURIComponent(tag)}`, token, {
    method: "DELETE",
  });
}

export async function updateCategory(
  token: string,
  noteId: string,
  category: string
) {
  const q = new URLSearchParams({ category });
  return authFetch(`/notes/${noteId}/category?${q}`, token, {
    method: "PATCH",
  });
}

export async function semanticSearch(token: string, query: string) {
  const q = new URLSearchParams({ q: query });
  return authFetch(`/notes/search/semantic?${q}`, token);
}

// ── Bring your own AI key ───────────────────────────────────────────────────
export async function fetchAiKeys(token: string): Promise<AiAccount> {
  return authFetch("/account/ai", token);
}

export async function saveAiKey(token: string, provider: string, key: string): Promise<AiAccount> {
  return authFetch(`/account/ai/keys/${encodeURIComponent(provider)}`, token, {
    method: "POST",
    body: JSON.stringify({ key }),
  });
}

export async function deleteAiKey(token: string, provider: string): Promise<AiAccount> {
  return authFetch(`/account/ai/keys/${encodeURIComponent(provider)}`, token, { method: "DELETE" });
}


export async function addContentDetails(token: string, noteId: string) {
  return authFetch(`/notes/${noteId}/content-details`, token, { method: "POST" });
}

// ── Processing recovery ─────────────────────────────────────────────────────
export async function retryNote(token: string, noteId: string) {
  return authFetch(`/notes/${noteId}/retry`, token, { method: "POST" });
}

// ── Memory layer ────────────────────────────────────────────────────────────
/** visit=true records a visit (moves "since your last visit"); use it once per app open. */
export async function fetchRecap(token: string, visit = false): Promise<Recap> {
  return authFetch(`/memory/recap?visit=${visit}`, token);
}

export async function markOpened(token: string, noteId: string) {
  return authFetch(`/notes/${noteId}/opened`, token, { method: "POST" });
}

export async function updateMemory(
  token: string,
  noteId: string,
  fields: { user_state?: UserState; remind_at?: string | null }
): Promise<{ user_state: UserState; remind_at: string | null }> {
  return authFetch(`/notes/${noteId}/memory`, token, { method: "PATCH", body: JSON.stringify(fields) });
}

export async function addAction(token: string, noteId: string, text: string): Promise<{ next_actions: NextAction[] }> {
  return authFetch(`/notes/${noteId}/actions`, token, { method: "POST", body: JSON.stringify({ text }) });
}

export async function updateAction(
  token: string,
  noteId: string,
  actionId: string,
  fields: { done?: boolean; text?: string }
): Promise<{ next_actions: NextAction[]; user_state: UserState }> {
  return authFetch(`/notes/${noteId}/actions/${actionId}`, token, { method: "PATCH", body: JSON.stringify(fields) });
}

export async function deleteAction(token: string, noteId: string, actionId: string): Promise<{ next_actions: NextAction[] }> {
  return authFetch(`/notes/${noteId}/actions/${actionId}`, token, { method: "DELETE" });
}

export async function fetchRelated(token: string, noteId: string): Promise<{ notes: RelatedNote[] }> {
  return authFetch(`/notes/${noteId}/related`, token);
}

// ── Living collections (docs/collections.md) ────────────────────────────────
export async function fetchCollections(token: string): Promise<{ collections: Collection[] }> {
  return authFetch("/collections", token);
}

type CollectionFields = { name?: string; emoji?: string | null; description?: string | null };

/** 409 when a same-named collection exists: the ApiError's `detail.collection` is that one. */
export async function createCollection(
  token: string,
  fields: CollectionFields & { name: string }
): Promise<Collection> {
  return authFetch("/collections", token, { method: "POST", body: JSON.stringify(fields) });
}

/** 409 on a name clash. */
export async function updateCollection(token: string, collectionId: string, fields: CollectionFields): Promise<Collection> {
  return authFetch(`/collections/${encodeURIComponent(collectionId)}`, token, {
    method: "PATCH",
    body: JSON.stringify(fields),
  });
}

/** Deletes the collection only; the saves in it stay. */
export async function deleteCollection(token: string, collectionId: string): Promise<{ deleted: boolean }> {
  return authFetch(`/collections/${encodeURIComponent(collectionId)}`, token, { method: "DELETE" });
}

/**
 * Add by id, or by name (the server creates the collection when it doesn't exist yet, or
 * merges the name into a same-named one). With both, the name is the fallback when the id
 * is gone (deleted or merged elsewhere). Read the result's collection_ids, not the request.
 */
export async function addNoteToCollection(
  token: string,
  noteId: string,
  target: { collection_id: string; name?: string } | { name: string }
): Promise<{ collection_ids: string[] }> {
  return authFetch(`/notes/${noteId}/collections`, token, { method: "POST", body: JSON.stringify(target) });
}

export async function removeNoteFromCollection(
  token: string,
  noteId: string,
  collectionId: string
): Promise<{ collection_ids: string[] }> {
  return authFetch(`/notes/${noteId}/collections/${encodeURIComponent(collectionId)}`, token, { method: "DELETE" });
}

/** Plain-words reorganizing. Needs the user's own Groq key: see aiKeyProblem(). */
export async function runCollectionCommand(token: string, text: string): Promise<CollectionCommandResult> {
  return authFetch("/collections/command", token, { method: "POST", body: JSON.stringify({ text }) });
}

/** Starts the background pass that files saves without a collection. */
export async function organizeCollections(token: string): Promise<{ queued: number }> {
  return authFetch("/collections/organize", token, { method: "POST" });
}

// ── The change queue the phone uses (docs/local-first-sync.md) ──────────────────
export interface SyncOp {
  id: string;
  type: string;
  note_id: string;
  args: Record<string, unknown>;
  at: string;
}

export interface SyncOpResult {
  id: string;
  outcome: "applied" | "duplicate" | "gone" | "rejected";
  detail?: string;
  collection_id?: string;
}

/** Applies changes by id: sending the same op id twice changes nothing the second time. */
export async function syncOps(token: string, ops: SyncOp[]): Promise<{ results: SyncOpResult[]; notes: Note[] }> {
  return authFetch("/sync/ops", token, { method: "POST", body: JSON.stringify({ ops }) });
}
