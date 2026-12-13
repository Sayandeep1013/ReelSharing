"use client";

import { useEffect, useRef } from "react";
import Link from "next/link";
import { usePathname, useRouter } from "next/navigation";
import {
  Folder, House, KeyRound, LayoutGrid, MessageCircle, Plus, Search, Settings, SquareCheckBig, X,
} from "lucide-react";
import { Wordmark } from "@/components/Brand";
import ThemeSwitch from "@/components/ThemeSwitch";
import SubmitVideo from "@/components/SubmitVideo";
import { isReady, openTodos, useVault } from "@/lib/vault";
import type { ProcessResponse } from "@/types";

type NavItem = { href: string; label: string; icon: React.ReactNode; count?: number; wide?: boolean; match?: string[] };

function isActive(pathname: string, item: NavItem) {
  return [item.href, ...(item.match ?? [])].some((p) => pathname === p || (p !== "/settings" && pathname.startsWith(p + "/")));
}

export default function AppShell({ children }: { children: React.ReactNode }) {
  const pathname = usePathname();
  const router = useRouter();
  const v = useVault();
  const searchRef = useRef<HTMLInputElement>(null);

  const saves = v.notes.filter(isReady).length;
  const todos = openTodos(v.notes).length;
  const main: NavItem[] = [
    { href: "/dashboard", label: "Home", icon: <House className="size-5" aria-hidden="true" /> },
    { href: "/saves", label: "Saves", icon: <LayoutGrid className="size-5" aria-hidden="true" />, count: v.notesLoaded ? saves : undefined, match: ["/note"] },
    { href: "/ask", label: "Ask", icon: <MessageCircle className="size-5" aria-hidden="true" /> },
    { href: "/todos", label: "To-dos", icon: <SquareCheckBig className="size-5" aria-hidden="true" />, count: v.notesLoaded ? todos : undefined },
    { href: "/collections", label: "Collections", icon: <Folder className="size-5" aria-hidden="true" />, count: v.collectionsLoaded ? v.collections.length : undefined },
  ];
  const more: NavItem[] = [
    { href: "/settings/ai-keys", label: "AI keys", icon: <KeyRound className="size-5" aria-hidden="true" />, wide: true },
    { href: "/settings", label: "Settings", icon: <Settings className="size-5" aria-hidden="true" /> },
  ];
  const link = (item: NavItem) => {
    const active = item.href === "/settings" ? pathname === "/settings" : isActive(pathname, item);
    return (
      <Link key={item.href} href={item.href} className={`go${item.wide ? " wide" : ""}`} aria-current={active ? "page" : undefined}>
        {item.icon}<span>{item.label}</span>
        {item.count !== undefined && item.count > 0 && <em aria-label={`, ${item.count}`}>{item.count}</em>}
      </Link>
    );
  };

  // "/" anywhere puts the cursor in the search box, as on most sites with one.
  useEffect(() => {
    function onKey(e: KeyboardEvent) {
      const t = e.target as HTMLElement | null;
      if (e.key !== "/" || e.metaKey || e.ctrlKey || e.altKey) return;
      if (t && (t.closest("input, textarea, select, [contenteditable=true]"))) return;
      e.preventDefault();
      searchRef.current?.focus();
    }
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, []);

  function search(q: string) {
    v.setQuery(q);
    if (pathname !== "/saves" && q.trim()) router.push("/saves");
  }

  const showKeyNotice = v.ai && v.ai.mode !== "own" && (pathname === "/dashboard" || pathname === "/saves");

  return (
    <div className="app">
      <nav className="rail" aria-label="Main">
        <Link href="/dashboard" aria-label="ReelSharing home" className="brand"><Wordmark /></Link>
        {main.map(link)}
        <hr />
        {more.map(link)}
        <div className="grow" />
        <ThemeSwitch />
      </nav>
      <main className="main" id="main">
        <div className="bar">
          <label className="find">
            <Search className="size-5 flex-none" aria-hidden="true" />
            <input ref={searchRef} value={v.query} onChange={(e) => search(e.target.value)} type="search"
              placeholder="Search your saves" aria-label="Search your saves" />
            {v.query && (
              <button type="button" onClick={() => search("")} aria-label="Clear the search" className="quiet">
                <X className="size-4" aria-hidden="true" />
              </button>
            )}
          </label>
          <button type="button" className="cta" onClick={() => v.setAddOpen(true)} aria-label="Add a video">
            <Plus className="size-5" aria-hidden="true" /><span>Add a video</span>
          </button>
        </div>
        {showKeyNotice && v.ai && (
          <Link href="/settings/ai-keys" className="note-line mb-6 hover:text-link">
            <KeyRound className="size-[18px]" aria-hidden="true" />
            {v.ai.mode === "free" && v.ai.left > 0
              ? `${v.ai.left} free ${v.ai.left === 1 ? "reel" : "reels"} left. Add your free Groq key to keep going.`
              : "Add your AI key to read new saves."}
          </Link>
        )}
        {children}
      </main>
      {v.addOpen && <AddVideo onClose={() => v.setAddOpen(false)} />}
    </div>
  );
}

function AddVideo({ onClose }: { onClose: () => void }) {
  const v = useVault();
  const box = useRef<HTMLDivElement>(null);

  useEffect(() => {
    const before = document.activeElement as HTMLElement | null;
    box.current?.querySelector<HTMLInputElement>("input")?.focus();
    function onKey(e: KeyboardEvent) { if (e.key === "Escape") onClose(); }
    window.addEventListener("keydown", onKey);
    return () => { window.removeEventListener("keydown", onKey); before?.focus?.(); };
  }, [onClose]);

  function submitted(_id: string, ai?: ProcessResponse["ai"]) {
    if (ai) v.setAi({ mode: ai.mode, left: ai.free_left });
    v.refreshNotes(true);
    v.refreshRecap();
    onClose();
  }

  return (
    <div className="fixed inset-0 z-50 grid place-items-start justify-center bg-black/50 p-4 pt-[12vh]" onMouseDown={(e) => { if (e.target === e.currentTarget) onClose(); }}>
      <div ref={box} role="dialog" aria-modal="true" aria-labelledby="add-title" className="box w-full max-w-xl p-6 shadow-2xl">
        <div className="flex items-center justify-between mb-4">
          <h2 id="add-title" className="text-[32px]">Add a video</h2>
          <button type="button" onClick={onClose} className="quiet p-2" aria-label="Close"><X className="size-5" aria-hidden="true" /></button>
        </div>
        {v.token ? <SubmitVideo token={v.token} onSubmitted={submitted} /> : <p className="text-dim">One moment…</p>}
      </div>
    </div>
  );
}
