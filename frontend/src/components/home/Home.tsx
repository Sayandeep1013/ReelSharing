"use client";

import Link from "next/link";
import { ChevronRight, Download, Loader2, Plus } from "lucide-react";
import { ANDROID_APP_URL, Tile } from "@/components/Brand";
import { isReady, openTodos, useVault } from "@/lib/vault";
import AskBar from "./AskBar";
import Deck from "./Deck";
import Fans from "./Fans";
import TodoRow from "./TodoRow";

const plural = (n: number, one: string, many: string) => `${n} ${n === 1 ? one : many}`;

/** Home, as in the app: the pile, what's next, collections, plus the Ask bar and the app. */
export default function Home() {
  const v = useVault();
  const todos = openTodos(v.notes);
  const ready = v.notes.filter(isReady);
  const neverOpened = ready.filter((n) => (n.user_state ?? "new") === "new").length;
  const reading = v.notes.filter((n) => n.status !== "done" && n.status !== "failed").length;

  if (!v.notesLoaded) {
    return (
      <div aria-busy="true" aria-label="Loading your saves">
        <div className="pulse h-10 w-[420px] max-w-full rounded-xl mb-6" />
        <div className="pulse h-14 rounded-2xl mb-8" />
        <div className="two"><div className="pulse h-[430px] rounded-[18px] mt-[34px] max-w-[330px]" /><div className="space-y-2">{[0, 1, 2, 3].map((i) => <div key={i} className="pulse h-[70px] rounded-[13px]" />)}</div></div>
      </div>
    );
  }

  if (v.notes.length === 0) {
    return (
      <div className="max-w-xl py-10">
        <h1 className="text-[52px] mb-4">Your saves land here.</h1>
        <p className="text-dim text-lg mb-6">
          Share a reel to ReelSharing from the Android app, or add a video here. It gets watched and written down,
          with a few things to try.
        </p>
        <div className="both">
          <button type="button" className="cta" onClick={() => v.setAddOpen(true)}><Plus className="size-5" aria-hidden="true" />Add a video</button>
          <a className="soft" href={ANDROID_APP_URL} target="_blank" rel="noopener noreferrer"><Download className="size-5" aria-hidden="true" />Get the Android app</a>
        </div>
      </div>
    );
  }

  return (
    <>
      <h1 className="lead">
        {todos.length ? `${plural(todos.length, "thing", "things")} to try.` : "Nothing left to try."}{" "}
        <em>{neverOpened ? `${plural(neverOpened, "save", "saves")} never opened.` : "Every save opened."}</em>
      </h1>
      {(reading > 0 || (v.recap?.backfilling ?? 0) > 0) && (
        <p className="note-line mb-5">
          <Loader2 className="size-[18px] spin" aria-hidden="true" />
          {reading > 0 ? `${plural(reading, "save is", "saves are")} being read.` : `Getting ${plural(v.recap!.backfilling, "older save", "older saves")} ready for Home.`}
        </p>
      )}
      <AskBar className="mb-[34px]" />
      <div className="two">
        <section aria-label="Your pile"><Deck /></section>
        <section>
          <div className="sec">
            <h2>Next up</h2>
            {todos.length > 0 && <Link href="/todos">All {todos.length}<ChevronRight className="size-5" aria-hidden="true" /></Link>}
          </div>
          {todos.length ? todos.slice(0, 5).map(({ note, action }) => <TodoRow key={`${note.id}-${action.id}`} note={note} action={action} />)
            : <p className="text-dim mb-4">No open to-dos. Add one on any save.</p>}
          {v.collections.length > 0 && (
            <>
              <div className="sec" style={{ marginTop: 34 }}>
                <h2>Collections</h2>
                <Link href="/collections">All {v.collections.length}<ChevronRight className="size-5" aria-hidden="true" /></Link>
              </div>
              <Fans collections={v.collections} notes={v.notes} limit={4} />
            </>
          )}
        </section>
      </div>
      <GetTheApp />
    </>
  );
}

export function GetTheApp() {
  return (
    <a className="get" href={ANDROID_APP_URL} target="_blank" rel="noopener noreferrer">
      <Tile size={58} />
      <span className="w">
        <b>Get the Android app</b>
        <span>Share from any app without leaving it, and get your reminders.</span>
      </span>
      <Download className="size-5 flex-none" aria-hidden="true" />
    </a>
  );
}
