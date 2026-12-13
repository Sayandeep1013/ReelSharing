"use client";

import Link from "next/link";
import { format } from "date-fns";
import { Bell } from "lucide-react";
import { Thumb } from "@/components/NoteCover";
import { isFinished, isReady, openTodos, useVault } from "@/lib/vault";
import TodoRow from "./TodoRow";

/** Every open to-do, and the reminders that are set. */
export default function Todos() {
  const v = useVault();
  const todos = openTodos(v.notes);
  const reminders = v.notes.filter((n) => isReady(n) && !isFinished(n) && n.remind_at)
    .sort((a, b) => Date.parse(a.remind_at!) - Date.parse(b.remind_at!));

  return (
    <div className="max-w-3xl">
      <h1 className="text-[46px] mb-6">To-dos</h1>
      {!v.notesLoaded ? (
        <div className="space-y-2" aria-busy="true">{[0, 1, 2, 3].map((i) => <div key={i} className="pulse h-[70px] rounded-[13px]" />)}</div>
      ) : todos.length ? (
        todos.map(({ note, action }) => <TodoRow key={`${note.id}-${action.id}`} note={note} action={action} />)
      ) : (
        <p className="text-dim">Nothing open. Saves get a few things to try when they’re read, and you can add your own on any save.</p>
      )}

      {reminders.length > 0 && (
        <>
          <h2 className="text-[28px] mt-10 mb-4">Reminders</h2>
          {reminders.map((n) => (
            <Link key={n.id} href={`/note/${n.id}`} className="todo pl-3">
              <Bell className="size-5 text-signal flex-none" aria-hidden="true" />
              <span className="w">
                <b>{n.title}</b>
                <span>{format(new Date(n.remind_at!), "EEEE d MMMM, h:mm a")}</span>
              </span>
              <Thumb note={n} />
            </Link>
          ))}
        </>
      )}
    </div>
  );
}
