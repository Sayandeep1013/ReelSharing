"use client";

import { useEffect, useRef, useState } from "react";
import Link from "next/link";
import { toast } from "sonner";
import { Check, KeyRound, Loader2, Pencil, RefreshCw, Sparkles, Trash2, X } from "lucide-react";
import {
  ApiError, aiKeyProblem, deleteCollection, errorMessage, organizeCollections, runCollectionCommand, updateCollection,
  type AiKeyProblem,
} from "@/lib/api";
import { collectionLabel, commandResult, describeChange } from "@/lib/collections";
import type { AiMode, Collection } from "@/types";

const COMMAND_MAX = 300;
// The background pass takes a while; look again a few times so new collections show up.
const ORGANIZE_REFRESH_MS = [15_000, 45_000, 90_000, 180_000];

interface Props {
  token: string;
  collections: Collection[];
  loaded: boolean;
  selectedId: string;
  onSelect: (collectionId: string) => void;
  /** Gets an updater, so a change applies to the newest list, not the one from before the request. */
  onCollectionsChange: (update: (prev: Collection[]) => Collection[]) => void;
  reloadCollections: () => void;
  /** A quiet refetch of the saves (no skeleton). */
  reloadNotes: () => void;
  /** The user has finished saves (so "Organize my vault" has something to do). */
  hasSaves: boolean;
  aiMode: AiMode | null;
}

/** What to tell the user about their AI key, for something that "runs on your own AI key". */
function keyNotice(problem: AiKeyProblem, what: string) {
  if (problem === "ai_key_rejected") return "Your Groq key was rejected. Update it in Settings.";
  if (problem === "ai_key_limited") return "Your Groq key hit its limit. Try again later, or update it in Settings.";
  return `${what} runs on your own AI key. Add your free Groq key in Settings.`;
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
  // State updates land on the next render; a fast double Enter must not send twice.
  const commandInFlight = useRef(false);
  const [result, setResult] = useState<ReturnType<typeof commandResult> | null>(null);
  const [commandError, setCommandError] = useState("");
  const [commandKeyProblem, setCommandKeyProblem] = useState<AiKeyProblem | null>(null);

  const [organizing, setOrganizing] = useState(false);
  const [organized, setOrganized] = useState<{ queued: number } | null>(null);
  const [organizeKeyProblem, setOrganizeKeyProblem] = useState<AiKeyProblem | null>(null);
  const timers = useRef<number[]>([]);

  // Where keyboard focus goes after the next render: a collection id (its rename button),
  // or "" (the Edit/Done button, else the command box). The element that had focus is gone.
  const focusAfter = useRef<string | null>(null);
  const listRef = useRef<HTMLUListElement>(null);
  const toggleRef = useRef<HTMLButtonElement>(null);
  const commandRef = useRef<HTMLInputElement>(null);

  useEffect(() => () => { timers.current.forEach((t) => window.clearTimeout(t)); }, []);
  // Leave edit mode when the last collection goes.
  useEffect(() => { if (collections.length === 0) { setEditing(false); setRenamingId(null); } }, [collections.length]);
  // The collection being renamed was deleted or merged elsewhere: drop the form.
  useEffect(() => {
    if (renamingId && !collections.some((c) => c.id === renamingId)) setRenamingId(null);
  }, [collections, renamingId]);
  useEffect(() => {
    const target = focusAfter.current;
    if (target === null) return;
    focusAfter.current = null;
    const rename = target
      ? listRef.current?.querySelector<HTMLButtonElement>(`[data-rename-id="${CSS.escape(target)}"]`)
      : null;
    (rename ?? toggleRef.current ?? commandRef.current)?.focus();
  });

  function startRename(c: Collection) {
    setRenamingId(c.id);
    setRenameDraft(c.name);
  }

  function cancelRename(c: Collection) {
    setRenamingId(null);
    focusAfter.current = c.id;
  }

  /** The collection is gone on the server (deleted or merged elsewhere): drop it here too. */
  function forget(c: Collection) {
    onCollectionsChange((prev) => prev.filter((x) => x.id !== c.id));
    if (selectedId === c.id) onSelect("");
    reloadCollections();
    reloadNotes();
  }

  async function saveRename(e: React.FormEvent, c: Collection) {
    e.preventDefault();
    const name = renameDraft.trim().replace(/\s+/g, " ");
    if (!name || name === c.name) { cancelRename(c); return; }
    if (!token || busyId) return;
    setBusyId(c.id);
    try {
      const updated = await updateCollection(token, c.id, { name });
      onCollectionsChange((prev) => prev.map((x) => (x.id === c.id
        ? { ...x, ...updated, count: typeof updated.count === "number" ? updated.count : x.count } : x)));
      setRenamingId(null);
      focusAfter.current = c.id;
      // The server tidies names ("recipes" → "Recipes"), so the result can equal the old name.
      const saved = typeof updated.name === "string" ? updated.name : name;
      if (saved !== c.name) toast.success(`Renamed to “${saved}”`);
    } catch (err: unknown) {
      if (err instanceof ApiError && err.status === 404) {
        toast.info(`“${c.name}” was deleted elsewhere.`);
        focusAfter.current = "";
        forget(c);
      } else if (err instanceof ApiError && err.status === 409) {
        // The clash may be a collection made elsewhere that this page hasn't listed yet.
        toast.error(errorMessage(err, `You already have a collection called “${name}”.`));
        reloadCollections();
      } else {
        toast.error(errorMessage(err, "Could not rename the collection"));
      }
    } finally {
      setBusyId(null);
    }
  }

  async function remove(c: Collection) {
    if (!token || busyId) return;
    const saves = c.count === 1 ? "The 1 save in it stays" : `The ${c.count} saves in it stay`;
    if (!confirm(`Delete the collection “${collectionLabel(c)}”? ${saves} in your vault.`)) return;
    const index = collections.findIndex((x) => x.id === c.id);
    const next = collections[index + 1] ?? collections[index - 1];
    setBusyId(c.id);
    try {
      await deleteCollection(token, c.id);
      toast.success(`Deleted “${c.name}”`);
      focusAfter.current = next?.id ?? "";
      forget(c);
    } catch (err: unknown) {
      if (err instanceof ApiError && err.status === 404) {
        // Deleted (or merged) elsewhere already: the outcome the user wanted.
        toast.info(`“${c.name}” was already deleted.`);
        focusAfter.current = next?.id ?? "";
        forget(c);
      } else {
        toast.error(errorMessage(err, "Could not delete the collection"));
      }
    } finally {
      setBusyId(null);
    }
  }

  async function submitCommand(e: React.FormEvent) {
    e.preventDefault();
    const text = command.trim().replace(/\s+/g, " ").slice(0, COMMAND_MAX);
    if (!text || commandInFlight.current || !token) return;
    commandInFlight.current = true;
    setCommandBusy(true);
    setCommandError("");
    setCommandKeyProblem(null);
    setResult(null);
    try {
      const res = await runCollectionCommand(token, text);
      const summary = commandResult(res);
      setResult(summary);
      setCommand("");
      if (Array.isArray(res?.collections)) onCollectionsChange(() => res.collections);
      else reloadCollections();
      if (summary.changes.length > 0) reloadNotes();
    } catch (err: unknown) {
      const problem = aiKeyProblem(err);
      if (problem) setCommandKeyProblem(problem);
      else setCommandError(errorMessage(err, "Could not run that. Try again in a minute."));
    } finally {
      commandInFlight.current = false;
      setCommandBusy(false);
    }
  }

  async function organize() {
    if (!token || organizing) return;
    setOrganizing(true);
    setOrganizeKeyProblem(null);
    try {
      const res = await organizeCollections(token);
      const queued = typeof res?.queued === "number" ? res.queued : 0;
      setOrganized({ queued });
      if (queued > 0) {
        timers.current.forEach((t) => window.clearTimeout(t));
        timers.current = ORGANIZE_REFRESH_MS.map((ms) => window.setTimeout(() => { reloadCollections(); reloadNotes(); }, ms));
      }
    } catch (err: unknown) {
      const problem = aiKeyProblem(err);
      if (problem) setOrganizeKeyProblem(problem);
      else toast.error(errorMessage(err, "Could not organize your vault"));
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
          <button type="button" ref={toggleRef} onClick={() => { setEditing((v) => !v); setRenamingId(null); }}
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
        <ul ref={listRef} className="flex flex-wrap gap-2" aria-label="Edit collections">
          {collections.map((c) => (
            <li key={c.id}>
              {renamingId === c.id ? (
                <form onSubmit={(e) => saveRename(e, c)} className="flex items-center gap-1">
                  {/* readOnly while saving, not disabled: a disabled field loses focus, and after
                      a "name taken" error the user should be able to keep typing. */}
                  <input
                    type="text" value={renameDraft} autoFocus maxLength={40}
                    onChange={(e) => setRenameDraft(e.target.value)}
                    onKeyDown={(e) => { if (e.key === "Escape") { e.preventDefault(); cancelRename(c); } }}
                    aria-label={`New name for ${c.name}`}
                    readOnly={busyId === c.id} aria-busy={busyId === c.id}
                    className="w-40 px-2 py-1 border-2 border-[#1C1C1C] bg-[#F0EDE6] text-[#1C1C1C] text-xs focus:outline-none focus:border-[#E85234]"
                  />
                  <button type="submit" disabled={busyId === c.id || !renameDraft.trim()} aria-label="Save name"
                    className="p-1.5 border-2 border-[#1C1C1C] bg-[#1C1C1C] text-[#F0EDE6] disabled:opacity-50">
                    {busyId === c.id ? <Loader2 className="h-3 w-3 animate-spin" /> : <Check className="h-3 w-3" />}
                  </button>
                  <button type="button" onClick={() => cancelRename(c)} aria-label="Cancel renaming"
                    className="p-1.5 border-2 border-[#1C1C1C] text-[#6B6560] hover:text-[#1C1C1C]">
                    <X className="h-3 w-3" />
                  </button>
                </form>
              ) : (
                <span className={`${chipBase} bg-[#F0EDE6] text-[#1C1C1C]`}>
                  {collectionLabel(c)}
                  <button type="button" onClick={() => startRename(c)} disabled={busyId !== null}
                    data-rename-id={c.id} aria-label={`Rename ${c.name}`} title="Rename"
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
          ) : organizeKeyProblem ? (
            <KeyNotice>{keyNotice(organizeKeyProblem, "Organizing")}</KeyNotice>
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
            ref={commandRef}
            id="collection-command"
            type="text"
            value={command}
            onChange={(e) => setCommand(e.target.value)}
            maxLength={COMMAND_MAX}
            readOnly={commandBusy} aria-busy={commandBusy}
            placeholder="Ask to organize your vault… e.g. ‘make a collection for my Goa trip’"
            className="w-full pl-9 pr-3 py-2 border-2 border-[#1C1C1C] bg-[#F0EDE6] text-[#1C1C1C] text-sm placeholder-[#8A8580] focus:outline-none focus:border-[#E85234] read-only:opacity-60"
          />
        </div>
        <button type="submit" disabled={commandBusy || !command.trim() || !token}
          className="flex items-center justify-center gap-1.5 px-4 py-2 bg-[#1C1C1C] text-[#F0EDE6] text-[11px] font-black uppercase tracking-widest border-2 border-[#1C1C1C] hover:bg-[#E85234] hover:border-[#E85234] transition-colors disabled:opacity-40">
          {commandBusy ? <><Loader2 className="h-3.5 w-3.5 animate-spin" /> Working…</> : "Ask"}
        </button>
      </form>

      <div aria-live="polite" className="space-y-2 empty:hidden">
        {commandKeyProblem && (
          <KeyNotice>{keyNotice(commandKeyProblem, "The command box")}</KeyNotice>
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
            {result.skipped.length > 0 && (
              <div className="space-y-1">
                <p className="text-[10px] font-black uppercase tracking-wider text-[#6B6560]">Skipped</p>
                <ul className="space-y-1">
                  {result.skipped.map((reason, i) => (
                    <li key={i} className="flex gap-2 text-xs text-[#6B6560]">
                      <X className="h-3.5 w-3.5 shrink-0" aria-hidden="true" />
                      {reason}
                    </li>
                  ))}
                </ul>
              </div>
            )}
          </div>
        )}
      </div>
    </section>
  );
}
