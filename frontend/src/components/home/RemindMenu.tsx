"use client";

import { useEffect, useRef } from "react";
import { BellOff, CalendarDays } from "lucide-react";
import { reminderPresets } from "@/lib/memory";

/** "Remind me": the same three choices as the phone, plus clearing one that is set. */
export default function RemindMenu({ onPick, onClose, hasReminder, className = "" }: {
  onPick: (at: string | null, label: string) => void;
  onClose: () => void;
  hasReminder: boolean;
  className?: string;
}) {
  const box = useRef<HTMLDivElement>(null);
  useEffect(() => {
    box.current?.querySelector("button")?.focus();
    function away(e: PointerEvent) { if (box.current && !box.current.contains(e.target as Node)) onClose(); }
    function key(e: KeyboardEvent) { if (e.key === "Escape") { e.stopPropagation(); onClose(); } }
    document.addEventListener("pointerdown", away, true);
    document.addEventListener("keydown", key, true);
    return () => { document.removeEventListener("pointerdown", away, true); document.removeEventListener("keydown", key, true); };
  }, [onClose]);
  return (
    <div ref={box} className={`menu ${className}`} role="menu" aria-label="Remind me">
      <p className="menu-title">Remind me</p>
      {reminderPresets().map((p) => (
        <button key={p.label} type="button" role="menuitem" onClick={() => onPick(p.value, p.label.toLowerCase())}>
          <CalendarDays className="size-4 text-dim" aria-hidden="true" />{p.label}, 9:00 am
        </button>
      ))}
      {hasReminder && (
        <button type="button" role="menuitem" onClick={() => onPick(null, "")}>
          <BellOff className="size-4 text-dim" aria-hidden="true" />Clear the reminder
        </button>
      )}
    </div>
  );
}
