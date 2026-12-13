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
  /** The filter chips (Saves). The Collections page shows fans instead. */
  showChips?: boolean;
}

/** What to tell the user about their AI key, for something that "runs on your own AI key". */
function keyNotice(problem: AiKeyProblem, what: string) {
  if (problem === "ai_key_rejected") return "Your Groq key was rejected. Update it in AI keys.";
  if (problem === "ai_key_limited") return "Your Groq key hit its limit. Try again later, or update it in AI keys.";
  return `${what} runs on your own AI key. Add your free Groq key in AI keys.`;
}

function KeyNotice({ children }: { children: React.ReactNode }) {
  return (
    <Link href="/settings/ai-keys" className="note-line hover:text-link">
      <KeyRound className="size-[18px]" aria-hidden="true" />
      {children}
    </Link>
  );
}

export default function CollectionsBar({
  token, collections, loaded, selectedId, onSelect, onCollectionsChange, reloadCollections, reloadNotes,
  hasSaves, aiMode, showChips = true,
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

  const showOrganize = loaded && collections.length === 0 && hasSaves;
  const editButton = collections.length > 0 && (
    <button type="button" ref={toggleRef} onClick={() => { setEditing((v) => !v); setRenamingId(null); }}
      aria-pressed={editing} className="quiet text-sm">
      {editing ? <><Check className="size-4" aria-hidden="true" /> Done editing</> : <><Pencil className="size-4" aria-hidden="true" /> Rename or delete</>}
    </button>
  );

  return (
    <section aria-labelledby="collections-heading" className="space-y-3">
      <div className={`flex items-center justify-between gap-3${showChips && !editButton ? " hidden" : ""}`}>
        <h2 id="collections-heading" className={showChips ? "sr-only" : "text-[28px]"}>
          {showChips ? "Collections" : "Tidy your collections"}
        </h2>
        {editButton}
      </div>

      {!loaded ? (
        <div className="flex gap-2" aria-hidden="true">
          {Array.from({ length: 4 }).map((_, i) => <div key={i} className="pulse h-8 w-24 rounded-full" />)}
        </div>
      ) : collections.length > 0 && (editing ? (
        <ul ref={listRef} className="flex flex-wrap gap-2" aria-label="Rename or delete collections">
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
                    className="field h-9 w-44 text-sm"
                  />
                  <button type="submit" disabled={busyId === c.id || !renameDraft.trim()} className="soft h-9 px-3">
                    {busyId === c.id ? <Loader2 className="size-4 spin" aria-hidden="true" /> : <Check className="size-4" aria-hidden="true" />}
                    Save
                  </button>
                  <button type="button" onClick={() => cancelRename(c)} aria-label="Cancel renaming" className="quiet p-2">
                    <X className="size-4" aria-hidden="true" />
                  </button>
                </form>
              ) : (
                <span className="chip py-1.5">
                  {collectionLabel(c)}
                  <button type="button" onClick={() => startRename(c)} disabled={busyId !== null}
                    data-rename-id={c.id} aria-label={`Rename ${c.name}`} title="Rename"
                    className="quiet ml-1 disabled:opacity-30">
                    <Pencil className="size-3.5" aria-hidden="true" />
                  </button>
                  <button type="button" onClick={() => remove(c)} disabled={busyId !== null}
                    aria-label={`Delete ${c.name}`} title="Delete (the saves stay)"
                    className="quiet hover:!text-danger disabled:opacity-30">
                    {busyId === c.id ? <Loader2 className="size-3.5 spin" aria-hidden="true" /> : <Trash2 className="size-3.5" aria-hidden="true" />}
                  </button>
                </span>
              )}
            </li>
          ))}
        </ul>
      ) : showChips && (
        <div className="flex flex-wrap items-center gap-2">
          <div role="group" aria-label="Show the saves in a collection" className="flex flex-wrap gap-2">
            <button type="button" onClick={() => onSelect("")} aria-pressed={selectedId === ""} className="pill">
              All collections
            </button>
            {collections.map((c) => {
              const active = selectedId === c.id;
              return (
                <button key={c.id} type="button" onClick={() => onSelect(active ? "" : c.id)} aria-pressed={active}
                  title={c.description ?? undefined} className="pill">
                  <span>{collectionLabel(c)}</span>
                  <span className="opacity-60" aria-hidden="true">{c.count}</span>
                  <span className="sr-only">, {c.count} {c.count === 1 ? "save" : "saves"}</span>
                </button>
              );
            })}
          </div>
        </div>
      ))}

      {loaded && collections.length === 0 && !hasSaves && (
        <p className="text-sm text-dim">Collections appear here as your saves are read.</p>
      )}

      {showOrganize && (
        <div className="space-y-2" aria-live="polite">
          {organized ? (
            organized.queued > 0 ? (
              <div className="flex flex-wrap items-center gap-3 text-sm">
                <span>
                  Sorting {organized.queued} {organized.queued === 1 ? "save" : "saves"} into collections in the background.
                  They show up here in a minute or two; you can keep going.
                </span>
                <button type="button" onClick={() => { reloadCollections(); reloadNotes(); }} className="quiet text-link font-semibold">
                  <RefreshCw className="size-4" aria-hidden="true" /> Check again
                </button>
              </div>
            ) : aiMode !== null && aiMode !== "own" ? (
              <KeyNotice>Sorting runs on your own AI key. Add your free Groq key in AI keys.</KeyNotice>
            ) : (
              <p className="text-sm text-dim">
                Nothing to sort right now. New saves go into collections as they’re read.
              </p>
            )
          ) : organizeKeyProblem ? (
            <KeyNotice>{keyNotice(organizeKeyProblem, "Sorting")}</KeyNotice>
          ) : (
            <div className="flex flex-wrap items-center gap-3">
              <button type="button" onClick={organize} disabled={organizing || !token} className="cta">
                {organizing ? <Loader2 className="size-4 spin" aria-hidden="true" /> : <Sparkles className="size-4" aria-hidden="true" />}
                Sort my saves into collections
              </button>
              <span className="text-sm text-dim">AI groups your saves. It runs in the background.</span>
            </div>
          )}
        </div>
      )}

      <form onSubmit={submitCommand} className="flex flex-col sm:flex-row gap-2">
        <label htmlFor="collection-command" className="sr-only">Tell it how to change your collections</label>
        <div className="find h-11">
          <Sparkles className="size-[18px] text-signal flex-none" aria-hidden="true" />
          <input
            ref={commandRef}
            id="collection-command"
            type="text"
            value={command}
            onChange={(e) => setCommand(e.target.value)}
            maxLength={COMMAND_MAX}
            readOnly={commandBusy} aria-busy={commandBusy}
            placeholder="Change collections in your own words, like “make one for my Goa trip”"
            className="read-only:opacity-60"
          />
        </div>
        <button type="submit" disabled={commandBusy || !command.trim() || !token} className="soft h-11">
          {commandBusy ? <><Loader2 className="size-4 spin" aria-hidden="true" /> Working…</> : "Do it"}
        </button>
      </form>

      <div aria-live="polite" className="space-y-2 empty:hidden">
        {commandKeyProblem && (
          <KeyNotice>{keyNotice(commandKeyProblem, "Changing collections in words")}</KeyNotice>
        )}
        {commandError && <p className="note-line bad">{commandError}</p>}
        {result && (
          <div className="box relative p-4 pr-10 text-sm space-y-2">
            <button type="button" onClick={() => setResult(null)} aria-label="Close" className="quiet absolute top-3 right-3">
              <X className="size-4" aria-hidden="true" />
            </button>
            {result.reply && <p className="leading-relaxed">{result.reply}</p>}
            {result.changes.length > 0 ? (
              <ul className="space-y-1">
                {result.changes.map((change, i) => (
                  <li key={i} className="flex gap-2">
                    <Check className="size-4 shrink-0 text-signal" aria-hidden="true" />
                    {describeChange(change)}
                  </li>
                ))}
              </ul>
            ) : (
              <p className="text-dim">Nothing was changed.</p>
            )}
            {result.skipped.length > 0 && (
              <div className="space-y-1">
                <p className="text-dim">Left out</p>
                <ul className="space-y-1">
                  {result.skipped.map((reason, i) => (
                    <li key={i} className="flex gap-2 text-dim">
                      <X className="size-4 shrink-0" aria-hidden="true" />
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
