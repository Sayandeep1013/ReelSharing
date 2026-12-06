"use client";

import { useState } from "react";
import { Film } from "lucide-react";
import type { Note } from "@/types";

type CoverNote = Pick<Note, "id" | "title" | "thumbnail_url" | "note_frames">;

export function coverCandidates(note: CoverNote): string[] {
  const frameUrls = (note.note_frames ?? [])
    .slice()
    .sort((a, b) => a.frame_index - b.frame_index)
    .map((frame) => frame.public_url);
  return [...new Set([note.thumbnail_url, ...frameUrls].filter(
    (url): url is string => typeof url === "string" && /^https?:\/\//i.test(url.trim()),
  ).map((url) => url.trim()))].slice(0, 4);
}

function CoverImage({ sources, alt, className }: {
  sources: string[];
  alt: string;
  className: string;
}) {
  const [index, setIndex] = useState(0);
  const url = sources[index];
  if (url) {
    return (
      <img
        key={url}
        src={url}
        alt={alt}
        className={className}
        loading="lazy"
        onError={() => setIndex((current) => current === index ? current + 1 : current)}
      />
    );
  }
  return (
    <div aria-hidden="true" className="flex items-center justify-center h-full text-[#C4BFB8]">
      <Film className="h-10 w-10" />
    </div>
  );
}

export default function NoteCover({ note, className }: { note: CoverNote; className: string }) {
  const sources = coverCandidates(note);
  return <CoverImage key={JSON.stringify([note.id, sources])} sources={sources} alt={note.title} className={className} />;
}
