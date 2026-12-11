"use client";

import { useCallback, useEffect, useId, useState } from "react";
import { toast } from "sonner";
import { Loader2, Plus, X } from "lucide-react";
import { addNoteToCollection, fetchCollections, removeNoteFromCollection } from "@/lib/api";
import { collectionLabel, findCollectionByName, noteCollectionIds } from "@/lib/collections";
import type { Collection, Note, NoteCollectionRef } from "@/types";

interface Props {
  token: string;
  note: Pick<Note, "id" | "note_collections">;
  onChange: (noteCollections: NoteCollectionRef[]) => void;
}

const toRefs = (ids: string[]): NoteCollectionRef[] => ids.map((collection_id) => ({ collection_id }));

/** The save's collections as chips, with add (pick one or type a new name) and remove. */
export default function NoteCollections({ token, note, onChange }: Props) {
  const listId = useId();
  const inputId = useId();
  const [collections, setCollections] = useState<Collection[] | null>(null);
  const [adding, setAdding] = useState(false);
  const [draft, setDraft] = useState("");
  const [busy, setBusy] = useState<string | null>(null);

  const load = useCallback(async () => {
    if (!token) return;
    try {
      const data = await fetchCollections(token);
      setCollections(Array.isArray(data.collections) ? data.collections : []);
    } catch {
      // Without the list we can't show names; the rest of the page still works.
    }
  }, [token]);

  useEffect(() => { load(); }, [load]);

  const ids = noteCollectionIds(note);
  const byId = new Map((collections ?? []).map((c) => [c.id, c] as const));
  const current = ids.flatMap((id) => byId.get(id) ?? []);
  const options = (collections ?? []).filter((c) => !ids.includes(c.id));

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
      const res = await addNoteToCollection(token, note.id,
        existing ? { collection_id: existing.id } : { name });
      onChange(toRefs(res.collection_ids ?? []));
      setDraft("");
      setAdding(false);
      toast.success(`Added to “${existing?.name ?? name}”`);
      // A new name may have created a collection (or matched one by a looser rule): refresh names.
      load();
    } catch (err: unknown) {
      toast.error(err instanceof Error ? err.message : "Could not add to the collection");
    } finally {
      setBusy(null);
    }
  }

  async function remove(c: Collection) {
    if (busy || !token) return;
    setBusy(c.id);
    try {
      const res = await removeNoteFromCollection(token, note.id, c.id);
      onChange(toRefs(res.collection_ids ?? []));
    } catch (err: unknown) {
      toast.error(err instanceof Error ? err.message : "Could not remove it from the collection");
    } finally {
      setBusy(null);
    }
  }

  return (
    <div className="flex items-center gap-2 flex-wrap">
      <span className="text-[10px] font-black uppercase tracking-widest text-[#8A8580]">Collections:</span>
      {collections === null && ids.length > 0 && (
        <Loader2 className="h-3.5 w-3.5 animate-spin text-[#8A8580]" aria-label="Loading collections" />
      )}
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
            onKeyDown={(e) => { if (e.key === "Escape") { setAdding(false); setDraft(""); } }}
            placeholder="Pick or type a new name"
            disabled={busy === "add"}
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
          <button type="button" onClick={() => { setAdding(false); setDraft(""); }} aria-label="Cancel"
            className="p-1 text-[#6B6560] hover:text-[#1C1C1C]">
            <X className="h-3.5 w-3.5" />
          </button>
        </form>
      ) : (
        <button type="button" onClick={() => setAdding(true)} disabled={!token}
          className="inline-flex items-center gap-1 px-2.5 py-1 border-2 border-dashed border-[#1C1C1C] text-[11px] font-black uppercase tracking-wider text-[#6B6560] hover:text-[#1C1C1C] hover:border-solid transition disabled:opacity-40">
          <Plus className="h-3 w-3" /> Add to collection
        </button>
      )}
    </div>
  );
}
