"use client";

import { useState } from "react";
import Link from "next/link";
import { format } from "date-fns";
import { toast } from "sonner";
import { Bell, Check } from "lucide-react";
import { Thumb } from "@/components/NoteCover";
import { useVault } from "@/lib/vault";
import type { NextAction, Note } from "@/types";
import RemindMenu from "./RemindMenu";

/** One open to-do. Only the box ticks it; the words open the save. */
export default function TodoRow({ note, action }: { note: Note; action: NextAction }) {
  const v = useVault();
  const [leaving, setLeaving] = useState(false);
  const [menu, setMenu] = useState(false);

  function tick() {
    if (leaving) return;
    setLeaving(true);
    window.setTimeout(async () => {
      const ok = await v.setActionDone(note.id, action.id, true);
      setLeaving(false);
      if (ok) toast("Done", { action: { label: "Undo", onClick: () => { v.setActionDone(note.id, action.id, false); } } });
    }, 250);
  }

  async function remind(at: string | null, label: string) {
    setMenu(false);
    const before = note.remind_at;
    if (await v.setReminder(note.id, at)) {
      toast(at ? `I’ll remind you ${label}` : "Reminder cleared",
        { action: { label: "Undo", onClick: () => { v.setReminder(note.id, before); } } });
    }
  }

  const due = note.remind_at ? new Date(note.remind_at) : null;
  return (
    <div className={`todo relative${leaving ? " out" : ""}`}>
      <button type="button" className="tick" role="checkbox" aria-checked={leaving} onClick={tick}
        aria-label={`Mark done: ${action.text}`}>
        <i><Check className="size-3.5" strokeWidth={3} aria-hidden="true" /></i>
      </button>
      <Link href={`/note/${note.id}`} className="w">
        <b>{action.text}</b>
        <span>{note.title}{due ? ` · reminder ${format(due, "EEE d MMM, h:mm a")}` : ""}</span>
      </Link>
      <button type="button" className="bell" aria-label={`Remind me about ${note.title}`} aria-haspopup="menu"
        aria-expanded={menu} onClick={() => setMenu((m) => !m)}>
        <Bell className="size-[18px]" aria-hidden="true" />
      </button>
      {menu && <RemindMenu className="right-12 top-12" hasReminder={Boolean(note.remind_at)} onPick={remind} onClose={() => setMenu(false)} />}
      <Thumb note={note} />
    </div>
  );
}
