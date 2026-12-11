import type { AiAccount, NextAction, ProcessResponse, Recap, RelatedNote, UserState } from "@/types";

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
    // FastAPI validation errors put a list in `detail`; only show sentences.
    throw new Error((typeof err.detail === "string" && err.detail) || "API error");
  }
  return res.json();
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
