"use client";

import { useRef, useState } from "react";
import { useRouter } from "next/navigation";
import { formatDistanceToNow } from "date-fns";
import { toast } from "sonner";
import { Bell, Check, Shuffle, X } from "lucide-react";
import NoteCover from "@/components/NoteCover";
import { pileOrder, useVault } from "@/lib/vault";
import type { Note } from "@/types";
import RemindMenu from "./RemindMenu";

const OUT = 90;        // a drag past this many pixels sends the card
const CLICK = 6;       // less than this is a click: open the save

/** Where card z (0 = top) sits in the pile. */
const pose = (z: number) => `translateY(${z * -24}px) scale(${1 - z * 0.06}) rotate(${z <= 0 ? 0 : z > 1 ? 1.4 : -1.2 * z}deg)`;

function caption(n: Note) {
  const saved = `Saved ${formatDistanceToNow(new Date(n.created_at), { addSuffix: true })}`;
  if (n.remind_at && Date.parse(n.remind_at) <= Date.now()) return `Reminder due. ${saved}`;
  const open = (n.next_actions ?? []).filter((a) => !a.done).length;
  if ((n.user_state ?? "new") === "new") return `Never opened. ${saved}`;
  return open ? `${open} ${open === 1 ? "thing" : "things"} to try. ${saved}` : saved;
}

/**
 * The pile of saves on Home. Drag right (or Done) marks a save done; drag left (or Not now)
 * sends it to the back. Remind me sets a reminder and sends it back too. Everything has Undo.
 */
export default function Deck() {
  const v = useVault();
  const router = useRouter();
  const pile = pileOrder(v.notes, v.later);
  const top = pile[0];
  const deckRef = useRef<HTMLDivElement>(null);
  const drag = useRef({ on: false, x0: 0, x: 0 });
  const busy = useRef(false);
  // Bumped after every move so the cards are drawn fresh, without styles left from the animation.
  const [gen, setGen] = useState(0);
  const [menu, setMenu] = useState(false);

  const cards = () => [...(deckRef.current?.children ?? [])].reverse() as HTMLElement[]; // [top, 2nd, 3rd]

  function sendBack(id: string) {
    const before = v.later;
    v.setLater((prev) => [...prev.filter((x) => x !== id), id]);
    return () => v.setLater(() => before);
  }

  function fling(way: "right" | "left") {
    if (!top || busy.current) return;
    busy.current = true;
    const note = top;
    const el = cards()[0];
    if (el) {
      el.style.transition = "transform .28s ease-in, opacity .28s";
      el.style.opacity = "0";
      el.style.transform = `translate(${way === "right" ? 420 : -420}px, 40px) rotate(${way === "right" ? 24 : -24}deg)`;
    }
    window.setTimeout(async () => {
      busy.current = false;
      setGen((g) => g + 1);
      if (way === "left") {
        const undo = sendBack(note.id);
        toast("Back of the pile", { action: { label: "Undo", onClick: undo } });
        return;
      }
      const before = note.user_state ?? "opened";
      if (await v.setState(note.id, "done")) {
        toast("Marked done", { action: { label: "Undo", onClick: () => { v.setState(note.id, before); } } });
      }
    }, 240);
  }

  async function remind(at: string | null, label: string) {
    setMenu(false);
    if (!top) return;
    const note = top;
    const before = note.remind_at;
    if (!(await v.setReminder(note.id, at))) return;
    const undoOrder = at ? sendBack(note.id) : () => {};
    setGen((g) => g + 1);
    toast(at ? `I’ll remind you ${label}` : "Reminder cleared", {
      action: { label: "Undo", onClick: () => { undoOrder(); v.setReminder(note.id, before); } },
    });
  }

  function shuffle() {
    if (pile.length < 2 || busy.current) return;
    busy.current = true;
    cards().forEach((c, i) => {
      c.style.transition = "transform .22s";
      c.style.transform = `translateX(${(i - 1) * 60}px) rotate(${(i - 1) * 11}deg)`;
    });
    const rest = pile.slice(1).map((n) => n.id);
    for (let i = rest.length - 1; i > 0; i--) {
      const j = Math.floor(Math.random() * (i + 1));
      [rest[i], rest[j]] = [rest[j], rest[i]];
    }
    window.setTimeout(() => {
      busy.current = false;
      v.setLater(() => [...rest, pile[0].id]);
      setGen((g) => g + 1);
    }, 240);
  }

  function down(e: React.PointerEvent<HTMLElement>) {
    if (e.button !== 0 || busy.current) return;
    drag.current = { on: true, x0: e.clientX, x: 0 };
    e.currentTarget.setPointerCapture(e.pointerId);
    e.currentTarget.style.transition = "none";
  }

  function move(e: React.PointerEvent<HTMLElement>) {
    if (!drag.current.on) return;
    const x = e.clientX - drag.current.x0;
    drag.current.x = x;
    const [card, ...rest] = cards();
    card.style.transform = `translateX(${x}px) rotate(${x / 18}deg)`;
    const stamps = card.querySelectorAll<HTMLElement>(".stamp");
    stamps[0].style.opacity = String(x / 80);
    stamps[1].style.opacity = String(-x / 80);
    rest.forEach((b, i) => { b.style.transition = "none"; b.style.transform = pose(i + 1 - Math.min(1, Math.abs(x) / 120)); });
  }

  function up(e: React.PointerEvent<HTMLElement>) {
    if (!drag.current.on) return;
    drag.current.on = false;
    const x = drag.current.x;
    const [card, ...rest] = cards();
    if (Math.abs(x) < CLICK && e.type === "pointerup") {
      card.style.transform = pose(0);
      router.push(`/note/${top.id}`);
      return;
    }
    if (Math.abs(x) > OUT) { fling(x > 0 ? "right" : "left"); return; }
    card.style.transition = "transform .35s cubic-bezier(.2,1.3,.4,1)";
    card.style.transform = pose(0);
    card.querySelectorAll<HTMLElement>(".stamp").forEach((s) => { s.style.opacity = "0"; });
    rest.forEach((b, i) => { b.style.transition = ""; b.style.transform = pose(i + 1); });
  }

  function key(e: React.KeyboardEvent) {
    const way = ({ ArrowRight: "right", ArrowLeft: "left" } as const)[e.key as "ArrowRight" | "ArrowLeft"];
    if (way) { e.preventDefault(); fling(way); }
    else if (e.key === "Enter") router.push(`/note/${top.id}`);
  }

  if (!top) {
    return (
      <div className="empty-deck">
        <p>Nothing left in the pile. New saves land here, and so does anything you get a reminder about.</p>
      </div>
    );
  }

  return (
    <>
      <div className="deck" ref={deckRef} aria-label="Your pile of saves. Arrow right marks the top one done, arrow left sends it to the back.">
        {pile.slice(0, 3).map((n, z) => (
          <article key={`${n.id}-${gen}`} className="card" style={{ transform: pose(z) }}
            tabIndex={z ? -1 : 0} aria-hidden={z ? true : undefined} aria-label={z ? undefined : n.title}
            {...(z === 0 ? { onPointerDown: down, onPointerMove: move, onPointerUp: up, onPointerCancel: up, onKeyDown: key } : {})}>
            <NoteCover note={n} className="w-full h-full" alt="" />
            <div className="stamp r"><Check className="size-[18px]" aria-hidden="true" />Done</div>
            <div className="stamp l"><X className="size-[18px]" aria-hidden="true" />Not now</div>
            <div className="cap"><h3>{n.title}</h3><p>{caption(n)}</p></div>
          </article>
        )).reverse()}
      </div>
      <div className="acts relative">
        <button type="button" onClick={() => fling("left")}><span><X className="size-5" aria-hidden="true" /></span>Not now</button>
        <button type="button" onClick={() => setMenu((m) => !m)} aria-haspopup="menu" aria-expanded={menu}>
          <span><Bell className="size-5" aria-hidden="true" /></span>Remind me
        </button>
        <button type="button" className="yes" onClick={() => fling("right")}><span><Check className="size-5" aria-hidden="true" /></span>Done</button>
        <button type="button" onClick={shuffle} disabled={pile.length < 2}><span><Shuffle className="size-5" aria-hidden="true" /></span>Shuffle</button>
        {menu && <RemindMenu className="left-16 bottom-full mb-2" hasReminder={Boolean(top.remind_at)} onPick={remind} onClose={() => setMenu(false)} />}
      </div>
    </>
  );
}
