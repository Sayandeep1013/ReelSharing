"use client";

import { NoteStatus } from "@/types";
import { CircleCheck, CircleX, Clock, Loader2 } from "lucide-react";

const LABELS: Record<NoteStatus, string> = {
  pending: "Waiting its turn",
  downloading: "Getting the video",
  extracting: "Taking frames",
  transcribing: "Listening",
  analyzing: "Looking at it",
  embedding: "Indexing",
  researching: "Looking things up",
  summarizing: "Writing it down",
  done: "Ready",
  failed: "Couldn’t read it",
};

interface Props {
  status: NoteStatus;
  message?: string | null;
  /** On top of a cover picture: always light text. */
  onCover?: boolean;
}

export default function JobStatusBadge({ status, message, onCover = false }: Props) {
  const label = LABELS[status] ?? LABELS.pending;
  const working = !["done", "failed", "pending"].includes(status);
  const icon = status === "done" ? <CircleCheck className="size-3.5" aria-hidden="true" />
    : status === "failed" ? <CircleX className="size-3.5" aria-hidden="true" />
    : status === "pending" ? <Clock className="size-3.5" aria-hidden="true" />
    : <Loader2 className="size-3.5 spin" aria-hidden="true" />;
  const tone = onCover ? "bg-[#0E0E0CCC] text-[#F2EFE8]"
    : status === "failed" ? "bg-raised text-danger"
    : working ? "bg-raised text-ink"
    : "bg-raised text-dim";

  return (
    <span className={`inline-flex flex-col items-center gap-1 ${onCover ? "" : "sm:flex-row sm:gap-2"}`}>
      <span className={`inline-flex items-center gap-1.5 px-2.5 py-1 rounded-full text-[12.5px] font-semibold ${tone}`}>
        {working && !onCover ? <span className="text-signal inline-flex">{icon}</span> : icon}
        {label}
      </span>
      {message && working && (
        <span className={`text-[12px] truncate max-w-[200px] ${onCover ? "text-[#C9C5BB]" : "text-dim"}`}>{message}</span>
      )}
    </span>
  );
}
