"use client";

import { useEffect, useState } from "react";
import { NoteFrame } from "@/types";
import { X } from "lucide-react";

function formatTime(seconds: number) {
  const m = Math.floor(seconds / 60);
  const s = Math.floor(seconds % 60);
  return `${m}:${String(s).padStart(2, "0")}`;
}

export default function KeyFrameGallery({ frames }: { frames: NoteFrame[] }) {
  const [lightbox, setLightbox] = useState<NoteFrame | null>(null);
  const withImages = frames.filter((f) => f.public_url);

  useEffect(() => {
    if (!lightbox) return;
    const key = (e: KeyboardEvent) => { if (e.key === "Escape") setLightbox(null); };
    window.addEventListener("keydown", key);
    return () => window.removeEventListener("keydown", key);
  }, [lightbox]);

  if (!withImages.length) return <p className="text-sm text-dim">No frames were kept for this video.</p>;

  return (
    <>
      <div className="grid grid-cols-3 sm:grid-cols-4 lg:grid-cols-5 gap-2.5">
        {withImages.map((frame) => (
          <button key={frame.frame_index} type="button" onClick={() => setLightbox(frame)}
            className="group relative rounded-xl overflow-hidden aspect-[3/4] bg-raised"
            aria-label={`Frame at ${formatTime(frame.timestamp_seconds)}${frame.description ? `: ${frame.description}` : ""}`}>
            {/* eslint-disable-next-line @next/next/no-img-element */}
            <img src={frame.public_url!} alt="" loading="lazy" referrerPolicy="no-referrer"
              className="w-full h-full object-cover group-hover:scale-105 transition-transform duration-200" />
            <span className="absolute bottom-1.5 left-1.5 px-1.5 py-0.5 rounded-md bg-[#0E0E0CCC] text-[#F2EFE8] text-[11px] font-mono">
              {formatTime(frame.timestamp_seconds)}
            </span>
          </button>
        ))}
      </div>

      {lightbox && (
        <div className="fixed inset-0 bg-[#0E0E0CF2] z-50 flex items-center justify-center p-4" onClick={() => setLightbox(null)}
          role="dialog" aria-modal="true" aria-label={`Frame at ${formatTime(lightbox.timestamp_seconds)}`}>
          <button type="button" className="absolute top-4 right-4 p-2 rounded-xl bg-white/10 text-white hover:bg-white/20" onClick={() => setLightbox(null)} aria-label="Close">
            <X className="size-5" aria-hidden="true" />
          </button>
          <div className="max-w-3xl w-full" onClick={(e) => e.stopPropagation()}>
            {/* eslint-disable-next-line @next/next/no-img-element */}
            <img src={lightbox.public_url!} alt="" referrerPolicy="no-referrer" className="w-full max-h-[75vh] object-contain rounded-xl" />
            <div className="mt-4 space-y-2 text-[#F2EFE8]">
              <span className="inline-block px-2 py-0.5 rounded-md bg-signal text-on-signal text-[12px] font-mono">{formatTime(lightbox.timestamp_seconds)}</span>
              {lightbox.description && <p className="text-sm leading-relaxed opacity-85">{lightbox.description}</p>}
              {lightbox.ocr_text && <p className="text-xs font-mono opacity-60">Text on screen: {lightbox.ocr_text}</p>}
            </div>
          </div>
        </div>
      )}
    </>
  );
}
