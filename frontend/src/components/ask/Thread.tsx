"use client";

import { useEffect, useRef, useState } from "react";
import Link from "next/link";
import {
  ArrowUp, Bell, CircleCheck, CornerDownRight, ExternalLink, Folder, ListTodo, Loader2, RotateCcw, Sparkles, Trash2,
} from "lucide-react";
import { useVault } from "@/lib/vault";
import type { Chat, ChatAction, ChatMessage, Outcome } from "@/lib/chat/types";
import { Thumb } from "@/components/NoteCover";
import AnswerText, { liveText } from "./AnswerText";

export interface Live { questionId: string; chatId: string; status: string; text: string }

type SaveRef = { id: string; title?: string; platform?: string };

const STARTERS = [
  "What should I try this weekend?",
  "What did I save this week?",
  "Which saves haven’t I opened yet?",
];

function list<T>(v: unknown): T[] {
  return Array.isArray(v) ? (v as T[]) : [];
}

function actionIcon(type: string) {
  const c = "size-5";
  if (type === "delete") return <Trash2 className={c} aria-hidden="true" />;
  if (type === "remind") return <Bell className={c} aria-hidden="true" />;
  if (type === "collection_add" || type === "collection_remove") return <Folder className={c} aria-hidden="true" />;
  if (type === "action_add") return <ListTodo className={c} aria-hidden="true" />;
  if (type === "remember" || type === "forget") return <Sparkles className={c} aria-hidden="true" />;
  return <CircleCheck className={c} aria-hidden="true" />;
}

export default function Thread({
  chat, messages, aboutNote, live, busy, outcomes, onSend, onRetry, onUndo, onRetryAction, onDelete,
}: {
  chat: Chat | null;
  messages: ChatMessage[];
  aboutNote: string;
  live: Live | null;
  busy: boolean;
  outcomes: Record<string, Outcome>;
  onSend: (text: string) => void;
  onRetry: (q: ChatMessage) => void;
  onUndo: (m: ChatMessage, a: ChatAction) => Promise<void>;
  onRetryAction: (m: ChatMessage, a: ChatAction) => Promise<void>;
  onDelete: (m: ChatMessage, a: ChatAction) => Promise<void>;
}) {
  const { notes } = useVault();
  const [draft, setDraft] = useState("");
  const [working, setWorking] = useState<string | null>(null);
  const end = useRef<HTMLDivElement>(null);
  const input = useRef<HTMLTextAreaElement>(null);
  const note = (id: string) => notes.find((n) => n.id === id);

  const answered = new Set(messages.filter((m) => m.role === "assistant").map((m) => m.reply_to));
  const lastAnswer = messages.findLast((m) => m.role === "assistant");
  const next = live || busy ? [] : list<string>(lastAnswer?.data?.next).filter((q) => typeof q === "string" && q.trim()).slice(0, 3);

  useEffect(() => {
    end.current?.scrollIntoView({ block: "end" });
  }, [messages.length, live?.text, chat?.id]);

  function submit(text = draft) {
    if (!text.trim() || busy) return;
    onSend(text);
    setDraft("");
  }

  async function press(key: string, work: () => Promise<void>) {
    setWorking(key);
    try { await work(); } finally { setWorking(null); }
  }

  // What the chat is about: the saves it was started from, or the save it's about to be about.
  const focus = chat ? chat.focus ?? [] : aboutNote ? [{ id: aboutNote, title: note(aboutNote)?.title ?? "This save" }] : [];

  function actionCard(m: ChatMessage, a: ChatAction) {
    const key = `${m.id}:${a.id}`;
    const o = outcomes[key];
    const mine = Boolean(o) || Boolean(m.reply_to && messages.some((q) => q.id === m.reply_to && q.state !== undefined));
    const pressing = working === key;
    let detail: React.ReactNode = a.title ? <span>{a.title}</span> : null;
    let button: React.ReactNode = null;
    let gone = false;
    if (o?.s === "done") {
      button = (
        <button type="button" disabled={pressing} onClick={() => press(key, () => onUndo(m, a))}>
          {pressing ? <Loader2 className="size-4 spin" aria-label="Undoing" /> : "Undo"}
        </button>
      );
    } else if (o?.s === "undone") {
      gone = true;
      detail = <span>Undone</span>;
    } else if (o?.s === "deleted") {
      gone = true;
      detail = <span>Deleted</span>;
    } else if (o?.s === "failed") {
      detail = <span>{o.why ?? "This didn’t work."}</span>;
      button = (
        <button type="button" disabled={pressing} onClick={() => press(key, () => onRetryAction(m, a))}>
          {pressing ? <Loader2 className="size-4 spin" aria-label="Trying again" /> : "Try again"}
        </button>
      );
    } else if (o?.s === "ask") {
      detail = <span>{a.title ? `“${a.title}” goes for good.` : "This save goes for good."} Press Delete if you’re sure.</span>;
      button = (
        <button type="button" disabled={pressing} className="!text-danger" onClick={() => press(key, () => onDelete(m, a))}>
          {pressing ? <Loader2 className="size-4 spin" aria-label="Deleting" /> : "Delete"}
        </button>
      );
    } else if (mine) {
      button = <Loader2 className="size-4 spin text-dim" aria-label="Doing it" />;
    }
    return (
      <div key={a.id} className={`did${gone ? " gone" : ""}`}>
        {actionIcon(a.type)}
        <div className="w">
          <b>{a.label}</b>
          {detail}
        </div>
        {button}
      </div>
    );
  }

  function answer(m: ChatMessage) {
    const d = m.data ?? {};
    const saves = list<SaveRef>(d.saves);
    const others = list<SaveRef>(d.others);
    const actions = list<ChatAction>(d.actions);
    const links = list<{ title: string; url: string }>(d.links).filter((l) => /^https?:\/\//i.test(l.url ?? ""));
    const coverage = d.coverage as { read: number; total: number } | null | undefined;
    const instead = d.instead as { wanted: string; why: string } | null | undefined;
    const cards = [...saves, ...others.filter((o) => !saves.some((s) => s.id === o.id))].slice(0, 4);
    return (
      <div key={m.id} className="ans">
        <AnswerText text={m.text} saves={saves} />
        {coverage && coverage.total > coverage.read && (
          <p className="small">I read {coverage.read} of your {coverage.total} saves for this.</p>
        )}
        {instead?.why && <p className="small">{instead.why}</p>}
        {d.cut_off === true && <p className="small">The answer was cut short. Ask again to hear the rest.</p>}
        {actions.map((a) => actionCard(m, a))}
        {cards.map((s) => {
          const n = note(s.id);
          return (
            <Link key={s.id} href={`/note/${s.id}`} className="hit">
              <Thumb note={n ?? { id: s.id, title: s.title ?? "", thumbnail_url: null, note_frames: [] }} />
              <span className="w">
                <b className="line-clamp-2">{n?.title ?? s.title ?? "A save"}</b>
                <span>{others.some((o) => o.id === s.id) && !saves.some((x) => x.id === s.id) ? "Also in your saves" : s.platform ?? n?.platform ?? "Save"}</span>
              </span>
            </Link>
          );
        })}
        {links.length > 0 && (
          <ul className="mt-3 space-y-1">
            {links.slice(0, 5).map((l) => (
              <li key={l.url}>
                <a href={l.url} target="_blank" rel="noopener noreferrer" className="inline-flex items-center gap-1.5 text-link font-semibold text-sm">
                  <ExternalLink className="size-4" aria-hidden="true" />{l.title || new URL(l.url).hostname}
                </a>
              </li>
            ))}
          </ul>
        )}
      </div>
    );
  }

  function question(m: ChatMessage) {
    const waiting = !answered.has(m.id) && live?.questionId !== m.id;
    return (
      <div key={m.id} className="flex flex-col">
        <div className="me">{m.text}</div>
        {waiting && m.state === "failed" && (
          <div className="note-line mb-4 flex-wrap" role="alert">
            <span className="flex-1 min-w-[180px]">{m.why?.message || "The answer didn’t come through."}</span>
            {m.why?.code !== "off" && m.why?.code !== "long" && (
              <button type="button" className="soft" onClick={() => onRetry(m)} disabled={busy}>
                <RotateCcw className="size-4" aria-hidden="true" />Try again
              </button>
            )}
          </div>
        )}
        {waiting && m.state === "asking" && !busy && (
          <div className="note-line mb-4 flex-wrap">
            <span className="flex-1 min-w-[180px]">This was still being answered when the page closed.</span>
            <button type="button" className="soft" onClick={() => onRetry(m)}>Get the answer</button>
          </div>
        )}
      </div>
    );
  }

  const empty = !chat && messages.length === 0;

  return (
    <>
      {focus.length > 0 && (
        <div className="about">
          <span>Talking about</span>
          {focus.slice(0, 4).map((f) => (
            <Link key={f.id} href={`/note/${f.id}`} className="flex items-center gap-1.5 text-ink hover:text-link" title={f.title}>
              <Thumb note={note(f.id) ?? { id: f.id, title: f.title, thumbnail_url: null, note_frames: [] }} />
              {focus.length === 1 && <span className="line-clamp-1 max-w-[40ch]">{note(f.id)?.title ?? f.title}</span>}
            </Link>
          ))}
        </div>
      )}

      {empty && (
        <div className="py-6">
          <h1 className="text-[44px] leading-none mb-3">{aboutNote ? "Ask about this save" : "Ask your saves"}</h1>
          <p className="text-dim max-w-[52ch]">
            {aboutNote
              ? "Ask what it says, how to do it, or what to do next. The answer comes from the video."
              : "Ask in your own words. Answers come from what’s in your videos, with the saves they came from."}
          </p>
        </div>
      )}

      <div aria-live="polite">
        {messages.map((m) => (m.role === "user" ? question(m) : answer(m)))}
        {live && (
          <div className="ans">
            {live.text ? <AnswerText text={liveText(live.text)} /> : null}
            <p className="typing"><Loader2 className="size-4 spin" aria-hidden="true" />{live.status || "Thinking…"}</p>
          </div>
        )}
      </div>

      {(next.length > 0 || empty) && (
        <div className="next">
          {(empty && !aboutNote ? STARTERS : next).map((q) => (
            <button key={q} type="button" onClick={() => submit(q)} disabled={busy}>
              <CornerDownRight aria-hidden="true" />{q}
            </button>
          ))}
        </div>
      )}
      <div ref={end} />

      <form className="say sticky bottom-3 mt-4" onSubmit={(e) => { e.preventDefault(); submit(); }}>
        <textarea
          id="ask-input"
          ref={input}
          rows={1}
          value={draft}
          maxLength={2000}
          onChange={(e) => setDraft(e.target.value)}
          onKeyDown={(e) => { if (e.key === "Enter" && !e.shiftKey && !e.nativeEvent.isComposing) { e.preventDefault(); submit(); } }}
          placeholder={chat ? "Ask a follow-up" : aboutNote ? "Ask about this save" : "Ask your saves anything"}
          aria-label={chat ? "Ask a follow-up" : "Ask a question"}
          className="py-2.5 max-h-40"
        />
        <button type="submit" className="send" disabled={busy || !draft.trim()} aria-label="Send">
          {busy ? <Loader2 className="size-5 spin" aria-hidden="true" /> : <ArrowUp className="size-5" aria-hidden="true" />}
        </button>
      </form>
    </>
  );
}
