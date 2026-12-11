"use client";

import { useCallback, useEffect, useState } from "react";
import Link from "next/link";
import { toast } from "sonner";
import { ArrowLeft, Brain, ExternalLink, Loader2 } from "lucide-react";
import { deleteAiKey, fetchAiKeys, saveAiKey } from "@/lib/api";
import { useAccessToken } from "@/lib/use-access-token";
import type { AiAccount, AiKeyStatus, AiMode } from "@/types";

const MODE: Record<AiMode, { label: string; detail: string }> = {
  own: { label: "Your keys", detail: "New saves run on your own keys." },
  free: { label: "Free reels", detail: "New saves run on ReelSharing’s keys until your free reels run out." },
  none: { label: "No key", detail: "Free reels are used up. New saves are kept but wait until you add a Groq key." },
};

function keyStatus(k: AiKeyStatus): { text: string; tone: string } {
  if (!k.set) return { text: "Not set", tone: "text-[#8A8580]" };
  const masked = `•••• ${k.last4 ?? ""}`;
  if (k.status === "invalid") return { text: `${masked} · Rejected`, tone: "text-red-700" };
  if (k.status === "limited") return { text: `${masked} · Limit reached`, tone: "text-[#E85234]" };
  return { text: `${masked} · OK`, tone: "text-[#1C1C1C]" };
}

function KeyRow({ k, token, onChange }: { k: AiKeyStatus; token: string; onChange: (a: AiAccount) => void }) {
  const [draft, setDraft] = useState("");
  const [busy, setBusy] = useState<"save" | "remove" | null>(null);
  const [error, setError] = useState("");
  const status = keyStatus(k);

  async function save(e: React.FormEvent) {
    e.preventDefault();
    const key = draft.trim();
    if (!key || busy || !token) return;
    setBusy("save");
    setError("");
    try {
      onChange(await saveAiKey(token, k.provider, key));
      setDraft("");
      toast.success(`${k.label} key saved`);
    } catch (err: unknown) {
      setError(err instanceof Error ? err.message : "Could not save the key");
    } finally {
      setBusy(null);
    }
  }

  async function remove() {
    if (busy || !token || !confirm(`Remove your ${k.label} key?`)) return;
    setBusy("remove");
    setError("");
    try {
      onChange(await deleteAiKey(token, k.provider));
      toast.success(`${k.label} key removed`);
    } catch (err: unknown) {
      setError(err instanceof Error ? err.message : "Could not remove the key");
    } finally {
      setBusy(null);
    }
  }

  return (
    <div className="border-2 border-[#1C1C1C] bg-[#E8E4DC] p-5 space-y-3">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div className="space-y-1">
          <div className="flex items-center gap-2">
            <h2 className="font-black text-sm uppercase tracking-wide">{k.label}</h2>
            {k.required ? (
              <span className="px-2 py-0.5 text-[10px] font-black uppercase tracking-wider bg-[#E85234] text-white border border-[#1C1C1C]">
                Required
              </span>
            ) : (
              <span className="px-2 py-0.5 text-[10px] font-bold uppercase tracking-wider border border-[#1C1C1C]/40 text-[#6B6560]">
                Optional
              </span>
            )}
          </div>
          <p className="text-xs text-[#6B6560]">{k.purpose}</p>
        </div>
        {k.get_key_url && (
          <a
            href={k.get_key_url}
            target="_blank"
            rel="noopener noreferrer"
            className="flex items-center gap-1 text-[10px] font-black uppercase tracking-wider text-[#E85234] border-b border-[#E85234]"
          >
            Get a free key <ExternalLink className="h-3 w-3" />
          </a>
        )}
      </div>

      <p className={`text-xs font-bold ${status.tone}`}>{status.text}</p>
      {k.set && k.last_error && <p className="text-xs text-red-700">{k.last_error}</p>}

      <form onSubmit={save} className="flex flex-col sm:flex-row gap-2">
        <input
          type="password"
          value={draft}
          onChange={(e) => setDraft(e.target.value)}
          placeholder={k.set ? "Paste a new key to replace it" : "Paste your key"}
          aria-label={`${k.label} key`}
          autoComplete="off"
          spellCheck={false}
          disabled={busy !== null}
          className="flex-1 px-3 py-2.5 border-2 border-[#1C1C1C] bg-[#F0EDE6] text-[#1C1C1C] text-sm placeholder-[#8A8580] focus:outline-none focus:border-[#E85234]"
        />
        <button
          type="submit"
          disabled={busy !== null || !draft.trim() || !token}
          className="px-5 py-2.5 bg-[#E85234] text-white text-[11px] font-black uppercase tracking-widest border-2 border-[#1C1C1C] shadow-[4px_4px_0px_#1C1C1C] hover:shadow-[2px_2px_0px_#1C1C1C] hover:translate-x-[2px] hover:translate-y-[2px] transition-all disabled:opacity-60 flex items-center justify-center gap-2"
        >
          {busy === "save" ? <><Loader2 className="h-3.5 w-3.5 animate-spin" /> Checking key…</> : "Save"}
        </button>
        {k.set && (
          <button
            type="button"
            onClick={remove}
            disabled={busy !== null || !token}
            className="px-4 py-2.5 text-[11px] font-black uppercase tracking-widest border-2 border-[#1C1C1C] text-[#6B6560] hover:text-red-600 hover:border-red-600 transition disabled:opacity-60"
          >
            {busy === "remove" ? "Removing…" : "Remove"}
          </button>
        )}
      </form>

      {error && <p className="text-xs font-bold text-red-700">{error}</p>}
    </div>
  );
}

export default function AiKeysSettings() {
  const { token } = useAccessToken();
  const [account, setAccount] = useState<AiAccount | null>(null);
  const [loadError, setLoadError] = useState("");

  const load = useCallback(async () => {
    if (!token) return;
    try {
      setAccount(await fetchAiKeys(token));
      setLoadError("");
    } catch (err: unknown) {
      setLoadError(err instanceof Error ? err.message : "Could not load your AI keys");
    }
  }, [token]);

  useEffect(() => { load(); }, [load]);

  const limit = account?.free_reels.limit ?? 5;

  return (
    <div
      className="min-h-screen text-[#1C1C1C]"
      style={{
        backgroundColor: "#F0EDE6",
        backgroundImage:
          "linear-gradient(rgba(28,28,28,0.045) 1px, transparent 1px), linear-gradient(90deg, rgba(28,28,28,0.045) 1px, transparent 1px)",
        backgroundSize: "48px 48px",
      }}
    >
      <header className="sticky top-0 z-30 border-b-2 border-[#1C1C1C]" style={{ backgroundColor: "#F0EDE6" }}>
        <div className="max-w-3xl mx-auto px-4 sm:px-6 h-14 flex items-center gap-3">
          <Link
            href="/dashboard"
            className="flex items-center gap-1.5 text-[#6B6560] hover:text-[#1C1C1C] transition text-[11px] font-black uppercase tracking-widest"
          >
            <ArrowLeft className="h-4 w-4" />
            <span className="hidden sm:inline">Dashboard</span>
          </Link>
          <div className="h-4 w-px bg-[#1C1C1C]/20" />
          <Brain className="h-4 w-4 text-[#E85234]" />
        </div>
      </header>

      <main className="max-w-3xl mx-auto px-4 sm:px-6 py-8 space-y-4">
        <div className="border-2 border-[#1C1C1C] bg-[#E8E4DC] p-6 space-y-3">
          <h1 className="text-2xl sm:text-3xl font-black leading-tight uppercase tracking-tight">AI keys</h1>
          <p className="text-sm text-[#6B6560] leading-relaxed">
            Each save uses AI to listen to, look at and summarise the video. Your first {limit} reels are free
            on ReelSharing’s keys; after that, add your own free Groq key.
          </p>
          {account && (
            <div className="space-y-2 pt-1">
              <div className="flex flex-wrap gap-2">
                <span className="px-2 py-0.5 text-[10px] font-black uppercase tracking-wider bg-[#1C1C1C] text-[#F0EDE6] border border-[#1C1C1C]">
                  Mode: {MODE[account.mode]?.label ?? account.mode}
                </span>
                <span className="px-2 py-0.5 text-[10px] font-black uppercase tracking-wider border border-[#1C1C1C]">
                  Free reels: {account.free_reels.used} used · {account.free_reels.left} left
                </span>
              </div>
              <p className="text-xs text-[#6B6560]">{MODE[account.mode]?.detail}</p>
            </div>
          )}
        </div>

        {loadError ? (
          <div className="p-4 border-2 border-red-600 bg-red-50 text-red-700 text-sm space-y-2">
            <p>{loadError}</p>
            <button type="button" onClick={load}
              className="px-3 py-1.5 text-[11px] font-black uppercase tracking-wider bg-[#E85234] text-white border-2 border-[#1C1C1C] shadow-[3px_3px_0px_#1C1C1C]">
              Try again
            </button>
          </div>
        ) : !account ? (
          <div className="flex items-center gap-3 py-8 justify-center">
            <div className="w-6 h-6 border-2 border-[#E85234] border-t-transparent animate-spin" />
            <p className="text-[11px] font-black uppercase tracking-widest text-[#6B6560]">Loading...</p>
          </div>
        ) : (
          account.keys.map((k) => <KeyRow key={k.provider} k={k} token={token} onChange={setAccount} />)
        )}
      </main>
    </div>
  );
}
