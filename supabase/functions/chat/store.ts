// Everything the chat reads and writes, always for one user. The user's id comes from the login.
import type { SupabaseClient } from "@supabase/supabase-js";
import type { Key, RouterStore } from "./router.ts";
import { cleanSettings, type Settings } from "./settings.ts";

export interface Action {
  id: string;
  text: string;
  done: boolean;
}

export interface SaveRow {
  id: string;
  title: string;
  platform: string;
  original_url: string | null;
  summary: string | null;
  category: string | null;
  user_state: string | null;
  remind_at: string | null;
  created_at: string;
  facts_version: number | null;
  next_actions: Action[];
  collections: { id: string; name: string }[];
}

export interface FullSave extends SaveRow {
  key_points: unknown[];
  visible_text: unknown[];
  transcript: { start?: number; text?: string }[];
  caption: string;
  frames: { at: number; text: string; scene: string; url: string | null }[];
  facts: Fact[];
}

export interface Fact {
  kind: string;
  name: string;
  detail: string | null;
  source: string;
  at: number | null;
}

export interface Memory {
  id: string;
  text: string;
  source: string;
  expires_on: string | null;
}

/** What another device changed: rename, pin or delete. Each has its own id; doing one twice changes nothing. */
export interface ChatOp {
  id: string;
  type: "rename" | "pin" | "delete";
  chat_id: string;
  title?: string;
  pinned?: boolean;
}

export interface Changes {
  chats: Row[];
  messages: Message[];
  cursor: string;
  more: boolean;
}

const ZERO = "00000000-0000-0000-0000-000000000000";

export interface Message {
  id: string;
  chat_id: string;
  role: "user" | "assistant";
  reply_to: string | null; // the question an answer belongs to
  text: string;
  data: Record<string, unknown>;
  created_at: string;
}

const CARD = "id, title, platform, original_url, summary, category, user_state, remind_at, created_at, facts_version, " +
  "next_actions, note_collections(collections(id, name))";
const FULL = CARD + ", key_points, visible_text, transcript, metadata, " +
  "note_frames(timestamp_seconds, ocr_text, description, public_url), note_facts(position, kind, name, detail, source, timestamp_seconds)";
export const MAX_MEMORIES = 100;

// deno-lint-ignore no-explicit-any
type Row = Record<string, any>;

function card(row: Row): SaveRow {
  return {
    ...row,
    title: row.title || "Untitled save",
    next_actions: (row.next_actions ?? []).filter((a: Row) => a && a.id && a.text),
    collections: (row.note_collections ?? []).map((c: Row) => c.collections).filter(Boolean),
  } as SaveRow;
}

export class Store implements RouterStore {
  db: SupabaseClient;
  user: string;
  constructor(db: SupabaseClient, user: string) {
    this.db = db;
    this.user = user;
  }

  /** Runs a query and throws on error, so a failed read is never taken for "nothing found". */
  // deno-lint-ignore no-explicit-any
  private async get(query: PromiseLike<{ data: any; error: { message: string; code?: string } | null }>): Promise<any> {
    const { data, error } = await query;
    if (error) throw new Error(`database: ${error.code ?? ""} ${error.message}`);
    return data;
  }

  // ---- keys, settings, limits ----

  async keys(): Promise<Record<string, Key>> {
    const rows = await this.get(this.db.rpc("get_user_ai_keys", { p_user_id: this.user }));
    return Object.fromEntries((rows ?? []).map((r: Row) => [r.provider, { secret: r.secret, status: r.status }]));
  }

  async settings(): Promise<Settings> {
    const row = await this.get(this.db.from("ai_settings").select("settings").eq("user_id", this.user).maybeSingle());
    return cleanSettings(row?.settings);
  }

  async saveSettings(settings: Settings): Promise<void> {
    await this.get(this.db.from("ai_settings").upsert({ user_id: this.user, settings, updated_at: new Date().toISOString() }));
    await this.get(this.db.from("ai_rests").delete().eq("user_id", this.user).eq("reason", "spend")); // the limit may be higher now
  }

  async rests(): Promise<Record<string, number>> {
    const rows = await this.get(this.db.from("ai_rests").select("route, until").eq("user_id", this.user).gt("until", new Date().toISOString()));
    return Object.fromEntries((rows ?? []).map((r: Row) => [r.route, Date.parse(r.until)]));
  }

  async rest(route: string, until: Date, reason: string): Promise<void> {
    await this.get(this.db.from("ai_rests").upsert({ user_id: this.user, route, until: until.toISOString(), reason }));
  }

  async flagKey(provider: string, message: string): Promise<void> {
    await this.get(this.db.from("user_ai_keys").update({ status: "invalid", last_error: message.slice(0, 200) })
      .eq("user_id", this.user).eq("provider", provider));
  }

  async reserve(provider: string, amount: number, limit: number): Promise<string | null> {
    return await this.get(this.db.rpc("reserve_ai_spend", { p_user_id: this.user, p_provider: provider, p_amount: amount, p_limit: limit }));
  }

  async settle(provider: string, month: string, reserved: number, actual: number, tokensIn: number, tokensOut: number): Promise<void> {
    await this.get(this.db.rpc("settle_ai_spend", {
      p_user_id: this.user, p_provider: provider, p_month: month, p_reserved: reserved, p_actual: actual,
      p_tokens_in: tokensIn, p_tokens_out: tokensOut,
    }));
  }

  async spent(): Promise<Record<string, number>> {
    const month = new Date().toISOString().slice(0, 7) + "-01";
    const rows = await this.get(this.db.from("ai_spend").select("provider, spent, reserved").eq("user_id", this.user).eq("month", month));
    return Object.fromEntries((rows ?? []).map((r: Row) => [r.provider, Number(r.spent) + Number(r.reserved)]));
  }

  // ---- saves ----

  async topics(): Promise<{ id: string; name: string; saves: number }[]> {
    const rows = await this.get(this.db.from("topics").select("id, name, note_topics(count)").eq("user_id", this.user).limit(1000));
    return (rows ?? []).map((r: Row) => ({ id: r.id, name: r.name, saves: r.note_topics?.[0]?.count ?? 0 }))
      .sort((a: { saves: number }, b: { saves: number }) => b.saves - a.saves);
  }

  async collections(): Promise<{ id: string; name: string }[]> {
    return await this.get(this.db.from("collections").select("id, name").eq("user_id", this.user).order("updated_at", { ascending: false }).limit(200)) ?? [];
  }

  async count(): Promise<number> {
    const { count, error } = await this.db.from("notes").select("id", { count: "exact", head: true }).eq("user_id", this.user).eq("status", "done");
    if (error) throw new Error(`database: ${error.message}`);
    return count ?? 0;
  }

  async searchWords(query: string, limit: number): Promise<{ id: string; rank: number }[]> {
    const rows = await this.get(this.db.rpc("search_saves", { p_user_id: this.user, p_query: query.slice(0, 500), p_limit: limit }));
    return (rows ?? []).map((r: Row) => ({ id: r.note_id, rank: Number(r.rank) || 0 }));
  }

  async searchVector(kind: "meaning" | "jina", embedding: number[], limit: number): Promise<{ id: string; similarity: number }[]> {
    const rows = await this.get(this.db.rpc(`search_saves_by_${kind}`, {
      p_user_id: this.user, p_embedding: JSON.stringify(embedding), p_limit: limit,
    }));
    return (rows ?? []).map((r: Row) => ({ id: r.note_id, similarity: r.similarity }));
  }

  async toEmbed(limit: number): Promise<{ note_id: string; facts_version: number; content: string }[]> {
    return await this.get(this.db.rpc("saves_to_embed", { p_user_id: this.user, p_limit: limit })) ?? [];
  }

  async saveVector(noteId: string, factsVersion: number, embedding: number[]): Promise<void> {
    await this.get(this.db.from("note_vectors").upsert({
      note_id: noteId, user_id: this.user, facts_version: factsVersion, embedding: JSON.stringify(embedding),
    }));
  }

  /** In the order asked for. Ids of other users, or deleted saves, simply don't come back. */
  async saves(ids: string[]): Promise<SaveRow[]> {
    if (!ids.length) return [];
    const rows = await this.get(this.db.from("notes").select(CARD).eq("user_id", this.user).eq("status", "done").in("id", ids.slice(0, 100)));
    const byId = new Map<string, SaveRow>((rows ?? []).map((r: Row) => [r.id, card(r)]));
    return ids.flatMap((id) => byId.get(id) ?? []);
  }

  async listSaves(filter: { since?: string; until?: string; collection?: string; topic?: string; oldest?: boolean }, limit: number): Promise<SaveRow[]> {
    let select = CARD;
    if (filter.collection) select += ", in_collection:note_collections!inner(collection_id)";
    if (filter.topic) select += ", in_topic:note_topics!inner(topic_id)";
    let query = this.db.from("notes").select(select).eq("user_id", this.user).eq("status", "done");
    if (filter.since) query = query.gte("created_at", filter.since);
    if (filter.until) query = query.lt("created_at", filter.until);
    if (filter.collection) query = query.eq("in_collection.collection_id", filter.collection);
    if (filter.topic) query = query.eq("in_topic.topic_id", filter.topic);
    return (await this.get(query.order("created_at", { ascending: !!filter.oldest }).limit(limit)) ?? []).map(card);
  }

  async save(id: string): Promise<FullSave | null> {
    const row = await this.get(this.db.from("notes").select(FULL).eq("user_id", this.user).eq("id", id).eq("status", "done").maybeSingle());
    if (!row) return null;
    return {
      ...card(row),
      key_points: row.key_points ?? [], visible_text: row.visible_text ?? [], transcript: row.transcript ?? [],
      caption: String(row.metadata?.description ?? ""),
      frames: (row.note_frames ?? []).map((f: Row) => ({ at: f.timestamp_seconds ?? 0, text: f.ocr_text ?? "", scene: f.description ?? "", url: f.public_url }))
        .sort((a: { at: number }, b: { at: number }) => a.at - b.at),
      facts: (row.note_facts ?? []).sort((a: Row, b: Row) => a.position - b.position)
        .map((f: Row) => ({ kind: f.kind, name: f.name, detail: f.detail, source: f.source, at: f.timestamp_seconds })),
    };
  }

  async withTodos(limit = 1000): Promise<SaveRow[]> {
    const rows = await this.get(this.db.from("notes").select(CARD).eq("user_id", this.user).eq("status", "done")
      .neq("next_actions", "[]").order("created_at", { ascending: false }).limit(limit));
    return (rows ?? []).map(card);
  }

  async collectFacts(topicIds: string[], kinds: string[] | null, query: string | null): Promise<{ note_id: string; title: string; upgraded: boolean; facts: Fact[] }[]> {
    return await this.get(this.db.rpc("collect_facts", { p_user_id: this.user, p_topic_ids: topicIds, p_kinds: kinds, p_query: query }).limit(1000)) ?? [];
  }

  // ---- facts about the user ----

  async memories(): Promise<Memory[]> {
    const today = new Date(Date.now() - 24 * 3600_000).toISOString().slice(0, 10); // a day's grace for time zones
    return await this.get(this.db.from("memory_items").select("id, text, source, expires_on").eq("user_id", this.user)
      .or(`expires_on.is.null,expires_on.gte.${today}`).order("created_at", { ascending: false }).limit(MAX_MEMORIES)) ?? [];
  }

  /** null when the same fact is already there. */
  async addMemory(text: string, source: "user" | "chat", expires: string | null = null): Promise<Memory | null> {
    const { data, error } = await this.db.from("memory_items").insert({ user_id: this.user, text, source, expires_on: expires })
      .select("id, text, source, expires_on").single();
    if (error?.code === "23505") return null;
    if (error) throw new Error(`database: ${error.message}`);
    return data as Memory;
  }

  async editMemory(id: string, text: string): Promise<boolean> {
    const rows = await this.get(this.db.from("memory_items").update({ text, source: "user" }).eq("user_id", this.user).eq("id", id).select("id"));
    return (rows ?? []).length > 0;
  }

  async deleteMemory(id: string): Promise<void> {
    await this.get(this.db.from("memory_items").delete().eq("user_id", this.user).eq("id", id));
  }

  async clearMemories(): Promise<void> {
    await this.get(this.db.from("memory_items").delete().eq("user_id", this.user));
  }

  // ---- chats ----

  async chats(): Promise<Row[]> {
    return await this.get(this.db.from("chats").select("id, title, pinned, created_at, updated_at").eq("user_id", this.user)
      .is("deleted_at", null).order("updated_at", { ascending: false }).limit(100)) ?? [];
  }

  async messages(chatId: string, limit = 100): Promise<Message[]> {
    const rows = await this.get(this.db.from("chat_messages").select("id, chat_id, role, reply_to, text, data, created_at")
      .eq("user_id", this.user).eq("chat_id", chatId).order("created_at", { ascending: false }).limit(limit));
    return (rows ?? []).reverse();
  }

  async answerTo(questionId: string): Promise<Message | null> {
    return await this.get(this.db.from("chat_messages").select("id, chat_id, role, reply_to, text, data, created_at")
      .eq("user_id", this.user).eq("reply_to", questionId).maybeSingle());
  }

  async questionsToday(): Promise<number> {
    const { count, error } = await this.db.from("chat_messages").select("id", { count: "exact", head: true })
      .eq("user_id", this.user).eq("role", "user").gt("created_at", new Date(Date.now() - 24 * 3600_000).toISOString());
    if (error) throw new Error(`database: ${error.message}`);
    return count ?? 0;
  }

  /** false: this question is already there (sent twice), or its ids belong to someone else. */
  async addQuestion(chatId: string, id: string, text: string, data: Row): Promise<boolean> {
    const { error } = await this.db.from("chats").insert({ id: chatId, user_id: this.user, title: text.slice(0, 80) });
    if (error && error.code !== "23505") throw new Error(`database: ${error.message}`);
    const mine = await this.get(this.db.from("chats").select("id, deleted_at").eq("id", chatId).eq("user_id", this.user).maybeSingle());
    if (!mine) return false;
    // Deleted on another device while this one was offline: asking in it brings it back.
    if (mine.deleted_at) await this.get(this.db.from("chats").update({ deleted_at: null, title: text.slice(0, 80) }).eq("id", chatId).eq("user_id", this.user));
    const added = await this.db.from("chat_messages").insert({ id, chat_id: chatId, user_id: this.user, role: "user", text, data });
    if (added.error?.code === "23505") return false;
    if (added.error) throw new Error(`database: ${added.error.message}`);
    return true;
  }

  async question(id: string): Promise<Message | null> {
    return await this.get(this.db.from("chat_messages").select("id, chat_id, role, reply_to, text, data, created_at")
      .eq("user_id", this.user).eq("id", id).eq("role", "user").maybeSingle());
  }

  async addAnswer(chatId: string, questionId: string, text: string, data: Row): Promise<Message> {
    const row = await this.get(this.db.from("chat_messages").insert({
      chat_id: chatId, user_id: this.user, role: "assistant", reply_to: questionId, text, data,
    }).select("id, chat_id, role, reply_to, text, data, created_at").single());
    await this.get(this.db.from("chats").update({ updated_at: new Date().toISOString() }).eq("user_id", this.user).eq("id", chatId));
    return row;
  }

  /**
   * A question that got no answer is taken back, so trying again isn't "sent twice". The chat stays:
   * the phone still shows the question, and lists only chats with messages.
   */
  async dropQuestion(_chatId: string, id: string): Promise<void> {
    await this.get(this.db.from("chat_messages").delete().eq("user_id", this.user).eq("id", id));
  }

  /** Empties the chat and keeps a marker, so the user's other devices drop it too. null: every chat. */
  async deleteChat(id: string | null): Promise<void> {
    const gone = { deleted_at: new Date().toISOString(), title: "", pinned: false };
    const chats = this.db.from("chats").update(gone).eq("user_id", this.user).is("deleted_at", null);
    await this.get(id ? chats.eq("id", id) : chats);
    const messages = this.db.from("chat_messages").delete().eq("user_id", this.user);
    await this.get(id ? messages.eq("chat_id", id) : messages);
  }

  async renameChat(id: string, title: string): Promise<void> {
    await this.get(this.db.from("chats").update({ title }).eq("user_id", this.user).eq("id", id).is("deleted_at", null));
  }

  async pinChat(id: string, pinned: boolean): Promise<void> {
    await this.get(this.db.from("chats").update({ pinned }).eq("user_id", this.user).eq("id", id).is("deleted_at", null));
  }

  /** Everything after the cursor, oldest first. A cursor is opaque to devices: "xid:id". */
  async changes(cursor: string | null, limit: number): Promise<Changes> {
    const [xid, id] = /^\d+:[0-9a-f-]{36}$/.test(cursor ?? "") ? cursor!.split(":") : ["0", ZERO];
    const feed = await this.get(this.db.rpc("chat_changes", { p_user_id: this.user, p_xid: xid, p_id: id, p_limit: limit }));
    const rows: Row[] = feed.rows ?? [];
    const more = rows.length > limit;
    const kept = rows.slice(0, limit);
    const last = kept.at(-1);
    // Past the end: start the next time from what had settled, never from before the cursor.
    const next = more && last ? `${last.xid}:${last.id}` : BigInt(feed.horizon) > BigInt(xid) ? `${feed.horizon}:${ZERO}` : `${xid}:${id}`;
    return {
      chats: kept.filter((r) => r.kind === "chat").map((r) => r.row),
      messages: kept.filter((r) => r.kind === "message").map((r) => r.row),
      cursor: next,
      more,
    };
  }

  /** Questions and answers in earlier chats that mention these words, newest first, each with its other half. */
  async searchChats(terms: string[], limit: number): Promise<{ title: string; created_at: string; question: string; answer: string }[]> {
    const safe = terms.map((t) => t.replace(/[^\p{L}\p{N}]/gu, "")).filter((t) => t.length > 1).slice(0, 4);
    if (!safe.length) return [];
    const rows = await this.get(this.db.from("chat_messages").select("id, chat_id, role, reply_to, text, data, created_at, chats!inner(title, deleted_at)")
      .eq("user_id", this.user).is("chats.deleted_at", null).or(safe.map((t) => `text.ilike.%${t}%`).join(","))
      .order("created_at", { ascending: false }).limit(limit));
    const found: Row[] = rows ?? [];
    const questionIds = [...new Set(found.map((r) => r.role === "user" ? r.id : r.reply_to).filter(Boolean))];
    if (!questionIds.length) return [];
    const [questions, answers] = await Promise.all([
      this.get(this.db.from("chat_messages").select("id, text").eq("user_id", this.user).in("id", questionIds)),
      this.get(this.db.from("chat_messages").select("reply_to, text").eq("user_id", this.user).in("reply_to", questionIds)),
    ]);
    const asked = new Map<string, string>((questions ?? []).map((r: Row) => [r.id, r.text]));
    const said = new Map<string, string>((answers ?? []).map((r: Row) => [r.reply_to, r.text]));
    return questionIds.map((id) => {
      const first = found.find((r) => (r.role === "user" ? r.id : r.reply_to) === id)!;
      return { title: first.chats?.title ?? "", created_at: first.created_at, question: asked.get(id) ?? "", answer: said.get(id) ?? "" };
    });
  }
}
