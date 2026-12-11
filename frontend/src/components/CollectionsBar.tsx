"use client";

import { useEffect, useRef, useState } from "react";
import Link from "next/link";
import { toast } from "sonner";
import { Check, KeyRound, Loader2, Pencil, RefreshCw, Sparkles, Trash2, X } from "lucide-react";
import {
  ApiError, deleteCollection, needsAiKey, organizeCollections, runCollectionCommand, updateCollection,
} from "@/lib/api";
import { collectionLabel, describeChange } from "@/lib/collections";
import type { AiMode, Collection, CollectionChange } from "@/types";

const COMMAND_MAX = 300;
// The background pass takes a while; look again a couple of times so new collections show up.
const ORGANIZE_REFRESH_MS = [20_000, 60_000];

interface Props {
  token: string;
  collections: Collection[];
  loaded: boolean;
  selectedId: string;
  onSelect: (collectionId: string) => void;
  onCollectionsChange: (collections: Collection[]) => void;
  reloadCollections: () => void;
  reloadNotes: () => void;
  /** The user has finished saves (so "Organize my vault" has something to do). */
  hasSaves: boolean;
  aiMode: AiMode | null;
}

function KeyNotice({ children }: { children: React.ReactNode }) {
  return (
    <Link href="/settings"
      className="flex items-center gap-2 px-4 py-2.5 border-2 border-[#1C1C1C] bg-[#FFF6CC] text-xs font-bold text-[#1C1C1C] hover:shadow-[3px_3px_0px_#1C1C1C] transition-all">
      <KeyRound className="h-4 w-4 shrink-0 text-[#E85234]" />
      {children}
    </Link>
  );
}

export default function CollectionsBar({
  token, collections, loaded, selectedId, onSelect, onCollectionsChange, reloadCollections, reloadNotes,
  hasSaves, aiMode,
}: Props) {
  const [editing, setEditing] = useState(false);
  const [renamingId, setRenamingId] = useState<string | null>(null);
  const [renameDraft, setRenameDraft] = useState("");
  const [busyId, setBusyId] = useState<string | null>(null);

  const [command, setCommand] = useState("");
  const [commandBusy, setCommandBusy] = useState(false);
  const [result, setResult] = useState<{ reply: string; changes: CollectionChange[] } | null>(null);
  const [commandError, setCommandError] = useState("");
  const [commandNeedsKey, setCommandNeedsKey] = useState(false);

  const [organizing, setOrganizing] = useState(false);
  const [organized, setOrganized] = useState<{ queued: number } | null>(null);
  const [organizeNeedsKey, setOrganizeNeedsKey] = useState(false);
  const timers = useRef<number[]>([]);

  useEffect(() => () => { timers.current.forEach((t) => window.clearTimeout(t)); }, []);
  // Leave edit mode when the last collection goes.
  useEffect(() => { if (collections.length === 0) { setEditing(false); setRenamingId(null); } }, [collections.length]);

  function startRename(c: Collection) {
    setRenamingId(c.id);
    setRenameDraft(c.name);
  }

  async function saveRename(e: React.FormEvent, c: Collection) {
    e.preventDefault();
    const name = renameDraft.trim().replace(/\s+/g, " ");
    if (!name || name === c.name) { setRenamingId(null); return; }
    if (!token || busyId) return;
    setBusyId(c.id);
    try {
      const updated = await updateCollection(token, c.id, { name });
      onCollectionsChange(collections.map((x) => (x.id === c.id ? { ...x, ...updated, count: updated.count ?? x.count } : x)));
      setRenamingId(null);
      toast.success(`Renamed to “${updated.name ?? name}”`);
    } catch (err: unknown) {
      toast.error(err instanceof ApiError && err.status === 409
        ? `You already have a collection called “${name}”.`
        : err instanceof Error ? err.message : "Could not rename the collection");
    } finally {
      setBusyId(null);
    }
  }

  async function remove(c: Collection) {
    if (!token || busyId) return;
    const saves = c.count === 1 ? "The 1 save in it stays" : `The ${c.count} saves in it stay`;
    if (!confirm(`Delete the collection “${collectionLabel(c)}”? ${saves} in your vault.`)) return;
    setBusyId(c.id);
    try {
      await deleteCollection(token, c.id);
      onCollectionsChange(collections.filter((x) => x.id !== c.id));
      if (selectedId === c.id) onSelect("");
      toast.success(`Deleted “${c.name}”`);
    } catch (err: unknown) {
      toast.error(err instanceof Error ? err.message : "Could not delete the collection");
    } finally {
      setBusyId(null);
    }
  }

  async function submitCommand(e: React.FormEvent) {
    e.preventDefault();
    const text = command.trim();
    if (!text || commandBusy || !token) return;
    setCommandBusy(true);
    setCommandError("");
    setCommandNeedsKey(false);
    setResult(null);
    try {
      const res = await runCollectionCommand(token, text);
      setResult({ reply: res.reply ?? "", changes: Array.isArray(res.changes) ? res.changes : [] });
      setCommand("");
      if (Array.isArray(res.collections)) onCollectionsChange(res.collections);
      else reloadCollections();
      reloadNotes();
    } catch (err: unknown) {
      if (needsAiKey(err)) setCommandNeedsKey(true);
      else setCommandError(err instanceof Error ? err.message : "Could not run that");
    } finally {
      setCommandBusy(false);
    }
  }

  async function organize() {
    if (!token || organizing) return;
    setOrganizing(true);
    setOrganizeNeedsKey(false);
    try {
      const res = await organizeCollections(token);
      const queued = typeof res.queued === "number" ? res.queued : 0;
      setOrganized({ queued });
      if (queued > 0) {
        timers.current.forEach((t) => window.clearTimeout(t));
        timers.current = ORGANIZE_REFRESH_MS.map((ms) => window.setTimeout(() => { reloadCollections(); reloadNotes(); }, ms));
      }
    } catch (err: unknown) {
      if (needsAiKey(err)) setOrganizeNeedsKey(true);
      else toast.error(err instanceof Error ? err.message : "Could not organize your vault");
    } finally {
      setOrganizing(false);
    }
  }

  const chipBase = "inline-flex items-center gap-1.5 px-2.5 py-1 border-2 border-[#1C1C1C] text-[11px] font-black uppercase tracking-wider transition-colors";
  const showOrganize = loaded && collections.length === 0 && hasSaves;

  return (
    <section aria-labelledby="collections-heading" className="border-2 border-[#1C1C1C] bg-[#E8E4DC] p-4 space-y-3">
      <div className="flex items-center justify-between gap-3">
        <h2 id="collections-heading" className="font-black text-[11px] uppercase tracking-widest text-[#1C1C1C]">
          Collections
        </h2>
        {collections.length > 0 && (
          <button type="button" onClick={() => { setEditing((v) => !v); setRenamingId(null); }}
            aria-pressed={editing}
            className="flex items-center gap-1 text-[10px] font-black uppercase tracking-wider text-[#6B6560] hover:text-[#1C1C1C] transition-colors">
            {editing ? <><Check className="h-3 w-3" /> Done</> : <><Pencil className="h-3 w-3" /> Edit</>}
          </button>
        )}
      </div>

      {!loaded ? (
        <div className="flex gap-2" aria-hidden="true">
          {Array.from({ length: 4 }).map((_, i) => (
            <div key={i} className="h-7 w-24 border-2 border-[#1C1C1C]/20 bg-[#F0EDE6]/60 animate-pulse" />
          ))}
        </div>
      ) : collections.length > 0 && (editing ? (
        <ul className="flex flex-wrap gap-2" aria-label="Edit collections">
          {collections.map((c) => (
            <li key={c.id}>
              {renamingId === c.id ? (
                <form onSubmit={(e) => saveRename(e, c)} className="flex items-center gap-1">
                  <input
                    type="text" value={renameDraft} autoFocus maxLength={40}
                    onChange={(e) => setRenameDraft(e.target.value)}
                    onKeyDown={(e) => { if (e.key === "Escape") setRenamingId(null); }}
                    aria-label={`New name for ${c.name}`}
                    disabled={busyId === c.id}
                    className="w-40 px-2 py-1 border-2 border-[#1C1C1C] bg-[#F0EDE6] text-[#1C1C1C] text-xs focus:outline-none focus:border-[#E85234]"
                  />
                  <button type="submit" disabled={busyId === c.id || !renameDraft.trim()} aria-label="Save name"
                    className="p-1.5 border-2 border-[#1C1C1C] bg-[#1C1C1C] text-[#F0EDE6] disabled:opacity-50">
                    {busyId === c.id ? <Loader2 className="h-3 w-3 animate-spin" /> : <Check className="h-3 w-3" />}
                  </button>
                  <button type="button" onClick={() => setRenamingId(null)} aria-label="Cancel renaming"
                    className="p-1.5 border-2 border-[#1C1C1C] text-[#6B6560] hover:text-[#1C1C1C]">
                    <X className="h-3 w-3" />
                  </button>
                </form>
              ) : (
                <span className={`${chipBase} bg-[#F0EDE6] text-[#1C1C1C]`}>
                  {collectionLabel(c)}
                  <button type="button" onClick={() => startRename(c)} disabled={busyId !== null}
                    aria-label={`Rename ${c.name}`} title="Rename"
                    className="ml-1 opacity-50 hover:opacity-100 disabled:opacity-30">
                    <Pencil className="h-3 w-3" />
                  </button>
                  <button type="button" onClick={() => remove(c)} disabled={busyId !== null}
                    aria-label={`Delete ${c.name}`} title="Delete (saves stay)"
                    className="opacity-50 hover:opacity-100 hover:text-red-700 disabled:opacity-30">
                    {busyId === c.id ? <Loader2 className="h-3 w-3 animate-spin" /> : <Trash2 className="h-3 w-3" />}
                  </button>
                </span>
              )}
            </li>
          ))}
        </ul>
      ) : (
        <div role="group" aria-label="Filter saves by collection" className="flex flex-wrap gap-2">
          <button type="button" onClick={() => onSelect("")} aria-pressed={selectedId === ""}
            className={`${chipBase} ${selectedId === ""
              ? "bg-[#1C1C1C] text-[#F0EDE6]" : "bg-[#F0EDE6] text-[#1C1C1C] hover:bg-[#E0DCD4]"}`}>
            All
          </button>
          {collections.map((c) => {
            const active = selectedId === c.id;
            return (
              <button key={c.id} type="button" onClick={() => onSelect(active ? "" : c.id)} aria-pressed={active}
                title={c.description ?? undefined}
                className={`${chipBase} ${active
                  ? "bg-[#1C1C1C] text-[#F0EDE6]" : "bg-[#F0EDE6] text-[#1C1C1C] hover:bg-[#E0DCD4]"}`}>
                <span>{collectionLabel(c)}</span>
                <span className={`text-[10px] font-bold ${active ? "text-[#F0EDE6]/70" : "text-[#8A8580]"}`}
                  aria-hidden="true">
                  {c.count}
                </span>
                <span className="sr-only">, {c.count} {c.count === 1 ? "save" : "saves"}</span>
              </button>
            );
          })}
        </div>
      ))}

      {loaded && collections.length === 0 && !hasSaves && (
        <p className="text-xs text-[#6B6560]">Collections appear here as your saves are processed.</p>
      )}

      {showOrganize && (
        <div className="space-y-2" aria-live="polite">
          {organized ? (
            organized.queued > 0 ? (
              <div className="flex flex-wrap items-center gap-2 text-xs text-[#1C1C1C]">
                <span>
                  Organizing {organized.queued} {organized.queued === 1 ? "save" : "saves"} in the background.
                  Collections show up here in a minute or two; you can keep using the vault.
                </span>
                <button type="button" onClick={() => { reloadCollections(); reloadNotes(); }}
                  className="flex items-center gap-1 text-[10px] font-black uppercase tracking-wider text-[#E85234] border-b border-[#E85234]">
                  <RefreshCw className="h-3 w-3" /> Refresh
                </button>
              </div>
            ) : aiMode !== null && aiMode !== "own" ? (
              <KeyNotice>Organizing runs on your own AI key. Add your free Groq key in Settings.</KeyNotice>
            ) : (
              <p className="text-xs text-[#6B6560]">
                Nothing to organize right now. New saves are filed into collections as they’re processed.
              </p>
            )
          ) : organizeNeedsKey ? (
            <KeyNotice>Organizing runs on your own AI key. Add your free Groq key in Settings.</KeyNotice>
          ) : (
            <div className="flex flex-wrap items-center gap-3">
              <button type="button" onClick={organize} disabled={organizing || !token}
                className="flex items-center gap-1.5 px-3 py-1.5 text-[11px] font-black uppercase tracking-wider bg-[#E85234] text-white border-2 border-[#1C1C1C] shadow-[3px_3px_0px_#1C1C1C] hover:shadow-[1px_1px_0px_#1C1C1C] hover:translate-x-[2px] hover:translate-y-[2px] transition-all disabled:opacity-60">
                {organizing ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Sparkles className="h-3.5 w-3.5" />}
                Organize my vault
              </button>
              <span className="text-xs text-[#6B6560]">
                AI groups your saves into collections. It runs in the background.
              </span>
            </div>
          )}
        </div>
      )}

      <form onSubmit={submitCommand} className="flex flex-col sm:flex-row gap-2">
        <label htmlFor="collection-command" className="sr-only">Ask to organize your vault</label>
        <div className="relative flex-1">
          <Sparkles className="absolute left-3 top-1/2 -translate-y-1/2 h-4 w-4 text-[#E85234]" aria-hidden="true" />
          <input
            id="collection-command"
            type="text"
            value={command}
            onChange={(e) => setCommand(e.target.value)}
            maxLength={COMMAND_MAX}
            disabled={commandBusy}
            placeholder="Ask to organize your vault… e.g. ‘make a collection for my Goa trip’"
            className="w-full pl-9 pr-3 py-2 border-2 border-[#1C1C1C] bg-[#F0EDE6] text-[#1C1C1C] text-sm placeholder-[#8A8580] focus:outline-none focus:border-[#E85234] disabled:opacity-60"
          />
        </div>
        <button type="submit" disabled={commandBusy || !command.trim() || !token}
          className="flex items-center justify-center gap-1.5 px-4 py-2 bg-[#1C1C1C] text-[#F0EDE6] text-[11px] font-black uppercase tracking-widest border-2 border-[#1C1C1C] hover:bg-[#E85234] hover:border-[#E85234] transition-colors disabled:opacity-40">
          {commandBusy ? <><Loader2 className="h-3.5 w-3.5 animate-spin" /> Working…</> : "Ask"}
        </button>
      </form>

      <div aria-live="polite" className="space-y-2 empty:hidden">
        {commandNeedsKey && (
          <KeyNotice>The command box runs on your own AI key. Add your free Groq key in Settings.</KeyNotice>
        )}
        {commandError && (
          <p className="p-3 border-2 border-red-600 bg-red-50 text-red-700 text-xs">{commandError}</p>
        )}
        {result && (
          <div className="relative p-3 pr-9 border-2 border-[#1C1C1C] bg-[#F0EDE6] text-sm space-y-2">
            <button type="button" onClick={() => setResult(null)} aria-label="Dismiss"
              className="absolute top-2 right-2 p-1 text-[#6B6560] hover:text-[#1C1C1C]">
              <X className="h-3.5 w-3.5" />
            </button>
            {result.reply && <p className="text-[#1C1C1C] leading-relaxed">{result.reply}</p>}
            {result.changes.length > 0 ? (
              <ul className="space-y-1">
                {result.changes.map((change, i) => (
                  <li key={i} className="flex gap-2 text-xs text-[#1C1C1C]">
                    <Check className="h-3.5 w-3.5 shrink-0 text-[#E85234]" aria-hidden="true" />
                    {describeChange(change)}
                  </li>
                ))}
              </ul>
            ) : (
              <p className="text-xs text-[#6B6560]">Nothing was changed.</p>
            )}
          </div>
        )}
      </div>
    </section>
  );
}
