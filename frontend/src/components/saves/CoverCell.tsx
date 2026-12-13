"use client";

import { useState } from "react";
import Link from "next/link";
import { formatDistanceToNow } from "date-fns";
import { Check } from "lucide-react";
import NoteCover, { frameUrls } from "@/components/NoteCover";
import JobStatusBadge from "@/components/JobStatusBadge";
import { aiKeyHint } from "@/lib/processing-failure";
import { openActionCount } from "@/lib/memory";
import type { Note } from "@/types";

/** A save's cover. Moving the pointer across it flips through the video's stored frames. */
export default function CoverCell({ note }: { note: Note }) {
  const frames = frameUrls(note);
  const [at, setAt] = useState(0);
  const [failedFrames, setFailedFrames] = useState<Set<number>>(() => new Set());
  const reading = note.status !== "done" && note.status !== "failed";
  const finished = note.user_state === "done" || note.user_state === "archived";
  const todo = openActionCount(note);
  const flips = frames.length > 1;

  function move(e: React.PointerEvent<HTMLElement>) {
    if (!flips || e.pointerType === "touch") return;
    const b = e.currentTarget.getBoundingClientRect();
    const k = Math.max(0, Math.min(frames.length - 1, Math.floor(((e.clientX - b.left) / b.width) * frames.length)));
    setAt(failedFrames.has(k) ? 0 : k);
  }

  return (
    <Link href={`/note/${note.id}`} className={`cell${finished ? " finished" : ""}`} aria-label={note.title || "A save being read"}
      onPointerMove={move} onPointerLeave={() => setAt(0)}>
      {at > 0 ? (
        // eslint-disable-next-line @next/next/no-img-element
        <img src={frames[at]} alt="" draggable={false} referrerPolicy="no-referrer"
          onError={() => { setFailedFrames((s) => new Set(s).add(at)); setAt(0); }} />
      ) : (
        <NoteCover note={note} className="w-full h-full object-cover" alt="" />
      )}
      {flips && (
        <span className="ticks" aria-hidden="true">
          {frames.map((_, i) => <i key={i} className={i <= at ? "on" : ""} />)}
        </span>
      )}
      {note.status === "done" && (note.user_state ?? "new") === "new" && <b className="dot" aria-label="Never opened" />}
      {note.user_state === "done" && <span className="flag"><Check className="size-3.5" aria-hidden="true" />Done</span>}
      {note.user_state === "archived" && <span className="flag">Archived</span>}
      {reading && <span className="over"><JobStatusBadge status={note.status} message={note.status_message} onCover /></span>}
      {note.status === "failed" && (
        <span className="over">
          <span>
            <b className="block font-semibold mb-1">Couldn’t read it</b>
            <span className="text-[12px] opacity-80">{aiKeyHint(note.error_code) ?? "Open it to see why and try again."}</span>
          </span>
        </span>
      )}
      <span className="ttl">
        {note.title || "Reading…"}
        <small>
          Saved {formatDistanceToNow(new Date(note.created_at), { addSuffix: true })}
          {todo > 0 ? ` · ${todo} to try` : ""}
        </small>
      </span>
    </Link>
  );
}
