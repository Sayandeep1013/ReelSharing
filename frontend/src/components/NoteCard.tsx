"use client";

import Link from "next/link";
import { formatDistanceToNow } from "date-fns";
import { Collection, Note } from "@/types";
import JobStatusBadge from "./JobStatusBadge";
import NoteCover from "./NoteCover";
import { CONTENT_TYPES, clipDuration, formatOffset, getContentDetails } from "@/lib/content-details";
import { intentLabel, openActionCount } from "@/lib/memory";
import { aiKeyHint } from "@/lib/processing-failure";
import { collectionLabel, noteCollectionIds } from "@/lib/collections";
import { CircleCheck, Clock, Folder, ListTodo } from "lucide-react";

interface Props {
  note: Note;
  /** Names for the note's collection ids. Ids not in it (stale or not loaded yet) are skipped. */
  collectionsById?: Map<string, Collection>;
}

const MAX_COLLECTIONS_SHOWN = 2;

/** A save with its details: the "Details" view on Saves. */
export default function NoteCard({ note, collectionsById }: Props) {
  const duration = clipDuration(note);
  const details = getContentDetails(note.metadata);
  const tags = (note.note_tags ?? []).slice(0, 3);
  const isProcessing = note.status !== "done" && note.status !== "failed";
  const intent = intentLabel(note.intent);
  const todo = openActionCount(note);
  const unopened = note.status === "done" && (note.user_state ?? "new") === "new";
  const finished = note.user_state === "done" || note.user_state === "archived";
  const keyHint = note.status === "failed" ? aiKeyHint(note.error_code) : null;
  const inCollections = collectionsById
    ? noteCollectionIds(note).flatMap((id) => collectionsById.get(id) ?? [])
    : [];
  const moreCollections = inCollections.length - MAX_COLLECTIONS_SHOWN;

  return (
    <Link href={`/note/${note.id}`} className={`box group flex flex-col overflow-hidden hover:border-signal transition-colors ${finished ? "opacity-75" : ""}`}>
      <div className="relative aspect-video bg-raised overflow-hidden">
        <NoteCover note={note} className="w-full h-full object-cover group-hover:scale-[1.03] transition-transform duration-300" alt="" />
        {isProcessing && (
          <div className="absolute inset-0 bg-[#0E0E0CB3] grid place-items-center">
            <JobStatusBadge status={note.status} message={note.status_message} onCover />
          </div>
        )}
        {unopened && <span className="cell-dot absolute top-2.5 left-2.5 size-[11px] rounded-full bg-signal shadow-[0_0_0_3px_#0E0E0C99]" aria-label="Never opened" />}
        {note.user_state === "done" && (
          <span className="absolute top-2 left-2 inline-flex items-center gap-1 px-2 py-0.5 rounded-full bg-[#0E0E0CCC] text-[#F2EFE8] text-[12px]">
            <CircleCheck className="size-3.5" aria-hidden="true" /> Done
          </span>
        )}
        {duration !== null && (
          <span className="absolute bottom-2 right-2 inline-flex items-center gap-1 px-2 py-0.5 rounded-full bg-[#0E0E0CCC] text-[#F2EFE8] text-[12px] font-mono">
            <Clock className="size-3" aria-hidden="true" />{formatOffset(duration)}
          </span>
        )}
      </div>

      <div className="p-4 flex flex-col gap-2 flex-1">
        <h3 className="text-[22px] leading-[1.05] line-clamp-2">{note.title || "Reading…"}</h3>
        {note.summary && <p className="text-[13px] text-dim line-clamp-2 leading-relaxed">{note.summary}</p>}

        <div className="flex items-center gap-1.5 flex-wrap mt-auto pt-1">
          {note.status === "done" ? (
            <>
              {note.category && <span className="chip">{note.category}</span>}
              {intent && <span className="chip">{intent}</span>}
              {todo > 0 && <span className="chip"><ListTodo className="size-3.5 text-signal" aria-hidden="true" />{todo} to try</span>}
              {details && <span className="chip">{CONTENT_TYPES[details.type]}</span>}
              {tags.map(({ tag }) => <span key={tag} className="text-[12.5px] text-dim">#{tag}</span>)}
            </>
          ) : (
            <JobStatusBadge status={note.status} message={note.status_message} />
          )}
        </div>

        {inCollections.length > 0 && (
          <p className="flex items-center gap-1.5 text-[12.5px] text-dim min-w-0">
            <Folder className="size-3.5 shrink-0" aria-hidden="true" />
            <span className="sr-only">Collections: </span>
            <span className="truncate">
              {inCollections.slice(0, MAX_COLLECTIONS_SHOWN).map(collectionLabel).join(" · ")}
              {moreCollections > 0 && ` +${moreCollections}`}
            </span>
          </p>
        )}

        {keyHint && <p className="text-[13px] font-semibold text-danger">{keyHint}</p>}

        <p className="text-[12.5px] text-dim">Saved {formatDistanceToNow(new Date(note.created_at), { addSuffix: true })}</p>
      </div>
    </Link>
  );
}
