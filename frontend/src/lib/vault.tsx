"use client";

import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState } from "react";
import type { SupabaseClient, User } from "@supabase/supabase-js";
import { toast } from "sonner";
import {
  errorMessage, fetchAiKeys, fetchCollections, fetchNote, fetchNotes, fetchRecap, pingServer, updateAction, updateMemory,
} from "@/lib/api";
import { useAccessToken } from "@/lib/use-access-token";
import { noteCollectionIds } from "@/lib/collections";
import type { AiMode, Collection, NextAction, Note, Recap, UserState } from "@/types";

// Coming back to the tab refetches collections and notes, at most this often: the phone,
// the AI pipeline or another tab may have changed them meanwhile.
const FOCUS_REFRESH_MS = 30_000;
// Realtime rows don't carry collections. A burst of updates (a collection deleted on the
// phone touches every save in it) becomes one refetch after this wait.
const REALTIME_REFRESH_MS = 2_500;

export interface Vault {
  user: User;
  token: string;
  supabase: SupabaseClient;
  /** Every save, newest first. */
  notes: Note[];
  notesLoaded: boolean;
  refreshNotes: (quiet?: boolean) => void;
  /** A change made here, shown at once. */
  patchNote: (id: string, fields: Partial<Note>) => void;
  recap: Recap | null;
  refreshRecap: () => void;
  collections: Collection[];
  collectionsLoaded: boolean;
  collectionsFailed: boolean;
  changeCollections: (update: (prev: Collection[]) => Collection[]) => void;
  refreshCollections: () => void;
  ai: { mode: AiMode; left: number } | null;
  setAi: (ai: { mode: AiMode; left: number } | null) => void;
  /** The words in the search box at the top, shared by every page (Saves shows the results). */
  query: string;
  setQuery: (q: string) => void;
  addOpen: boolean;
  setAddOpen: (open: boolean) => void;
  /** Saves sent to the back of the Home pile, in the order they went. */
  later: string[];
  setLater: (update: (prev: string[]) => string[]) => void;
  setState: (id: string, state: UserState) => Promise<boolean>;
  setReminder: (id: string, at: string | null) => Promise<boolean>;
  setActionDone: (noteId: string, actionId: string, done: boolean) => Promise<boolean>;
}

const VaultContext = createContext<Vault | null>(null);

export function useVault(): Vault {
  const v = useContext(VaultContext);
  if (!v) throw new Error("useVault outside VaultProvider");
  return v;
}

export function VaultProvider({ user, children }: { user: User; children: React.ReactNode }) {
  const { token, supabase } = useAccessToken();
  const [notes, setNotes] = useState<Note[]>([]);
  const [notesLoaded, setNotesLoaded] = useState(false);
  const [recap, setRecap] = useState<Recap | null>(null);
  const [collections, setCollections] = useState<Collection[]>([]);
  const [collectionsLoaded, setCollectionsLoaded] = useState(false);
  const [collectionsFailed, setCollectionsFailed] = useState(false);
  const [ai, setAi] = useState<{ mode: AiMode; left: number } | null>(null);
  const [query, setQuery] = useState("");
  const [addOpen, setAddOpen] = useState(false);
  const [later, setLaterState] = useState<string[]>([]);
  const statusById = useRef(new Map<string, string>());
  const visitRecorded = useRef(false);
  const aiLoaded = useRef(false);

  useEffect(() => { pingServer(); }, []);

  useEffect(() => {
    if (!token || aiLoaded.current) return;
    aiLoaded.current = true;
    fetchAiKeys(token).then((a) => setAi({ mode: a.mode, left: a.free_reels.left })).catch(() => {});
  }, [token]);

  const loadRecap = useCallback(async () => {
    if (!token) return;
    try {
      // Only the first load counts as a visit. Later reloads (hourly token refresh, a note
      // finishing) must not reset "since your last visit".
      const visit = !visitRecorded.current;
      setRecap(await fetchRecap(token, visit));
      if (visit) visitRecorded.current = true;
    } catch {
      // Everything still works without the recap.
    }
  }, [token]);

  useEffect(() => { loadRecap(); }, [loadRecap]);

  // Each fetch takes a number; a reply that is no longer the newest is dropped, so a slow
  // older response can't overwrite a newer one (or a local rename/delete).
  const collectionsSeq = useRef(0);
  const loadCollections = useCallback(async () => {
    if (!token) return;
    const seq = ++collectionsSeq.current;
    try {
      const data = await fetchCollections(token);
      if (seq !== collectionsSeq.current) return;
      setCollections(Array.isArray(data.collections) ? data.collections : []);
      setCollectionsLoaded(true);
      setCollectionsFailed(false);
    } catch {
      if (seq === collectionsSeq.current) setCollectionsFailed(true);
    }
  }, [token]);

  useEffect(() => { loadCollections(); }, [loadCollections]);

  const changeCollections = useCallback((update: (prev: Collection[]) => Collection[]) => {
    collectionsSeq.current++;
    setCollections(update);
  }, []);

  const notesSeq = useRef(0);
  /** quiet: a background refresh, without an error toast (the list we have stays). */
  const loadNotes = useCallback(async (quiet = false) => {
    if (!token) return;
    const seq = ++notesSeq.current;
    try {
      const data = await fetchNotes(token);
      if (seq !== notesSeq.current) return;
      const loaded: Note[] = Array.isArray(data.notes) ? data.notes : [];
      loaded.forEach((n) => statusById.current.set(n.id, n.status));
      setNotes(loaded);
      setNotesLoaded(true);
    } catch (err: unknown) {
      if (seq !== notesSeq.current) return;
      setNotesLoaded(true);
      if (!quiet) toast.error(errorMessage(err, "Couldn’t load your saves."));
    }
  }, [token]);

  useEffect(() => { if (token) loadNotes(); }, [loadNotes, token]);

  // Stable refreshers for timers and listeners that outlive a render.
  const loaders = useRef({ loadCollections, loadNotes, loadRecap });
  useEffect(() => { loaders.current = { loadCollections, loadNotes, loadRecap }; }, [loadCollections, loadNotes, loadRecap]);
  const refreshCollections = useCallback(() => { loaders.current.loadCollections(); }, []);
  const refreshNotes = useCallback((quiet = true) => { loaders.current.loadNotes(quiet); }, []);
  const refreshRecap = useCallback(() => { loaders.current.loadRecap(); }, []);

  const lastRefresh = useRef(0);
  const refreshTimer = useRef<number | null>(null);
  const refreshSoon = useCallback(() => {
    if (refreshTimer.current !== null) return;
    refreshTimer.current = window.setTimeout(() => {
      refreshTimer.current = null;
      lastRefresh.current = Date.now();
      refreshCollections();
      refreshNotes();
    }, REALTIME_REFRESH_MS);
  }, [refreshCollections, refreshNotes]);
  useEffect(() => () => { if (refreshTimer.current !== null) window.clearTimeout(refreshTimer.current); }, []);

  // Back on the tab after a while: pick up what changed elsewhere.
  useEffect(() => {
    lastRefresh.current = Date.now();
    function onVisible() {
      if (document.visibilityState !== "visible" || Date.now() - lastRefresh.current < FOCUS_REFRESH_MS) return;
      lastRefresh.current = Date.now();
      refreshCollections();
      refreshNotes();
      refreshRecap();
    }
    window.addEventListener("focus", onVisible);
    document.addEventListener("visibilitychange", onVisible);
    return () => {
      window.removeEventListener("focus", onVisible);
      document.removeEventListener("visibilitychange", onVisible);
    };
  }, [refreshCollections, refreshNotes, refreshRecap]);

  // A save filed into a collection this page hasn't seen: fetch the list once for it.
  const unknownAsked = useRef(new Set<string>());
  useEffect(() => {
    if (!collectionsLoaded) return;
    const known = new Set(collections.map((c) => c.id));
    const unknown = notes.flatMap(noteCollectionIds).filter((id) => !known.has(id) && !unknownAsked.current.has(id));
    if (unknown.length === 0) return;
    unknown.forEach((id) => unknownAsked.current.add(id));
    refreshCollections();
  }, [notes, collections, collectionsLoaded, refreshCollections]);

  useEffect(() => {
    if (!token) return;
    const channel = supabase
      .channel("note_updates")
      // Links shared from the phone app arrive as new rows: show them without a refresh.
      .on("postgres_changes", {
        event: "INSERT", schema: "public", table: "notes", filter: `user_id=eq.${user.id}`,
      }, (payload) => {
        const created = payload.new as Note;
        statusById.current.set(created.id, created.status);
        setNotes((prev) => prev.some((n) => n.id === created.id)
          ? prev : [{ ...created, note_tags: [], note_frames: [], note_collections: [] }, ...prev]);
        toast("A new save arrived. It’s being read now.");
      })
      .on("postgres_changes", {
        event: "UPDATE", schema: "public", table: "notes", filter: `user_id=eq.${user.id}`,
      }, (payload) => {
        const updated = payload.new as Note;
        const before = statusById.current.get(updated.id);
        statusById.current.set(updated.id, updated.status);
        // Realtime rows don't include joined tags/frames/collections; keep the ones we have.
        setNotes((prev) => prev.map((n) => (n.id === updated.id
          ? { ...n, ...updated, note_tags: n.note_tags, note_frames: n.note_frames, note_collections: n.note_collections }
          : n)));
        if (before === undefined || before === updated.status) {
          if (updated.status === "done") refreshSoon();
          return;
        }
        if (updated.status === "done") {
          toast.success(`“${updated.title}” is ready`);
          refreshRecap();
          refreshCollections();
          // Frames and collections came with processing: fetch the full save once.
          fetchNote(token, updated.id)
            .then((full: Note) => setNotes((prev) => prev.map((n) => (n.id === updated.id
              ? { ...n, note_frames: full.note_frames ?? n.note_frames, note_tags: full.note_tags ?? n.note_tags,
                  note_collections: full.note_collections ?? n.note_collections } : n))))
            .catch(() => {});
        } else if (updated.status === "failed") {
          toast.error(`Couldn’t read “${updated.title || "a save"}”. Open it to see why.`);
        }
      })
      .subscribe();
    return () => { supabase.removeChannel(channel); };
  }, [token, user.id, supabase, refreshRecap, refreshCollections, refreshSoon]);

  const patchNote = useCallback((id: string, fields: Partial<Note>) => {
    setNotes((prev) => prev.map((n) => (n.id === id ? { ...n, ...fields } : n)));
  }, []);

  const notesRef = useRef(notes);
  useEffect(() => { notesRef.current = notes; }, [notes]);

  const setState = useCallback(async (id: string, state: UserState) => {
    const before = notesRef.current.find((n) => n.id === id)?.user_state;
    patchNote(id, { user_state: state });
    try {
      const r = await updateMemory(token, id, { user_state: state });
      patchNote(id, { user_state: r.user_state });
      refreshRecap();
      return true;
    } catch (err: unknown) {
      if (before) patchNote(id, { user_state: before });
      toast.error(errorMessage(err, "Couldn’t save that. Try again."));
      return false;
    }
  }, [token, patchNote, refreshRecap]);

  const setReminder = useCallback(async (id: string, at: string | null) => {
    const before = notesRef.current.find((n) => n.id === id)?.remind_at ?? null;
    patchNote(id, { remind_at: at });
    try {
      const r = await updateMemory(token, id, { remind_at: at });
      patchNote(id, { remind_at: r.remind_at });
      refreshRecap();
      return true;
    } catch (err: unknown) {
      patchNote(id, { remind_at: before });
      toast.error(errorMessage(err, "Couldn’t set the reminder. Try again."));
      return false;
    }
  }, [token, patchNote, refreshRecap]);

  const setActionDone = useCallback(async (noteId: string, actionId: string, done: boolean) => {
    const note = notesRef.current.find((n) => n.id === noteId);
    const before: NextAction[] = note?.next_actions ?? [];
    patchNote(noteId, { next_actions: before.map((a) => (a.id === actionId ? { ...a, done } : a)) });
    try {
      const r = await updateAction(token, noteId, actionId, { done });
      patchNote(noteId, { next_actions: r.next_actions, user_state: r.user_state });
      refreshRecap();
      return true;
    } catch (err: unknown) {
      patchNote(noteId, { next_actions: before });
      toast.error(errorMessage(err, "Couldn’t save that. Try again."));
      return false;
    }
  }, [token, patchNote, refreshRecap]);

  const setLater = useCallback((update: (prev: string[]) => string[]) => setLaterState(update), []);

  const value = useMemo<Vault>(() => ({
    user, token, supabase, notes, notesLoaded, refreshNotes, patchNote, recap, refreshRecap,
    collections, collectionsLoaded, collectionsFailed, changeCollections, refreshCollections,
    ai, setAi, query, setQuery, addOpen, setAddOpen, later, setLater, setState, setReminder, setActionDone,
  }), [user, token, supabase, notes, notesLoaded, refreshNotes, patchNote, recap, refreshRecap, collections,
    collectionsLoaded, collectionsFailed, changeCollections, refreshCollections, ai, query, addOpen, later, setLater,
    setState, setReminder, setActionDone]);

  return <VaultContext.Provider value={value}>{children}</VaultContext.Provider>;
}

// ── What the pages derive from the saves ──────────────────────────────────────────

export const isReady = (n: Note) => n.status === "done";
export const isFinished = (n: Note) => n.user_state === "done" || n.user_state === "archived";

/** Open to-dos on saves that aren't finished, newest save first. */
export function openTodos(notes: Note[]) {
  return notes.filter((n) => isReady(n) && !isFinished(n))
    .flatMap((n) => (n.next_actions ?? []).filter((a) => !a.done).map((action) => ({ note: n, action })));
}

/**
 * The Home pile: due reminders, then saves never opened, then ones with something left to do,
 * then the rest. Saves marked done are left out. `later` go to the back in the order they went.
 */
export function pileOrder(notes: Note[], later: string[], now = Date.now()) {
  const rank = (n: Note) => {
    if (n.remind_at && Date.parse(n.remind_at) <= now) return 0;
    if ((n.user_state ?? "new") === "new") return 1;
    if ((n.next_actions ?? []).some((a) => !a.done)) return 2;
    return 3;
  };
  const base = notes.filter((n) => isReady(n) && !isFinished(n))
    .map((n, i) => ({ n, i, r: rank(n) }))
    .sort((a, b) => a.r - b.r || a.i - b.i)
    .map((x) => x.n);
  const back = later.filter((id) => base.some((n) => n.id === id));
  return [...base.filter((n) => !back.includes(n.id)), ...back.map((id) => base.find((n) => n.id === id)!)];
}
