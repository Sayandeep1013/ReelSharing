"use client";

import { useEffect, useState } from "react";
import Link from "next/link";
import { format, formatDistanceToNow } from "date-fns";
import { toast } from "sonner";
import { Archive, Bell, BellOff, Check, CheckCircle2, Plus, RotateCcw, X } from "lucide-react";
import { addAction, deleteAction, fetchRelated, updateAction, updateMemory } from "@/lib/api";
import { intentLabel, reminderPresets, STATE_LABELS } from "@/lib/memory";
import type { Note, RelatedNote } from "@/types";

interface Props {
  token: string;
  note: Note;
  onChange: (fields: Partial<Note>) => void;
}

const chip = "px-2.5 py-1.5 text-[10px] font-black uppercase tracking-wider border-2 border-[#1C1C1C] transition-colors disabled:opacity-50";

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
      toast.error(err instanceof Error ? err.message : "Couldn't save that");
    } finally {
      setBusy(false);
    }
  }

  const toggle = (id: string, doneNow: boolean) => run(
    () => updateAction(token, note.id, id, { done: doneNow }),
    (r) => onChange({ next_actions: r.next_actions, user_state: r.user_state }),
    doneNow && actions.filter((a) => !a.done).length === 1 ? "All done — this save is complete" : undefined,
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
      remind_at ? `Reminder set for ${format(new Date(remind_at), "EEE d MMM, h:mm a")}` : "Reminder cleared");

  if (note.status !== "done") return null;

  return (
    <div className="border-2 border-[#1C1C1C] bg-[#E8E4DC] shadow-[5px_5px_0px_#1C1C1C]">
      <div className="px-5 py-3.5 border-b-2 border-[#1C1C1C] flex flex-wrap items-center gap-2 justify-between">
        <span className="font-black text-[11px] uppercase tracking-widest">What to do with it</span>
        <div className="flex flex-wrap items-center gap-2">
          {intent && <span className="px-2 py-1 text-[10px] font-black uppercase tracking-wider bg-[#1C1C1C] text-[#F0EDE6]">{intent}</span>}
          <span className="px-2 py-1 text-[10px] font-black uppercase tracking-wider border-2 border-[#1C1C1C]">{STATE_LABELS[state]}</span>
        </div>
      </div>

      <div className="p-5 space-y-5">
        <ul className="space-y-2">
          {actions.map((a) => (
            <li key={a.id} className="flex items-start gap-3 group">
              <button type="button" onClick={() => toggle(a.id, !a.done)} disabled={busy}
                aria-label={a.done ? "Mark not done" : "Mark done"}
                className={`mt-0.5 h-5 w-5 shrink-0 border-2 border-[#1C1C1C] flex items-center justify-center ${a.done ? "bg-[#C6FF3D]" : "bg-white hover:bg-[#F0EDE6]"}`}>
                {a.done && <Check className="h-3 w-3" />}
              </button>
              <span className={`flex-1 text-sm ${a.done ? "line-through text-[#8A8580]" : "font-bold"}`}>{a.text}</span>
              <button type="button" onClick={() => remove(a.id)} disabled={busy} aria-label="Remove"
                className="opacity-0 group-hover:opacity-100 text-[#8A8580] hover:text-red-600 transition">
                <X className="h-4 w-4" />
              </button>
            </li>
          ))}
          {!actions.length && <li className="text-sm text-[#6B6560]">No to-dos yet. What do you want to do with this?</li>}
        </ul>
        <form className="flex gap-2" onSubmit={(e) => { e.preventDefault(); add(); }}>
          <input value={draft} onChange={(e) => setDraft(e.target.value)} maxLength={140}
            placeholder="Add a to-do, e.g. Cook this on Sunday"
            className="flex-1 min-w-0 px-3 py-2 border-2 border-[#1C1C1C] bg-[#F0EDE6] text-sm focus:outline-none focus:border-[#E85234]" />
          <button type="submit" disabled={busy || !draft.trim()} className={`${chip} bg-[#E85234] text-white flex items-center gap-1`}>
            <Plus className="h-3.5 w-3.5" /> Add
          </button>
        </form>

        <div className="flex flex-wrap items-center gap-2">
          {state !== "done" && (
            <button type="button" disabled={busy} onClick={() => setState("done", "Marked as done")}
              className={`${chip} bg-[#C6FF3D] flex items-center gap-1`}><CheckCircle2 className="h-3.5 w-3.5" /> Done with it</button>
          )}
          {state !== "archived" && (
            <button type="button" disabled={busy} onClick={() => setState("archived", "Archived")}
              className={`${chip} bg-[#F0EDE6] flex items-center gap-1`}><Archive className="h-3.5 w-3.5" /> Archive</button>
          )}
          {(state === "done" || state === "archived") && (
            <button type="button" disabled={busy} onClick={() => setState("opened", "Back in your active saves")}
              className={`${chip} bg-[#F0EDE6] flex items-center gap-1`}><RotateCcw className="h-3.5 w-3.5" /> Make active</button>
          )}
        </div>

        <div className="flex flex-wrap items-center gap-2">
          <span className="flex items-center gap-1 text-[10px] font-black uppercase tracking-widest text-[#6B6560]">
            <Bell className="h-3.5 w-3.5" />
            {note.remind_at ? `Reminder ${formatDistanceToNow(new Date(note.remind_at), { addSuffix: true })}` : "Remind me"}
          </span>
          {reminderPresets().map((p) => (
            <button key={p.label} type="button" disabled={busy} onClick={() => remind(p.value)} className={`${chip} bg-[#F0EDE6]`}>
              {p.label}
            </button>
          ))}
          {note.remind_at && (
            <button type="button" disabled={busy} onClick={() => remind(null)} aria-label="Clear reminder" className={`${chip} bg-[#F0EDE6]`}>
              <BellOff className="h-3.5 w-3.5" />
            </button>
          )}
        </div>

        {related.length > 0 && (
          <div className="space-y-2 pt-1">
            <p className="text-[10px] font-black uppercase tracking-widest text-[#E85234]">You saved similar things</p>
            <div className="grid gap-2 sm:grid-cols-2">
              {related.map((r) => (
                <Link key={r.id} href={`/note/${r.id}`}
                  className="flex items-center gap-3 p-2 border-2 border-[#1C1C1C] bg-[#F0EDE6] hover:bg-white transition-colors">
                  <div className="h-10 w-10 shrink-0 border-2 border-[#1C1C1C] bg-[#D8D3CA] overflow-hidden">
                    {r.thumbnail_url && (
                      // eslint-disable-next-line @next/next/no-img-element
                      <img src={r.thumbnail_url} alt="" className="h-full w-full object-cover" referrerPolicy="no-referrer" />
                    )}
                  </div>
                  <div className="min-w-0">
                    <p className="text-xs font-black uppercase line-clamp-1">{r.title}</p>
                    <p className="text-[10px] font-bold uppercase tracking-wider text-[#8A8580]">
                      Saved {format(new Date(r.created_at), "d MMM")}{r.category ? ` · ${r.category}` : ""}
                    </p>
                  </div>
                </Link>
              ))}
            </div>
          </div>
        )}
      </div>
    </div>
  );
}
