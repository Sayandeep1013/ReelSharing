"use client";

import { useState } from "react";
import Link from "next/link";
import { toast } from "sonner";
import { ChevronRight, Download, ExternalLink, KeyRound, Loader2, LogOut, Moon, Smartphone, Sun } from "lucide-react";
import ThemeSwitch, { useTheme } from "@/components/ThemeSwitch";
import { ANDROID_APP_URL } from "@/components/Brand";
import { errorMessage, fetchCollections, fetchNotes } from "@/lib/api";
import { signOut } from "@/lib/auth";
import { useVault } from "@/lib/vault";

export default function Settings() {
  const v = useVault();
  const { shown } = useTheme();
  const [saving, setSaving] = useState(false);
  const [leaving, setLeaving] = useState(false);

  /** Every save (with what was read from it) and the collections, in one JSON file. */
  async function saveCopy() {
    if (saving || !v.token) return;
    setSaving(true);
    try {
      const [notes, collections] = await Promise.all([fetchNotes(v.token), fetchCollections(v.token)]);
      const file = { app: "ReelSharing", made_at: new Date().toISOString(), notes: notes.notes ?? [], collections: collections.collections ?? [] };
      const url = URL.createObjectURL(new Blob([JSON.stringify(file, null, 2)], { type: "application/json" }));
      const a = document.createElement("a");
      a.href = url;
      a.download = `reelsharing-saves-${new Date().toISOString().slice(0, 10)}.json`;
      document.body.appendChild(a);
      a.click();
      a.remove();
      window.setTimeout(() => URL.revokeObjectURL(url), 10_000);
      toast.success(`Saved a copy of ${file.notes.length} ${file.notes.length === 1 ? "save" : "saves"}`);
    } catch (err: unknown) {
      toast.error(errorMessage(err, "Couldn’t make the copy. Try again."));
    } finally {
      setSaving(false);
    }
  }

  async function leave() {
    if (leaving || !confirm("Sign out of ReelSharing on this browser?")) return;
    setLeaving(true);
    await signOut();
  }

  const who = v.user.email ? `Signed in as ${v.user.email}` : "";

  return (
    <div className="set">
      <h1>Settings</h1>

      <h2>Look</h2>
      <div className="line">
        {shown === "dark" ? <Moon className="size-5" aria-hidden="true" /> : <Sun className="size-5" aria-hidden="true" />}
        <div className="w">Theme<span>Match device follows your phone or computer.</span></div>
        <ThemeSwitch all />
      </div>

      <h2>AI</h2>
      <Link href="/settings/ai-keys" className="line">
        <KeyRound className="size-5" aria-hidden="true" />
        <div className="w">AI keys<span>Add your own keys and pick their models, or see how many free reels are left</span></div>
        <ChevronRight className="size-5 text-dim" aria-hidden="true" />
      </Link>

      <h2>Your saves</h2>
      <button type="button" className="line" onClick={saveCopy} disabled={saving}>
        {saving ? <Loader2 className="size-5 spin" aria-hidden="true" /> : <Download className="size-5" aria-hidden="true" />}
        <div className="w">Save a copy<span>All your saves and collections in one file</span></div>
        <ChevronRight className="size-5 text-dim" aria-hidden="true" />
      </button>

      <h2>App</h2>
      <a href={ANDROID_APP_URL} target="_blank" rel="noopener noreferrer" className="line">
        <Smartphone className="size-5" aria-hidden="true" />
        <div className="w">Get the Android app<span>Share from any app, reminders and chat</span></div>
        <ExternalLink className="size-5 text-dim" aria-hidden="true" />
      </a>
      <button type="button" className="line" onClick={leave} disabled={leaving}>
        <LogOut className="size-5" aria-hidden="true" />
        <div className="w">Sign out{who && <span>{who}</span>}</div>
        <ChevronRight className="size-5 text-dim" aria-hidden="true" />
      </button>
    </div>
  );
}
