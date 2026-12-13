"use client";

import { useCallback, useEffect, useMemo, useRef, useState } from "react";
import { useRouter } from "next/navigation";
import { toast } from "sonner";
import { ArrowLeft, Ellipsis, MessageCirclePlus, Pencil, Pin, PinOff, Search, Trash2 } from "lucide-react";
import { errorMessage } from "@/lib/api";
import { useVault } from "@/lib/vault";
import { askOnce, ChatError, ChatUnavailable, syncPage } from "@/lib/chat/api";
import { carryOut, deleteSave, undo as undoAction } from "@/lib/chat/actions";
import { uuid } from "@/lib/chat/ids";
import { drop, dropMessages, getMeta, loadAll, put, setMeta, wipeChats } from "@/lib/chat/store";
import type { Chat, ChatAction, ChatMessage, ChatOp, Outcome } from "@/lib/chat/types";
import { Thumb } from "@/components/NoteCover";
import Thread, { type Live } from "./Thread";

const GIVE_UP_MS = 150_000; // the server stops at 100 s
const DAY = 86_400_000;

/** IndexedDB may be missing (private windows in some browsers): then the copy lives in memory only. */
async function safe<T>(work: () => Promise<T>): Promise<T | undefined> {
  try { return await work(); } catch { return undefined; }
}

const sleep = (ms: number) => new Promise((r) => setTimeout(r, ms));
const byTime = (a: ChatMessage, b: ChatMessage) =>
  a.created_at.localeCompare(b.created_at) || (a.role === b.role ? 0 : a.role === "user" ? -1 : 1);

function dayGroup(iso: string, now: number) {
  const startOfToday = new Date(now); startOfToday.setHours(0, 0, 0, 0);
  const t = Date.parse(iso);
  if (t >= startOfToday.getTime()) return "Today";
  if (t >= startOfToday.getTime() - DAY) return "Yesterday";
  if (t >= startOfToday.getTime() - 7 * DAY) return "Last week";
  return "Earlier";
}

export default function AskPage({ chat: chatParam, question, noteId }: { chat: string; question: string; noteId: string }) {
  const v = useVault();
  const router = useRouter();
  const [chats, setChats] = useState<Chat[]>([]);
  const [messages, setMessages] = useState<ChatMessage[]>([]);
  const [loaded, setLoaded] = useState(false);
  const [status, setStatus] = useState<"ok" | "unavailable" | "offline" | "error">("ok");
  const [current, setCurrent] = useState<string | null>(chatParam || null);
  const [composing, setComposing] = useState(Boolean(question || noteId));
  const [aboutNote, setAboutNote] = useState(noteId);
  const [live, setLive] = useState<Live | null>(null);
  const [outcomes, setOutcomes] = useState<Record<string, Outcome>>({});
  const [filter, setFilter] = useState("");
  const [menuFor, setMenuFor] = useState<string | null>(null);
  const [renaming, setRenaming] = useState<{ id: string; draft: string } | null>(null);

  const chatsRef = useRef(chats);
  const messagesRef = useRef(messages);
  const outcomesRef = useRef(outcomes);
  const liveRef = useRef(live);
  useEffect(() => { chatsRef.current = chats; }, [chats]);
  useEffect(() => { messagesRef.current = messages; }, [messages]);
  useEffect(() => { outcomesRef.current = outcomes; }, [outcomes]);
  useEffect(() => { liveRef.current = live; }, [live]);
  const asked = useRef(new Set<string>());
  const ops = useRef<ChatOp[]>([]);
  const running = useRef(new Set<string>());
  const notesRef = useRef(v.notes);
  useEffect(() => { notesRef.current = v.notes; }, [v.notes]);
  const tokenRef = useRef(v.token);
  useEffect(() => { tokenRef.current = v.token; }, [v.token]);

  // ── Local copy ──────────────────────────────────────────────────────────────

  const upsertChats = useCallback((list: Chat[]) => {
    if (!list.length) return;
    setChats((prev) => {
      const map = new Map(prev.map((c) => [c.id, c] as const));
      list.forEach((c) => map.set(c.id, { ...map.get(c.id), ...c }));
      return [...map.values()];
    });
    safe(() => put(list, []));
  }, []);

  const upsertMessages = useCallback((list: ChatMessage[]) => {
    if (!list.length) return;
    setMessages((prev) => {
      const map = new Map(prev.map((m) => [m.id, m] as const));
      list.forEach((m) => map.set(m.id, m));
      return [...map.values()];
    });
    safe(() => put([], list));
  }, []);

  const patchMessage = useCallback((id: string, fields: Partial<ChatMessage>) => {
    const m = messagesRef.current.find((x) => x.id === id);
    if (m) upsertMessages([{ ...m, ...fields }]);
  }, [upsertMessages]);

  const setOutcome = useCallback((key: string, o: Outcome) => {
    setOutcomes((prev) => {
      const next = { ...prev, [key]: o };
      outcomesRef.current = next;
      safe(() => setMeta("outcomes", next));
      return next;
    });
  }, []);

  /** Changes made here and not yet sent stay on screen over what the server last said. */
  const rebase = useCallback((list: Chat[]) => {
    let out = list;
    for (const op of ops.current) {
      if (op.type === "delete") out = out.filter((c) => c.id !== op.chat_id);
      else out = out.map((c) => (c.id !== op.chat_id ? c : op.type === "rename" ? { ...c, title: op.title } : { ...c, pinned: op.pinned }));
    }
    return out;
  }, []);

  // ── Answers' actions ──────────────────────────────────────────────────────────

  const runActions = useCallback(async (m: ChatMessage) => {
    const actions = (Array.isArray(m.data?.actions) ? m.data.actions : []) as ChatAction[];
    if (!actions.length || running.current.has(m.id) || !m.reply_to || !asked.current.has(m.reply_to)) return;
    running.current.add(m.id);
    let changed = false;
    try {
      for (const a of actions) {
        const key = `${m.id}:${a.id}`;
        if (outcomesRef.current[key]) continue;
        let o: Outcome;
        try {
          o = await carryOut(tokenRef.current, m.id, a, notesRef.current.find((n) => n.id === a.note_id));
        } catch (e) {
          o = { s: "failed", why: errorMessage(e, "Couldn’t do this. Try again.") };
        }
        if (o.s === "done") changed = true;
        setOutcome(key, o);
      }
    } finally {
      running.current.delete(m.id);
    }
    if (changed) { v.refreshNotes(true); v.refreshCollections(); v.refreshRecap(); }
  }, [setOutcome, v]);

  // ── Sync ──────────────────────────────────────────────────────────────────────

  const syncing = useRef(false);
  const again = useRef(false);
  const sync = useCallback(async () => {
    const token = tokenRef.current;
    if (!token) return;
    if (syncing.current) { again.current = true; return; }
    syncing.current = true;
    try {
      let since = (await safe(() => getMeta<string>("cursor"))) ?? null;
      for (let page = 0; page < 100; page++) {
        const batch = ops.current.slice(0, 100);
        const res = await syncPage(token, since, batch);
        if (batch.length) {
          const sent = new Set(batch.map((o) => o.id));
          ops.current = ops.current.filter((o) => !sent.has(o.id));
          safe(() => setMeta("ops", ops.current));
        }
        const dead = res.chats.filter((c) => c.deleted).map((c) => c.id);
        const alive = res.chats.filter((c) => !c.deleted).map((c) => ({ ...c, focus: Array.isArray(c.focus) ? c.focus : [] }));
        setChats((prev) => {
          const map = new Map(prev.map((c) => [c.id, c] as const));
          dead.forEach((id) => map.delete(id));
          alive.forEach((c) => map.set(c.id, c));
          return rebase([...map.values()]);
        });
        const deadSet = new Set(dead);
        const fresh = res.messages.filter((m) => !deadSet.has(m.chat_id));
        setMessages((prev) => {
          const map = new Map(prev.filter((m) => !deadSet.has(m.chat_id)).map((m) => [m.id, m] as const));
          fresh.forEach((m) => map.set(m.id, m));
          return [...map.values()];
        });
        await safe(() => put(alive, fresh));
        await safe(() => drop(dead));
        fresh.filter((m) => m.role === "assistant").forEach((m) => { runActions(m); });
        since = res.cursor;
        await safe(() => setMeta("cursor", since));
        if (!res.more && !ops.current.length) break;
      }
      setStatus("ok");
    } catch (e) {
      if (e instanceof ChatUnavailable) setStatus("unavailable");
      else if (e instanceof ChatError && e.code === "offline") setStatus("offline");
      else setStatus("error");
    } finally {
      syncing.current = false;
      if (again.current) { again.current = false; sync(); }
    }
  }, [rebase, runActions]);

  const queueOp = useCallback((op: ChatOp) => {
    ops.current = [...ops.current, op];
    safe(() => setMeta("ops", ops.current));
    sync();
  }, [sync]);

  // Open: the copy on this browser first, then what changed on the account.
  const started = useRef(false);
  useEffect(() => {
    if (!v.token || started.current) return;
    started.current = true;
    (async () => {
      const owner = await safe(() => getMeta<string>("user"));
      if (owner && owner !== v.user.id) await safe(wipeChats);
      await safe(() => setMeta("user", v.user.id));
      const data = await safe(loadAll);
      if (data) {
        setChats(data.chats.filter((c) => !c.deleted));
        setMessages(data.messages);
      }
      setOutcomes((await safe(() => getMeta<Record<string, Outcome>>("outcomes"))) ?? {});
      asked.current = new Set((await safe(() => getMeta<string[]>("asked"))) ?? []);
      ops.current = (await safe(() => getMeta<ChatOp[]>("ops"))) ?? [];
      setLoaded(true);
      sync();
    })();
  }, [v.token, v.user.id, sync]);

  // Coming back to the tab: pick up chats asked on the phone meanwhile.
  useEffect(() => {
    function onVisible() { if (document.visibilityState === "visible") sync(); }
    document.addEventListener("visibilitychange", onVisible);
    return () => document.removeEventListener("visibilitychange", onVisible);
  }, [sync]);

  // ── Asking ────────────────────────────────────────────────────────────────────

  const select = useCallback((id: string | null) => {
    setCurrent(id);
    setMenuFor(null);
    if (id) { setComposing(false); setAboutNote(""); }
    router.replace(id ? `/ask?chat=${encodeURIComponent(id)}` : "/ask", { scroll: false });
  }, [router]);

  const run = useCallback(async (q: ChatMessage) => {
    const token = tokenRef.current;
    const until = Date.now() + GIVE_UP_MS;
    const fail = (why: ChatMessage["why"]) => { patchMessage(q.id, { state: "failed", why }); setLive(null); };
    patchMessage(q.id, { state: "asking", why: undefined });
    setLive({ questionId: q.id, chatId: q.chat_id, status: "Thinking…", text: "" });
    const zone = Intl.DateTimeFormat().resolvedOptions().timeZone || "UTC";
    const noteId = typeof q.data?.note_id === "string" ? q.data.note_id : undefined;
    while (true) {
      try {
        const end = await askOnce(token, { id: q.id, chat_id: q.chat_id, text: q.text, zone, ...(noteId ? { note_id: noteId } : {}) }, (e) => {
          setLive((l) => {
            if (!l || l.questionId !== q.id) return l;
            if (e.type === "status") return { ...l, status: e.text };
            if (e.type === "text") return { ...l, text: l.text + e.delta };
            if (e.type === "reset") return { ...l, text: "" };
            return l;
          });
        });
        if (end?.type === "done") {
          const answer = end.message;
          patchMessage(q.id, { state: undefined, why: undefined });
          upsertMessages([answer]);
          const chat = chatsRef.current.find((c) => c.id === q.chat_id);
          if (chat) upsertChats([{ ...chat, updated_at: answer.created_at ?? new Date().toISOString() }]);
          setLive(null);
          runActions(answer);
          // The title, what the chat is about and the next questions are written just after.
          window.setTimeout(sync, 4000);
          window.setTimeout(sync, 12000);
          return;
        }
        if (end?.type === "error") { fail({ code: end.code, message: end.message, retry_at: end.retry_at }); return; }
        // The line dropped: the server goes on writing. Ask again with the same id for what it wrote.
      } catch (e) {
        if (e instanceof ChatUnavailable) {
          setStatus("unavailable");
          fail({ code: "off", message: "Chat isn’t on the website yet. You can ask in the Android app for now.", retry_at: null });
          return;
        }
        if (e instanceof ChatError && (e.code === "offline" || (e.code !== "busy" && e.status < 500))) {
          fail({ code: e.code, message: e.message, retry_at: e.retryAt });
          return;
        }
      }
      if (Date.now() > until) { fail({ code: "failed", message: "The answer didn’t come through. Try again.", retry_at: null }); return; }
      setLive((l) => (l ? { ...l, status: "Reconnecting…", text: "" } : l));
      await sleep(3000);
    }
  }, [patchMessage, upsertMessages, upsertChats, runActions, sync]);

  const send = useCallback(async (raw: string, inChat?: string | null) => {
    const text = raw.trim();
    if (!text || liveRef.current || !tokenRef.current) return;
    const chatId = inChat ?? uuid();
    const now = new Date().toISOString();
    const existing = chatsRef.current.find((c) => c.id === chatId);
    const note = aboutNote ? notesRef.current.find((n) => n.id === aboutNote) : undefined;
    const first = !existing;
    upsertChats([existing ? { ...existing, updated_at: now } : {
      id: chatId, title: text.slice(0, 120), pinned: false, created_at: now, updated_at: now,
      focus: aboutNote ? [{ id: aboutNote, title: note?.title ?? "" }] : [],
    }]);
    const q: ChatMessage = {
      id: uuid(), chat_id: chatId, role: "user", reply_to: null, text, created_at: now, state: "asking",
      data: first && aboutNote ? { note_id: aboutNote } : {},
    };
    upsertMessages([q]);
    asked.current.add(q.id);
    safe(() => setMeta("asked", [...asked.current].slice(-500)));
    select(chatId);
    await run(q);
  }, [aboutNote, upsertChats, upsertMessages, select, run]);

  // Arrived with a question (the Ask bar on Home) or from a save ("Ask about this save").
  const handledQuestion = useRef(false);
  useEffect(() => {
    if (!loaded || handledQuestion.current || !question.trim()) return;
    handledQuestion.current = true;
    send(question, null);
  }, [loaded, question, send]);

  useEffect(() => {
    if (chatParam && chatParam !== current) { setCurrent(chatParam); setComposing(false); }
    // Only when the address changes (the back button).
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [chatParam]);

  function newChat() {
    setAboutNote("");
    setComposing(true);
    select(null);
    window.setTimeout(() => document.getElementById("ask-input")?.focus(), 0);
  }

  // ── Earlier chats: rename, pin, delete ───────────────────────────────────────

  function rename(id: string, title: string) {
    const t = title.trim().replace(/\s+/g, " ").slice(0, 120);
    setRenaming(null);
    const chat = chatsRef.current.find((c) => c.id === id);
    if (!chat || !t || t === chat.title) return;
    upsertChats([{ ...chat, title: t }]);
    queueOp({ id: uuid(), type: "rename", chat_id: id, title: t });
  }

  function pin(id: string, pinned: boolean) {
    setMenuFor(null);
    const chat = chatsRef.current.find((c) => c.id === id);
    if (!chat) return;
    upsertChats([{ ...chat, pinned }]);
    queueOp({ id: uuid(), type: "pin", chat_id: id, pinned });
  }

  function remove(id: string) {
    setMenuFor(null);
    const chat = chatsRef.current.find((c) => c.id === id);
    if (!chat || !confirm(`Delete the chat “${chat.title}”? It goes from every device.`)) return;
    setChats((prev) => prev.filter((c) => c.id !== id));
    const gone = messagesRef.current.filter((m) => m.chat_id === id).map((m) => m.id);
    setMessages((prev) => prev.filter((m) => m.chat_id !== id));
    safe(() => drop([id]));
    safe(() => dropMessages(gone));
    queueOp({ id: uuid(), type: "delete", chat_id: id });
    if (current === id) select(null);
    toast("Chat deleted");
  }

  // ── Actions in an answer ────────────────────────────────────────────────────────

  async function undo(m: ChatMessage, a: ChatAction) {
    const key = `${m.id}:${a.id}`;
    const o = outcomesRef.current[key];
    if (!o) return;
    try {
      await undoAction(v.token, a, o);
      setOutcome(key, { ...o, s: "undone" });
      v.refreshNotes(true); v.refreshCollections(); v.refreshRecap();
    } catch (e) {
      toast.error(errorMessage(e, "Couldn’t undo that. Try again."));
    }
  }

  async function retryAction(m: ChatMessage, a: ChatAction) {
    const key = `${m.id}:${a.id}`;
    try {
      const o = await carryOut(v.token, m.id, a, v.notes.find((n) => n.id === a.note_id));
      setOutcome(key, o);
      if (o.s === "done") { v.refreshNotes(true); v.refreshCollections(); }
    } catch (e) {
      toast.error(errorMessage(e, "Couldn’t do this. Try again."));
    }
  }

  async function confirmDelete(m: ChatMessage, a: ChatAction) {
    if (!confirm(`Delete “${a.title || "this save"}”? This can’t be undone.`)) return;
    try {
      const o = await deleteSave(v.token, m.id, a);
      setOutcome(`${m.id}:${a.id}`, o);
      if (o.s === "deleted") { v.refreshNotes(true); v.refreshRecap(); toast("Save deleted"); }
    } catch (e) {
      toast.error(errorMessage(e, "Couldn’t delete it. Try again."));
    }
  }

  // ── What's on screen ─────────────────────────────────────────────────────────

  const byChat = useMemo(() => {
    const map = new Map<string, ChatMessage[]>();
    for (const m of messages) {
      const list = map.get(m.chat_id) ?? [];
      list.push(m);
      map.set(m.chat_id, list);
    }
    map.forEach((list) => list.sort(byTime));
    return map;
  }, [messages]);

  const now = Date.now();
  const needle = filter.trim().toLowerCase();
  const listed = chats
    .filter((c) => !needle || c.title.toLowerCase().includes(needle)
      || (byChat.get(c.id) ?? []).some((m) => m.text.toLowerCase().includes(needle)))
    .sort((a, b) => b.updated_at.localeCompare(a.updated_at));
  const groups: [string, Chat[]][] = [];
  for (const c of listed) {
    const name = c.pinned ? "Pinned" : dayGroup(c.updated_at, now);
    const g = groups.find(([n]) => n === name);
    if (g) g[1].push(c); else groups.push([name, [c]]);
  }
  const order = ["Pinned", "Today", "Yesterday", "Last week", "Earlier"];
  groups.sort((a, b) => order.indexOf(a[0]) - order.indexOf(b[0]));

  const chat = current ? chats.find((c) => c.id === current) ?? null : null;
  const thread = current ? byChat.get(current) ?? [] : [];
  const reading = Boolean(current || composing);

  function coverFor(c: Chat) {
    const id = c.focus?.[0]?.id
      ?? ((byChat.get(c.id) ?? []).findLast((m) => m.role === "assistant")?.data?.saves as { id: string }[] | undefined)?.[0]?.id;
    return id ? v.notes.find((n) => n.id === id) : undefined;
  }

  return (
    <div className={`talks${reading ? " reading" : ""}`}>
      <aside aria-label="Earlier chats">
        <button type="button" className="pill text-ink" onClick={newChat}>
          <MessageCirclePlus className="size-5" aria-hidden="true" />New chat
        </button>
        <label className="find h-10 mt-4">
          <Search className="size-4 flex-none" aria-hidden="true" />
          <input type="search" value={filter} onChange={(e) => setFilter(e.target.value)} placeholder="Search your chats" aria-label="Search your chats" />
        </label>
        {!loaded ? (
          <div className="space-y-2 mt-6" aria-busy="true">{[0, 1, 2].map((i) => <div key={i} className="pulse h-14 rounded-xl" />)}</div>
        ) : groups.length === 0 ? (
          <p className="none">{needle ? "No chat mentions that." : "Your chats will be here, on every device."}</p>
        ) : groups.map(([name, list]) => (
          <div key={name}>
            <h2 className="day">{name}</h2>
            {list.map((c) => {
              const last = (byChat.get(c.id) ?? []).at(-1);
              if (renaming?.id === c.id) {
                return (
                  <form key={c.id} className="flex gap-1 py-2" onSubmit={(e) => { e.preventDefault(); rename(c.id, renaming.draft); }}>
                    <input autoFocus value={renaming.draft} maxLength={120} aria-label="New name for the chat" className="field h-10 text-sm"
                      onChange={(e) => setRenaming({ id: c.id, draft: e.target.value })}
                      onKeyDown={(e) => { if (e.key === "Escape") setRenaming(null); }}
                      onBlur={() => rename(c.id, renaming.draft)} />
                  </form>
                );
              }
              return (
                <div key={c.id} className="past-row">
                  <button type="button" className="past" aria-current={c.id === current ? "page" : undefined} onClick={() => select(c.id)}>
                    <span className="w">
                      <b>{c.title || "New chat"}</b>
                      <span>{last?.text ?? ""}</span>
                    </span>
                    <Thumb note={coverFor(c)} />
                  </button>
                  <button type="button" className="more" aria-label={`More for “${c.title}”`} aria-haspopup="menu"
                    aria-expanded={menuFor === c.id} onClick={() => setMenuFor((m) => (m === c.id ? null : c.id))}>
                    <Ellipsis className="size-4" aria-hidden="true" />
                  </button>
                  {menuFor === c.id && (
                    <ChatMenu onClose={() => setMenuFor(null)}>
                      <button type="button" role="menuitem" onClick={() => { setMenuFor(null); setRenaming({ id: c.id, draft: c.title }); }}>
                        <Pencil className="size-4 text-dim" aria-hidden="true" />Rename
                      </button>
                      <button type="button" role="menuitem" onClick={() => pin(c.id, !c.pinned)}>
                        {c.pinned ? <PinOff className="size-4 text-dim" aria-hidden="true" /> : <Pin className="size-4 text-dim" aria-hidden="true" />}
                        {c.pinned ? "Unpin" : "Pin to the top"}
                      </button>
                      <button type="button" role="menuitem" onClick={() => remove(c.id)} className="!text-danger">
                        <Trash2 className="size-4" aria-hidden="true" />Delete
                      </button>
                    </ChatMenu>
                  )}
                </div>
              );
            })}
          </div>
        ))}
      </aside>

      <section className="chat" aria-label={chat ? chat.title : "New chat"}>
        <button type="button" className="back quiet text-sm mb-3" onClick={() => { setComposing(false); select(null); }}>
          <ArrowLeft className="size-4" aria-hidden="true" />All chats
        </button>
        {status === "unavailable" && (
          <div className="note-line mb-4 flex-wrap">
            <span className="flex-1 min-w-[200px]">Chat isn’t on the website yet. It works in the Android app now, and it’s on its way here.</span>
            <button type="button" className="soft" onClick={() => sync()}>Check again</button>
          </div>
        )}
        {status === "offline" && <p className="note-line mb-4">You’re offline. Your chats are here to read; asking needs the internet.</p>}
        <Thread
          chat={chat}
          messages={thread}
          aboutNote={!chat ? aboutNote : ""}
          live={live && live.chatId === current ? live : null}
          busy={Boolean(live)}
          outcomes={outcomes}
          onSend={(text) => send(text, current)}
          onRetry={(q) => run(q)}
          onUndo={undo}
          onRetryAction={retryAction}
          onDelete={confirmDelete}
        />
      </section>
    </div>
  );
}

function ChatMenu({ children, onClose }: { children: React.ReactNode; onClose: () => void }) {
  const box = useRef<HTMLDivElement>(null);
  useEffect(() => {
    box.current?.querySelector("button")?.focus();
    function away(e: PointerEvent) { if (box.current && !box.current.contains(e.target as Node) && !(e.target as HTMLElement).closest?.(".more")) onClose(); }
    function key(e: KeyboardEvent) { if (e.key === "Escape") onClose(); }
    document.addEventListener("pointerdown", away, true);
    document.addEventListener("keydown", key);
    return () => { document.removeEventListener("pointerdown", away, true); document.removeEventListener("keydown", key); };
  }, [onClose]);
  return <div ref={box} className="menu right-0 top-full" role="menu">{children}</div>;
}
