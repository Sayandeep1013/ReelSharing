"use client";

import { useEffect, useState } from "react";
import Link from "next/link";
import { format, formatDistanceToNow } from "date-fns";
import { toast } from "sonner";
import { Archive, Bell, BellOff, Check, CircleCheck, Plus, RotateCcw, X } from "lucide-react";
import { Thumb } from "./NoteCover";
import { addAction, deleteAction, fetchRelated, updateAction, updateMemory } from "@/lib/api";
import { intentLabel, reminderPresets, STATE_LABELS } from "@/lib/memory";
import type { Note, RelatedNote } from "@/types";

interface Props {
  token: string;
  note: Note;
  onChange: (fields: Partial<Note>) => void;
}


export default function NoteMemory({ token, note, onChange }: Props) {
  const [draft, setDraft] = useState("");
  const [busy, setBusy] = useState(false);
  const [related, setRelated] = useState<RelatedNote[]>([]);
  const actions = note.next_actions ?? [];
  const intent = intentLabel(note.intent);
  const state = note.user_state ?? "new";

  useEffect(() => {
    if (!token || note.status !== "done") return;
    fetchRelated(token, note.id).then((r) => setRelated(r.notes)).catch(() => setRelated([]));
  }, [token, note.id, note.status]);

  async function run<T>(op: () => Promise<T>, done: (result: T) => void, success?: string) {
    if (busy) return;
    setBusy(true);
    try {
      done(await op());
      if (success) toast.success(success);
    } catch (err: unknown) {
      toast.error(err instanceof Error ? err.message : "Couldn’t save that. Try again.");
    } finally {
      setBusy(false);
    }
  }

  const toggle = (id: string, doneNow: boolean) => run(
    () => updateAction(token, note.id, id, { done: doneNow }),
    (r) => onChange({ next_actions: r.next_actions, user_state: r.user_state }),
    doneNow && actions.filter((a) => !a.done).length === 1 ? "All done. This save is finished." : undefined,
  );
  const remove = (id: string) => run(() => deleteAction(token, note.id, id), (r) => onChange({ next_actions: r.next_actions }));
  const add = () => {
    const text = draft.trim();
    if (!text) return;
    run(() => addAction(token, note.id, text), (r) => { onChange({ next_actions: r.next_actions }); setDraft(""); });
  };
  const setState = (user_state: Note["user_state"], message: string) =>
    run(() => updateMemory(token, note.id, { user_state }), (r) => onChange({ user_state: r.user_state }), message);
  const remind = (remind_at: string | null) =>
    run(() => updateMemory(token, note.id, { remind_at }), (r) => onChange({ remind_at: r.remind_at }),
      remind_at ? `I’ll remind you ${format(new Date(remind_at), "EEE d MMM, h:mm a")}` : "Reminder cleared");

  if (note.status !== "done") return null;

  return (
    <section className="box p-5 sm:p-6 mb-6" aria-labelledby="todo-heading">
      <div className="flex flex-wrap items-center gap-2 justify-between mb-4">
        <h2 id="todo-heading" className="text-[28px]">What to do with it</h2>
        <div className="flex flex-wrap items-center gap-2">
          {intent && <span className="chip">{intent}</span>}
          <span className="chip">{STATE_LABELS[state]}</span>
        </div>
      </div>

      <ul className="space-y-1 mb-3">
        {actions.map((a) => (
          <li key={a.id} className="flex items-center gap-2 group">
            <button type="button" className="tick" role="checkbox" aria-checked={a.done} onClick={() => toggle(a.id, !a.done)} disabled={busy}
              aria-label={a.done ? `Mark not done: ${a.text}` : `Mark done: ${a.text}`}>
              <i><Check className="size-3.5" strokeWidth={3} aria-hidden="true" /></i>
            </button>
            <span className={`flex-1 ${a.done ? "line-through text-dim" : "font-semibold"}`}>{a.text}</span>
            <button type="button" onClick={() => remove(a.id)} disabled={busy} aria-label={`Remove: ${a.text}`}
              className="quiet p-2 opacity-0 group-hover:opacity-100 focus-visible:opacity-100 [@media(hover:none)]:opacity-100">
              <X className="size-4" aria-hidden="true" />
            </button>
          </li>
        ))}
        {!actions.length && <li className="text-dim py-2">No to-dos yet. What do you want to do with this?</li>}
      </ul>
      <form className="flex gap-2 mb-5" onSubmit={(e) => { e.preventDefault(); add(); }}>
        <input value={draft} onChange={(e) => setDraft(e.target.value)} maxLength={140} aria-label="New to-do"
          placeholder="Add a to-do, like “Cook this on Sunday”" className="field flex-1" />
        <button type="submit" disabled={busy || !draft.trim()} className="soft">
          <Plus className="size-4" aria-hidden="true" /> Add
        </button>
      </form>

      <div className="flex flex-wrap items-center gap-2 mb-4">
        {state !== "done" && (
          <button type="button" disabled={busy} onClick={() => setState("done", "Marked done")} className="cta py-2.5">
            <CircleCheck className="size-4" aria-hidden="true" /> Mark it done
          </button>
        )}
        {state !== "archived" && (
          <button type="button" disabled={busy} onClick={() => setState("archived", "Archived")} className="soft">
            <Archive className="size-4" aria-hidden="true" /> Archive
          </button>
        )}
        {(state === "done" || state === "archived") && (
          <button type="button" disabled={busy} onClick={() => setState("opened", "Back in your active saves")} className="soft">
            <RotateCcw className="size-4" aria-hidden="true" /> Make it active again
          </button>
        )}
      </div>

      <div className="flex flex-wrap items-center gap-2">
        <span className="flex items-center gap-1.5 text-sm text-dim mr-1">
          <Bell className="size-4" aria-hidden="true" />
          {note.remind_at ? `Reminder ${formatDistanceToNow(new Date(note.remind_at), { addSuffix: true })}` : "Remind me"}
        </span>
        {reminderPresets().map((p) => (
          <button key={p.label} type="button" disabled={busy} onClick={() => remind(p.value)} className="pill">{p.label}</button>
        ))}
        {note.remind_at && (
          <button type="button" disabled={busy} onClick={() => remind(null)} className="pill">
            <BellOff className="size-4" aria-hidden="true" />Clear
          </button>
        )}
      </div>

      {related.length > 0 && (
        <div className="pt-6">
          <h3 className="text-[22px] mb-2">You saved similar things</h3>
          <div className="grid gap-2 sm:grid-cols-2">
            {related.map((r) => (
              <Link key={r.id} href={`/note/${r.id}`} className="hit mt-0 bg-raised hover:brightness-105">
                <Thumb note={{ id: r.id, title: r.title, thumbnail_url: r.thumbnail_url, note_frames: [] }} />
                <span className="w">
                  <b className="line-clamp-1">{r.title}</b>
                  <span>Saved {format(new Date(r.created_at), "d MMM")}{r.category ? ` · ${r.category}` : ""}</span>
                </span>
              </Link>
            ))}
          </div>
        </div>
      )}
    </section>
  );
}
