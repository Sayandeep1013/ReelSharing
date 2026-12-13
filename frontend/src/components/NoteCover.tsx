"use client";

import { useState } from "react";
import { Film } from "lucide-react";
import type { Note } from "@/types";

type CoverNote = Pick<Note, "id" | "title" | "thumbnail_url" | "note_frames">;

const isUrl = (url: unknown): url is string => typeof url === "string" && /^https?:\/\//i.test(url.trim());

/** The cover, then the video's frames in order: tried one after another until one loads. */
export function coverCandidates(note: CoverNote): string[] {
  return [...new Set([note.thumbnail_url, ...frameUrls(note)].filter(isUrl).map((url) => url.trim()))].slice(0, 4);
}

/** The stored frames of the video, in order (for flipping through a cover). */
export function frameUrls(note: Pick<Note, "note_frames">): string[] {
  return (note.note_frames ?? [])
    .slice()
    .sort((a, b) => a.frame_index - b.frame_index)
    .map((frame) => frame.public_url)
    .filter(isUrl)
    .map((url) => url.trim());
}

function CoverImage({ sources, alt, className }: { sources: string[]; alt: string; className: string }) {
  const [index, setIndex] = useState(0);
  const url = sources[index];
  if (url) {
    return (
      // eslint-disable-next-line @next/next/no-img-element
      <img
        key={url}
        src={url}
        alt={alt}
        className={className}
        loading="lazy"
        draggable={false}
        // Instagram's and TikTok's picture servers refuse requests that say where they came from.
        referrerPolicy="no-referrer"
        onError={() => setIndex((current) => current === index ? current + 1 : current)}
      />
    );
  }
  return (
    <span aria-hidden="true" className={`${className} grid place-items-center text-dim bg-raised`}>
      <Film className="h-1/3 w-1/3 max-h-10 max-w-10" />
    </span>
  );
}

export default function NoteCover({ note, className, alt }: { note: CoverNote; className: string; alt?: string }) {
  const sources = coverCandidates(note);
  return <CoverImage key={JSON.stringify([note.id, sources])} sources={sources} alt={alt ?? note.title} className={className} />;
}

/** A cover for a save known only by id and maybe a thumbnail (chat cards, Home). */
export function Thumb({ note, className = "thumb" }: { note?: CoverNote | null; className?: string }) {
  if (!note) return <span className={className} aria-hidden="true" />;
  return <NoteCover note={note} className={className} alt="" />;
}
