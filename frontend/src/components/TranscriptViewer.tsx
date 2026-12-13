"use client";

import { useState } from "react";
import { TranscriptSegment } from "@/types";
import { Search } from "lucide-react";

function formatTime(seconds: number) {
  const m = Math.floor(seconds / 60);
  const s = Math.floor(seconds % 60);
  return `${m}:${String(s).padStart(2, "0")}`;
}

/** The words with every match marked. Plain text only: the transcript is never read as HTML. */
function Marked({ text, find }: { text: string; find: string }) {
  if (!find) return <>{text}</>;
  const lower = text.toLowerCase();
  const needle = find.toLowerCase();
  const parts: React.ReactNode[] = [];
  let from = 0;
  for (let at = lower.indexOf(needle); at >= 0; at = lower.indexOf(needle, from)) {
    parts.push(text.slice(from, at), <mark key={at} className="bg-signal text-on-signal rounded px-0.5">{text.slice(at, at + find.length)}</mark>);
    from = at + find.length;
  }
  parts.push(text.slice(from));
  return <>{parts}</>;
}

export default function TranscriptViewer({ segments }: { segments: TranscriptSegment[] }) {
  const [search, setSearch] = useState("");
  const find = search.trim();
  const filtered = find ? segments.filter((s) => s.text.toLowerCase().includes(find.toLowerCase())) : segments;

  if (!segments.length) return <p className="text-sm text-dim">Nothing was said, or the words couldn’t be made out.</p>;

  return (
    <div className="space-y-3">
      <label className="find h-11 max-w-md">
        <Search className="size-4 flex-none" aria-hidden="true" />
        <input type="search" value={search} onChange={(e) => setSearch(e.target.value)} placeholder="Find a word" aria-label="Find a word in what was said" />
      </label>
      <div className="max-h-96 overflow-y-auto pr-1">
        {filtered.map((seg, i) => (
          <div key={i} className="flex gap-3 py-1.5 px-2 rounded-lg hover:bg-raised">
            <span className="shrink-0 w-11 text-[12px] font-mono text-signal mt-0.5">{formatTime(seg.start)}</span>
            <p className="leading-relaxed"><Marked text={seg.text} find={find} /></p>
          </div>
        ))}
        {filtered.length === 0 && <p className="text-sm text-dim py-6 text-center">Nothing matches “{find}”.</p>}
      </div>
    </div>
  );
}
