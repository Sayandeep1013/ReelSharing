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
import { Globe, Upload, Film, Clock, Video, CheckCircle2, ListTodo, Folder } from "lucide-react";

const PLATFORM_ICONS: Record<string, React.ReactNode> = {
  youtube: <Video className="h-3.5 w-3.5 text-[#E85234]" />,
  instagram: <Film className="h-3.5 w-3.5 text-[#E85234]" />,
  tiktok: <Film className="h-3.5 w-3.5 text-[#6B6560]" />,
  upload: <Upload className="h-3.5 w-3.5 text-[#6B6560]" />,
};

interface Props {
  note: Note;
  /** Names for the note's collection ids. Ids not in it (stale or not loaded yet) are skipped. */
  collectionsById?: Map<string, Collection>;
}

const MAX_COLLECTIONS_SHOWN = 2;

export default function NoteCard({ note, collectionsById }: Props) {
  const duration = clipDuration(note);
  const details = getContentDetails(note.metadata);
  const tags = (note.note_tags ?? []).slice(0, 3);
  const platformIcon = PLATFORM_ICONS[note.platform] ?? <Globe className="h-3.5 w-3.5 text-[#6B6560]" />;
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
    <Link href={`/note/${note.id}`}>
      <div className={`group flex flex-col bg-[#E8E4DC] border-2 border-[#1C1C1C] hover:shadow-[5px_5px_0px_#1C1C1C] hover:-translate-x-[2px] hover:-translate-y-[2px] transition-all ${finished ? "opacity-70" : ""}`}>
        {/* Thumbnail */}
        <div className="relative aspect-video bg-[#D8D3CA] border-b-2 border-[#1C1C1C] overflow-hidden">
          <NoteCover note={note} className="w-full h-full object-cover group-hover:scale-105 transition-transform duration-300" />

          {isProcessing && (
            <div className="absolute inset-0 bg-[#F0EDE6]/85 flex items-center justify-center">
              <JobStatusBadge status={note.status} message={note.status_message} />
            </div>
          )}

          {unopened && (
            <div className="absolute top-2 left-2 px-1.5 py-0.5 bg-[#E85234] text-white text-[10px] font-black uppercase tracking-wider border border-[#1C1C1C]">
              New
            </div>
          )}
          {note.user_state === "done" && (
            <div className="absolute top-2 left-2 flex items-center gap-1 px-1.5 py-0.5 bg-[#C6FF3D] text-[#1C1C1C] text-[10px] font-black uppercase tracking-wider border border-[#1C1C1C]">
              <CheckCircle2 className="h-3 w-3" /> Done
            </div>
          )}

          {duration !== null && (
            <div className="absolute bottom-2 right-2 flex items-center gap-1 px-1.5 py-0.5 bg-[#1C1C1C] text-[#F0EDE6] text-[10px] font-black">
              <Clock className="h-2.5 w-2.5" />
              {formatOffset(duration)}
            </div>
          )}
        </div>

        {/* Content */}
        <div className="p-4 flex flex-col gap-2 flex-1">
          <div className="flex items-start justify-between gap-2">
            <h3 className="font-black text-sm leading-snug line-clamp-2 text-[#1C1C1C] uppercase tracking-wide">
              {note.title || "Processing..."}
            </h3>
            <div className="shrink-0 mt-0.5">{platformIcon}</div>
          </div>

          {note.summary && (
            <p className="text-xs text-[#6B6560] line-clamp-2 leading-relaxed">
              {note.summary}
            </p>
          )}

          <div className="flex items-center gap-1.5 flex-wrap mt-auto pt-1">
            {note.status === "done" ? (
              <>
                {note.category && (
                  <span className="px-2 py-0.5 text-[10px] font-black uppercase tracking-wider bg-[#E85234] text-white border border-[#1C1C1C]">
                    {note.category}
                  </span>
                )}
                {intent && (
                  <span className="px-2 py-0.5 text-[10px] font-black uppercase tracking-wider bg-[#1C1C1C] text-[#F0EDE6] border border-[#1C1C1C]">
                    {intent}
                  </span>
                )}
                {todo > 0 && (
                  <span className="flex items-center gap-1 px-2 py-0.5 text-[10px] font-black border border-[#1C1C1C]">
                    <ListTodo className="h-3 w-3" />{todo}
                  </span>
                )}
                {details && (
                  <span className="px-2 py-0.5 text-[10px] font-bold border border-[#1C1C1C]">
                    {CONTENT_TYPES[details.type]}
                  </span>
                )}
                {tags.map(({ tag }) => (
                  <span key={tag} className="px-2 py-0.5 text-[10px] font-bold border border-[#1C1C1C]/40 text-[#6B6560]">
                    {tag}
                  </span>
                ))}
              </>
            ) : (
              <JobStatusBadge status={note.status} message={note.status_message} />
            )}
          </div>

          {inCollections.length > 0 && (
            <p className="flex items-center gap-1 text-[10px] font-bold text-[#8A8580] min-w-0">
              <Folder className="h-3 w-3 shrink-0" aria-hidden="true" />
              <span className="sr-only">Collections: </span>
              <span className="truncate">
                {inCollections.slice(0, MAX_COLLECTIONS_SHOWN).map(collectionLabel).join(" · ")}
                {moreCollections > 0 && ` +${moreCollections}`}
              </span>
            </p>
          )}

          {keyHint && (
            <p className="text-[11px] font-bold text-red-700">{keyHint}</p>
          )}

          <div className="text-[10px] font-bold uppercase tracking-wider text-[#8A8580] mt-1">
            Saved {formatDistanceToNow(new Date(note.created_at), { addSuffix: true })}
          </div>
        </div>
      </div>
    </Link>
  );
}
