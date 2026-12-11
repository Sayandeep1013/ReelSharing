"use client";

import { useCallback, useEffect, useId, useRef, useState } from "react";
import { toast } from "sonner";
import { Loader2, Plus, RefreshCw, X } from "lucide-react";
import { ApiError, addNoteToCollection, errorMessage, fetchCollections, removeNoteFromCollection } from "@/lib/api";
import { collectionLabel, findCollectionByName, noteCollectionIds } from "@/lib/collections";
import type { Collection, Note, NoteCollectionRef } from "@/types";

interface Props {
  token: string;
  note: Pick<Note, "id" | "note_collections">;
  onChange: (noteCollections: NoteCollectionRef[]) => void;
}

const toRefs = (ids: unknown): NoteCollectionRef[] =>
  (Array.isArray(ids) ? ids : []).filter((id): id is string => typeof id === "string")
    .map((collection_id) => ({ collection_id }));

// Back on the tab after a while: names may have changed on the phone or in another tab.
const FOCUS_REFRESH_MS = 30_000;

/** The save's collections as chips, with add (pick one or type a new name) and remove. */
export default function NoteCollections({ token, note, onChange }: Props) {
  const listId = useId();
  const inputId = useId();
  const [collections, setCollections] = useState<Collection[] | null>(null);
  const [loadFailed, setLoadFailed] = useState(false);
  const [adding, setAdding] = useState(false);
  const [draft, setDraft] = useState("");
  const [busy, setBusy] = useState<string | null>(null);
  const addButton = useRef<HTMLButtonElement>(null);
  const focusAdd = useRef(false);

  // Only the newest list may land (a slow older reply could miss a collection made since).
  const seq = useRef(0);
  const load = useCallback(async (): Promise<Collection[] | null> => {
    if (!token) return null;
    const mine = ++seq.current;
    try {
      const data = await fetchCollections(token);
      const list = Array.isArray(data.collections) ? data.collections : [];
      if (mine === seq.current) { setCollections(list); setLoadFailed(false); }
      return list;
    } catch {
      // Without the list we can't show names; the rest of the page still works.
      if (mine === seq.current) setLoadFailed(true);
      return null;
    }
  }, [token]);

  useEffect(() => { load(); }, [load]);

  useEffect(() => {
    let last = Date.now();
    function onVisible() {
      if (document.visibilityState !== "visible" || Date.now() - last < FOCUS_REFRESH_MS) return;
      last = Date.now();
      load();
    }
    window.addEventListener("focus", onVisible);
    document.addEventListener("visibilitychange", onVisible);
    return () => {
      window.removeEventListener("focus", onVisible);
      document.removeEventListener("visibilitychange", onVisible);
    };
  }, [load]);

  const ids = noteCollectionIds(note);
  const byId = new Map((collections ?? []).map((c) => [c.id, c] as const));
  const current = ids.flatMap((id) => byId.get(id) ?? []);
  const options = (collections ?? []).filter((c) => !ids.includes(c.id));

  // The save is in a collection this list doesn't have (made on the phone or by the AI since
  // the list loaded): fetch the list once for it instead of hiding the chip for good.
  const asked = useRef(new Set<string>());
  const unknownKey = collections === null ? "" : ids.filter((id) => !byId.has(id)).join(",");
  useEffect(() => {
    const unknown = unknownKey.split(",").filter((id) => id && !asked.current.has(id));
    if (unknown.length === 0) return;
    unknown.forEach((id) => asked.current.add(id));
    load();
  }, [unknownKey, load]);

  // The element that had focus (the add form or a chip's remove button) is gone after these.
  useEffect(() => {
    if (!focusAdd.current) return;
    focusAdd.current = false;
    addButton.current?.focus();
  });

  function closeAdd() {
    setAdding(false);
    setDraft("");
    focusAdd.current = true;
  }

  async function add(e: React.FormEvent) {
    e.preventDefault();
    const name = draft.trim().replace(/\s+/g, " ");
    if (!name || busy || !token) return;
    const existing = findCollectionByName(collections ?? [], name);
    if (existing && ids.includes(existing.id)) {
      toast.error(`Already in “${existing.name}”`);
      return;
    }
    setBusy("add");
    try {
      // The name rides along: if the collection was deleted or merged elsewhere meanwhile,
      // the server files the save by name instead of failing.
      const res = await addNoteToCollection(token, note.id,
        existing ? { collection_id: existing.id, name: existing.name } : { name });
      const refs = toRefs(res?.collection_ids);
      onChange(refs);
      closeAdd();
      // The server decides where it went: a new collection, or one it matched by a looser
      // rule ("recipe" → "Recipes"). Name the one that is new on this save.
      const list = await load();
      const addedId = refs.map((r) => r.collection_id).find((id) => !ids.includes(id));
      const added = addedId ? (list ?? collections ?? []).find((c) => c.id === addedId) : undefined;
      if (addedId) toast.success(`Added to “${added?.name ?? existing?.name ?? name}”`);
      else toast.info("Already in that collection");
    } catch (err: unknown) {
      toast.error(errorMessage(err, "Could not add to the collection"));
    } finally {
      setBusy(null);
    }
  }

  async function remove(c: Collection) {
    if (busy || !token) return;
    setBusy(c.id);
    try {
      const res = await removeNoteFromCollection(token, note.id, c.id);
      onChange(toRefs(res?.collection_ids));
      focusAdd.current = true;
    } catch (err: unknown) {
      if (err instanceof ApiError && err.status === 404 && err.detail === "Collection not found") {
        // Deleted or merged elsewhere: the save isn't in it any more either way.
        onChange(toRefs(ids.filter((id) => id !== c.id)));
        focusAdd.current = true;
        load();
      } else {
        toast.error(errorMessage(err, "Could not remove it from the collection"));
      }
    } finally {
      setBusy(null);
    }
  }

  return (
    <div className="flex items-center gap-2 flex-wrap">
      <span className="text-[10px] font-black uppercase tracking-widest text-[#8A8580]">Collections:</span>
      {collections === null && ids.length > 0 && (loadFailed ? (
        <button type="button" onClick={() => load()}
          className="inline-flex items-center gap-1 text-xs text-[#8A8580] hover:text-[#1C1C1C]">
          <RefreshCw className="h-3 w-3" aria-hidden="true" /> Couldn’t load them. Retry
        </button>
      ) : (
        <Loader2 className="h-3.5 w-3.5 animate-spin text-[#8A8580]" aria-label="Loading collections" />
      ))}
      {collections !== null && current.length === 0 && !adding && (
        <span className="text-xs text-[#8A8580]">None yet</span>
      )}
      {current.length > 0 && (
        <ul className="flex flex-wrap gap-2" aria-label="This save's collections">
          {current.map((c) => (
            <li key={c.id}
              className="inline-flex items-center gap-1.5 px-2.5 py-1 border-2 border-[#1C1C1C] bg-[#F0EDE6] text-[11px] font-black uppercase tracking-wider text-[#1C1C1C]">
              {collectionLabel(c)}
              <button type="button" onClick={() => remove(c)} disabled={busy !== null}
                aria-label={`Remove from ${c.name}`} title="Remove from this collection"
                className="opacity-40 hover:opacity-100 transition disabled:opacity-20">
                {busy === c.id ? <Loader2 className="h-3 w-3 animate-spin" /> : <X className="h-3 w-3" />}
              </button>
            </li>
          ))}
        </ul>
      )}

      {adding ? (
        <form onSubmit={add} className="flex items-center gap-1">
          <label htmlFor={inputId} className="sr-only">Collection name: pick one or type a new name</label>
          <input
            id={inputId}
            type="text"
            list={listId}
            value={draft}
            autoFocus
            maxLength={40}
            onChange={(e) => setDraft(e.target.value)}
            onKeyDown={(e) => { if (e.key === "Escape") { e.preventDefault(); closeAdd(); } }}
            placeholder="Pick or type a new name"
            readOnly={busy === "add"} aria-busy={busy === "add"}
            className="w-52 px-2 py-1 border-2 border-[#1C1C1C] bg-[#F0EDE6] text-[#1C1C1C] text-xs placeholder-[#8A8580] focus:outline-none focus:border-[#E85234]"
          />
          <datalist id={listId}>
            {options.map((c) => <option key={c.id} value={c.name}>{collectionLabel(c)}</option>)}
          </datalist>
          <button type="submit" disabled={busy === "add" || !draft.trim()}
            className="flex items-center gap-1 px-2.5 py-1 bg-[#1C1C1C] text-[#F0EDE6] text-[11px] font-black uppercase tracking-wider border-2 border-[#1C1C1C] hover:bg-[#E85234] hover:border-[#E85234] transition-colors disabled:opacity-40">
            {busy === "add" ? <Loader2 className="h-3 w-3 animate-spin" /> : <Plus className="h-3 w-3" />}
            Add
          </button>
          <button type="button" onClick={closeAdd} aria-label="Cancel"
            className="p-1 text-[#6B6560] hover:text-[#1C1C1C]">
            <X className="h-3.5 w-3.5" />
          </button>
        </form>
      ) : (
        <button type="button" ref={addButton} onClick={() => setAdding(true)} disabled={!token}
          className="inline-flex items-center gap-1 px-2.5 py-1 border-2 border-dashed border-[#1C1C1C] text-[11px] font-black uppercase tracking-wider text-[#6B6560] hover:text-[#1C1C1C] hover:border-solid transition disabled:opacity-40">
          <Plus className="h-3 w-3" /> Add to collection
        </button>
      )}
    </div>
  );
}
