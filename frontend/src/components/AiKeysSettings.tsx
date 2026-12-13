"use client";

import { useCallback, useEffect, useState } from "react";
import Link from "next/link";
import { toast } from "sonner";
import { ArrowLeft, ExternalLink, Loader2 } from "lucide-react";
import { deleteAiKey, fetchAiKeys, saveAiKey } from "@/lib/api";
import { useAccessToken } from "@/lib/use-access-token";
import type { AiAccount, AiKeyStatus, AiMode } from "@/types";

const MODE: Record<AiMode, { label: string; detail: string }> = {
  own: { label: "Your keys", detail: "New saves run on your own keys." },
  free: { label: "Free reels", detail: "New saves run on ReelSharing’s keys until your free reels run out." },
  none: { label: "No key", detail: "Free reels are used up. New saves are kept, and wait until you add a Groq key." },
};

function keyStatus(k: AiKeyStatus): { text: string; tone: string } {
  if (!k.set) return { text: "Not added", tone: "text-dim" };
  const masked = `•••• ${k.last4 ?? ""}`;
  if (k.status === "invalid") return { text: `${masked} · Rejected`, tone: "text-danger" };
  if (k.status === "limited") return { text: `${masked} · Hit its limit`, tone: "text-link" };
  return { text: `${masked} · Working`, tone: "text-ink" };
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
    <div className="box p-5 space-y-3">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div className="space-y-1">
          <div className="flex items-center gap-2">
            <h2 className="text-[24px]">{k.label}</h2>
            <span className={`chip ${k.required ? "bg-signal text-on-signal" : ""}`}>{k.required ? "Needed" : "Optional"}</span>
          </div>
          <p className="text-sm text-dim">{k.purpose}</p>
        </div>
        {k.get_key_url && (
          <a href={k.get_key_url} target="_blank" rel="noopener noreferrer" className="inline-flex items-center gap-1 text-sm font-semibold text-link">
            Get a free key <ExternalLink className="size-3.5" aria-hidden="true" />
          </a>
        )}
      </div>

      <p className={`text-sm font-semibold font-mono ${status.tone}`}>{status.text}</p>
      {k.set && k.last_error && <p className="text-sm text-danger">{k.last_error}</p>}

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
          className="field flex-1"
        />
        <button type="submit" disabled={busy !== null || !draft.trim() || !token} className="cta">
          {busy === "save" ? <><Loader2 className="size-4 spin" aria-hidden="true" /> Checking the key…</> : "Save the key"}
        </button>
        {k.set && (
          <button type="button" onClick={remove} disabled={busy !== null || !token} className="soft">
            {busy === "remove" ? "Removing…" : "Remove it"}
          </button>
        )}
      </form>

      {error && <p className="text-sm font-semibold text-danger">{error}</p>}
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
    <div className="max-w-3xl space-y-4">
      <Link href="/settings" className="quiet text-sm"><ArrowLeft className="size-4" aria-hidden="true" />Settings</Link>
      <div className="space-y-3 pb-2">
        <h1 className="text-[46px]">AI keys</h1>
        <p className="text-dim leading-relaxed">
          Each save uses AI to listen to, look at and write down the video. Your first {limit} reels are free
          on ReelSharing’s keys; after that, add your own free Groq key.
        </p>
        {account && (
          <div className="space-y-2 pt-1">
            <div className="flex flex-wrap gap-2">
              <span className="chip">Now using: {MODE[account.mode]?.label ?? account.mode}</span>
              <span className="chip">Free reels: <span className="font-mono">{account.free_reels.used}</span> used, <span className="font-mono">{account.free_reels.left}</span> left</span>
            </div>
            <p className="text-sm text-dim">{MODE[account.mode]?.detail}</p>
          </div>
        )}
      </div>

      {loadError ? (
        <div className="note-line bad flex-wrap">
          <span className="flex-1">{loadError}</span>
          <button type="button" onClick={load} className="soft">Try again</button>
        </div>
      ) : !account ? (
        <div className="space-y-3" aria-busy="true" aria-label="Loading your AI keys">
          {[0, 1].map((i) => <div key={i} className="pulse h-40 rounded-2xl" />)}
        </div>
      ) : (
        account.keys.map((k) => <KeyRow key={k.provider} k={k} token={token} onChange={setAccount} />)
      )}
    </div>
  );
}
