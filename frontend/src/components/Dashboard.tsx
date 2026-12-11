"use client";

import { useState, useEffect, useCallback, useRef } from "react";
import { User } from "@supabase/supabase-js";
import { toast } from "sonner";
import Link from "next/link";
import { Brain, Search, LogOut, Plus, X, Sparkles, KeyRound } from "lucide-react";
import {
  fetchNotes, fetchNote, fetchRecap, semanticSearch, pingServer, fetchAiKeys, fetchCollections, errorMessage,
} from "@/lib/api";
import { useAccessToken } from "@/lib/use-access-token";
import { noteCollectionIds } from "@/lib/collections";
import { matchesState, type StateFilter } from "@/lib/memory";
import { AiMode, Collection, Note, ProcessResponse, Recap } from "@/types";
import NoteCard from "./NoteCard";
import SubmitVideo from "./SubmitVideo";
import MemoryPanel from "./MemoryPanel";
import CollectionsBar from "./CollectionsBar";

import { CATEGORIES, CONTENT_TYPES, getContentDetails, sortNotes, type SortOrder } from "@/lib/content-details";

interface Props {
  user: User;
}

// Coming back to the tab refetches collections and notes, at most this often: the phone,
// the AI pipeline or another tab may have changed them meanwhile.
const FOCUS_REFRESH_MS = 30_000;
// Realtime rows don't carry collections. A burst of updates (a collection deleted on the
// phone touches every save in it) becomes one refetch after this wait.
const REALTIME_REFRESH_MS = 2_500;

export default function Dashboard({ user }: Props) {
  const { token, supabase } = useAccessToken();
  const [notes, setNotes] = useState<Note[]>([]);
  const [recap, setRecap] = useState<Recap | null>(null);
  const [stateFilter, setStateFilter] = useState<StateFilter>("active");
  const statusById = useRef(new Map<string, string>());
  const visitRecorded = useRef(false);
  const [loading, setLoading] = useState(true);
  const [searchQuery, setSearchQuery] = useState("");
  const [searchMode, setSearchMode] = useState<"text" | "semantic">("text");
  const [selectedCategory, setSelectedCategory] = useState("");
  const [showSubmit, setShowSubmit] = useState(false);
  const [contentType, setContentType] = useState("");
  const [sortOrder, setSortOrder] = useState<SortOrder>("default");
  const [ai, setAi] = useState<{ mode: AiMode; left: number } | null>(null);
  const aiLoaded = useRef(false);
  const [wordSearch, setWordSearch] = useState(false);
  const [collections, setCollections] = useState<Collection[]>([]);
  const [collectionsLoaded, setCollectionsLoaded] = useState(false);
  const [collectionsFailed, setCollectionsFailed] = useState(false);
  const [selectedCollection, setSelectedCollection] = useState("");

  useEffect(() => { pingServer(); }, []);

  useEffect(() => {
    if (!token || aiLoaded.current) return;
    aiLoaded.current = true;
    fetchAiKeys(token)
      .then((a) => setAi({ mode: a.mode, left: a.free_reels.left }))
      .catch(() => {});
  }, [token]);

  const loadRecap = useCallback(async () => {
    if (!token) return;
    try {
      // Only the first load of this page counts as a visit. Later reloads (hourly token
      // refresh, a note finishing) must not reset "since your last visit".
      const visit = !visitRecorded.current;
      setRecap(await fetchRecap(token, visit));
      if (visit) visitRecorded.current = true;
    } catch {
      // The vault still works without the recap panel.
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
      // The vault still works without collections. A failed first load hides the bar;
      // a failed reload keeps the list we have.
      if (seq === collectionsSeq.current) setCollectionsFailed(true);
    }
  }, [token]);

  useEffect(() => { loadCollections(); }, [loadCollections]);

  /** A local change (rename, delete, the command box's list) wins over fetches already on the way. */
  const changeCollections = useCallback((update: (prev: Collection[]) => Collection[]) => {
    collectionsSeq.current++;
    setCollections(update);
  }, []);

  // A collection that was deleted or merged away can't stay selected.
  useEffect(() => {
    if (selectedCollection && collectionsLoaded && !collections.some((c) => c.id === selectedCollection)) {
      setSelectedCollection("");
    }
  }, [collections, collectionsLoaded, selectedCollection]);

  // Same idea as collectionsSeq: typing a search fires a fetch per keystroke, and only the
  // newest reply may land.
  const notesSeq = useRef(0);
  /** quiet: a background refresh. No skeleton, and no error toast (the list we have stays). */
  const loadNotes = useCallback(async (quiet = false) => {
    if (!token) return;
    const seq = ++notesSeq.current;
    if (!quiet) setLoading(true);
    try {
      const semantic = Boolean(searchQuery && searchMode === "semantic");
      const data = semantic
        ? await semanticSearch(token, searchQuery)
        : await fetchNotes(token, {
          search: searchQuery || undefined,
          category: selectedCategory || undefined,
        });
      if (seq !== notesSeq.current) return;
      setWordSearch(semantic && data.mode === "text");
      const loaded: Note[] = Array.isArray(data.notes) ? data.notes : [];
      loaded.forEach((n) => statusById.current.set(n.id, n.status));
      setNotes(loaded);
    } catch (err: unknown) {
      if (seq === notesSeq.current && !quiet) toast.error(errorMessage(err, "Failed to load notes"));
    } finally {
      if (seq === notesSeq.current) setLoading(false);
    }
  }, [token, searchQuery, searchMode, selectedCategory]);

  useEffect(() => {
    if (token) loadNotes();
  }, [loadNotes, token]);

  // Stable refreshers for timers and listeners that outlive a render: they always call the
  // newest loaders, so a refresh scheduled before the user typed a search uses that search.
  const loaders = useRef({ loadCollections, loadNotes });
  useEffect(() => { loaders.current = { loadCollections, loadNotes }; }, [loadCollections, loadNotes]);
  const refreshCollections = useCallback(() => { loaders.current.loadCollections(); }, []);
  const refreshNotes = useCallback(() => { loaders.current.loadNotes(true); }, []);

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

  // Back on the tab after a while: pick up what changed elsewhere (realtime may have dropped
  // while the tab slept, and renames don't touch saves at all).
  useEffect(() => {
    lastRefresh.current = Date.now();
    function onVisible() {
      if (document.visibilityState !== "visible" || Date.now() - lastRefresh.current < FOCUS_REFRESH_MS) return;
      lastRefresh.current = Date.now();
      refreshCollections();
      refreshNotes();
    }
    window.addEventListener("focus", onVisible);
    document.addEventListener("visibilitychange", onVisible);
    return () => {
      window.removeEventListener("focus", onVisible);
      document.removeEventListener("visibilitychange", onVisible);
    };
  }, [refreshCollections, refreshNotes]);

  // A save filed into a collection this page hasn't seen (made by the pipeline, the phone or
  // another tab): fetch the list once for it, rather than showing nothing forever.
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
        toast(`New save: ${created.original_url ?? "video"}`);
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
        // Toast only on a status change, not when a note is opened or a to-do is ticked. A
        // finished save changing otherwise may be a collection change (the phone, the AI
        // backfill, a command): its collections aren't in the row, so refetch soon. A save we
        // never loaded (outside the current search) has no "before": no toast for it either.
        if (before === undefined || before === updated.status) {
          if (updated.status === "done") refreshSoon();
          return;
        }
        if (updated.status === "done") {
          toast.success(`"${updated.title}" is ready!`);
          loadRecap();
          // Processing just filed it into 1-2 collections: pick those up, and the new counts.
          refreshCollections();
          fetchNote(token, updated.id)
            .then((full: Note) => setNotes((prev) => prev.map((n) => (n.id === updated.id
              ? { ...n, note_collections: full.note_collections ?? n.note_collections } : n))))
            .catch(() => {});
        }
        else if (updated.status === "failed") toast.error(`Processing failed for "${updated.title}"`);
      })
      .subscribe();
    return () => { supabase.removeChannel(channel); };
  }, [token, user.id, supabase, loadRecap, refreshCollections, refreshSoon]);

  async function signOut() {
    await supabase.auth.signOut();
    window.location.href = "/";
  }

  function handleSubmitted(_noteId: string, submitted?: ProcessResponse["ai"]) {
    if (submitted) setAi({ mode: submitted.mode, left: submitted.free_left });
    loadNotes();
    loadRecap();
    setShowSubmit(false);
  }

  const filteredNotes = notes.filter((note) =>
    matchesState(note, stateFilter)
    && (!selectedCategory || note.category === selectedCategory)
    && (!selectedCollection || (note.note_collections ?? []).some((c) => c.collection_id === selectedCollection))
    && (!contentType || (contentType === "unstructured"
      ? getContentDetails(note.metadata) === null
      : getContentDetails(note.metadata)?.type === contentType)));
  const visibleNotes = sortNotes(filteredNotes, sortOrder);
  // Notes exist but none are visible → it's the filters (e.g. "Active" hides finished saves), not an empty vault.
  const hasFilters = Boolean(searchQuery || selectedCategory || contentType || selectedCollection) || notes.length > 0;
  const collectionsById = new Map(collections.map((c) => [c.id, c] as const));
  const hasSaves = (recap?.totals.ready ?? 0) > 0 || notes.some((n) => n.status === "done");
  const avatarUrl = user.user_metadata?.avatar_url;
  const name = user.user_metadata?.name || user.email;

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
      {/* Header */}
      <header className="sticky top-0 z-30 border-b-2 border-[#1C1C1C]"
        style={{ backgroundColor: "#F0EDE6" }}>
        <div className="max-w-7xl mx-auto px-4 sm:px-6 h-14 flex items-center justify-between gap-4">
          <div className="flex items-center gap-2 shrink-0">
            <Brain className="h-5 w-5 text-[#E85234]" />
            <span className="font-black text-[11px] tracking-[0.2em] uppercase">ReelSharing</span>
          </div>

          <div className="flex items-center gap-2">
            <button
              onClick={() => setShowSubmit((v) => !v)}
              className="flex items-center gap-1.5 px-3 py-1.5 text-[11px] font-black uppercase tracking-wider bg-[#E85234] text-white border-2 border-[#1C1C1C] shadow-[3px_3px_0px_#1C1C1C] hover:shadow-[1px_1px_0px_#1C1C1C] hover:translate-x-[2px] hover:translate-y-[2px] transition-all"
            >
              <Plus className="h-3.5 w-3.5" />
              <span className="hidden sm:inline">Add Video</span>
            </button>
            <Link
              href="/settings"
              className="flex items-center gap-1.5 p-1.5 text-[11px] font-black uppercase tracking-wider text-[#6B6560] hover:text-[#1C1C1C] transition-colors"
              title="AI keys"
            >
              <KeyRound className="h-4 w-4" />
              <span className="hidden sm:inline">AI keys</span>
            </Link>
            {avatarUrl && (
              <img src={avatarUrl} alt={name} className="h-7 w-7 border-2 border-[#1C1C1C]" />
            )}
            <button
              onClick={signOut}
              className="p-1.5 text-[#6B6560] hover:text-[#1C1C1C] transition-colors"
              title="Sign out"
            >
              <LogOut className="h-4 w-4" />
            </button>
          </div>
        </div>
      </header>

      <main className="max-w-7xl mx-auto px-4 sm:px-6 py-6 space-y-5">
        {/* Submit form */}
        {showSubmit && token && (
          <div className="relative border-2 border-[#1C1C1C] bg-[#E8E4DC] p-1">
            <button
              onClick={() => setShowSubmit(false)}
              className="absolute top-2 right-2 z-10 p-1 text-[#6B6560] hover:text-[#1C1C1C] transition-colors"
            >
              <X className="h-4 w-4" />
            </button>
            <SubmitVideo token={token} onSubmitted={handleSubmitted} />
          </div>
        )}

        {ai && ai.mode !== "own" && (
          <Link href="/settings"
            className="flex items-center gap-2 px-4 py-2.5 border-2 border-[#1C1C1C] bg-[#FFF6CC] text-xs font-bold text-[#1C1C1C] hover:shadow-[3px_3px_0px_#1C1C1C] transition-all">
            <KeyRound className="h-4 w-4 shrink-0 text-[#E85234]" />
            {ai.mode === "free" && ai.left > 0
              ? `${ai.left} free ${ai.left === 1 ? "reel" : "reels"} left — add your free Groq key`
              : "Add your AI key to process new saves"}
          </Link>
        )}

        {recap && !searchQuery && (
          <MemoryPanel token={token} recap={recap} onChanged={() => { loadRecap(); loadNotes(); }} />
        )}

        {/* Search + filters */}
        <div className="flex flex-col sm:flex-row gap-2">
          <div className="relative flex-1">
            <Search className="absolute left-3 top-1/2 -translate-y-1/2 h-4 w-4 text-[#8A8580]" />
            <input
              type="text"
              value={searchQuery}
              onChange={(e) => setSearchQuery(e.target.value)}
              placeholder="Search notes by title, keywords..."
              className="w-full pl-9 pr-3 py-2 border-2 border-[#1C1C1C] bg-[#E8E4DC] text-[#1C1C1C] text-sm placeholder-[#8A8580] focus:outline-none focus:border-[#E85234]"
            />
          </div>

          <div className="flex flex-wrap gap-2">
            <button
              onClick={() => setSearchMode((m) => (m === "text" ? "semantic" : "text"))}
              title={searchMode === "text" ? "Switch to AI semantic search" : "Switch to text search"}
              className={`flex items-center gap-1.5 px-3 py-2 text-[11px] font-black uppercase tracking-wider border-2 transition-colors ${
                searchMode === "semantic"
                  ? "bg-[#1C1C1C] text-[#F0EDE6] border-[#1C1C1C]"
                  : "bg-transparent text-[#6B6560] border-[#1C1C1C] hover:text-[#1C1C1C]"
              }`}
            >
              <Sparkles className="h-3.5 w-3.5" />
              <span className="hidden sm:inline">AI Search</span>
            </button>

            <select
              aria-label="Category"
              value={selectedCategory}
              onChange={(e) => setSelectedCategory(e.target.value)}
              className="px-3 py-2 border-2 border-[#1C1C1C] bg-[#E8E4DC] text-[#1C1C1C] text-[11px] font-black uppercase tracking-wider focus:outline-none focus:border-[#E85234]"
            >
              <option value="">All Categories</option>
              {CATEGORIES.map((c) => (
                <option key={c} value={c}>{c}</option>
              ))}
            </select>
            <select aria-label="Progress" value={stateFilter}
              onChange={(e) => setStateFilter(e.target.value as StateFilter)}
              className="px-3 py-2 border-2 border-[#1C1C1C] bg-[#E8E4DC] text-[11px] font-black uppercase">
              <option value="active">Active</option>
              <option value="new">Not opened</option>
              <option value="opened">In progress</option>
              <option value="done">Done</option>
              <option value="archived">Archived</option>
              <option value="all">Everything</option>
            </select>
            <select aria-label="Content type" value={contentType}
              onChange={(e) => setContentType(e.target.value)}
              className="px-3 py-2 border-2 border-[#1C1C1C] bg-[#E8E4DC] text-[11px] font-black uppercase">
              <option value="">All content types</option>
              {Object.entries(CONTENT_TYPES).map(([type, label]) => (
                <option key={type} value={type}>{label}</option>
              ))}
              <option value="unstructured">No structured details</option>
            </select>
            <select aria-label="Sort notes" value={sortOrder}
              onChange={(e) => setSortOrder(e.target.value as SortOrder)}
              className="px-3 py-2 border-2 border-[#1C1C1C] bg-[#E8E4DC] text-[11px] font-black uppercase">
              <option value="default">{searchQuery && searchMode === "semantic" ? "Relevance" : "Default: newest saved"}</option>
              <option value="newest">Newest saved</option>
              <option value="oldest">Oldest saved</option>
              <option value="shortest">Shortest clip</option>
              <option value="longest">Longest clip</option>
            </select>
          </div>
        </div>

        {wordSearch && searchQuery && searchMode === "semantic" && (
          <p className="-mt-3 text-[11px] text-[#6B6560]">
            Word search — <Link href="/settings" className="font-bold text-[#E85234] border-b border-[#E85234]">add a Jina key in Settings</Link> for smarter search
          </p>
        )}

        {token && !(collectionsFailed && !collectionsLoaded) && (collections.length > 0 || hasSaves) && (
          <CollectionsBar
            token={token}
            collections={collections}
            loaded={collectionsLoaded}
            selectedId={selectedCollection}
            onSelect={setSelectedCollection}
            onCollectionsChange={changeCollections}
            reloadCollections={refreshCollections}
            reloadNotes={refreshNotes}
            hasSaves={hasSaves}
            aiMode={ai?.mode ?? null}
          />
        )}

        {/* Notes grid */}
        {loading ? (
          <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-3 xl:grid-cols-4 gap-4">
            {Array.from({ length: 8 }).map((_, i) => (
              <div key={i} className="border-2 border-[#1C1C1C]/20 bg-[#E8E4DC]/50 aspect-video animate-pulse" />
            ))}
          </div>
        ) : visibleNotes.length === 0 ? (
          <div className="flex flex-col items-center justify-center py-24 text-center">
            <div className="w-16 h-16 border-2 border-[#1C1C1C]/20 flex items-center justify-center mb-6">
              <Brain className="h-8 w-8 text-[#C4BFB8]" />
            </div>
            <h2 className="text-sm font-black uppercase tracking-widest text-[#6B6560] mb-2">
              {hasFilters ? "No Notes Match Your Filters" : "Your Vault Is Empty"}
            </h2>
            <p className="text-[#8A8580] text-sm max-w-sm leading-relaxed">
              {hasFilters
                ? "Try different keywords or clear the filters."
                : "Paste a video link or upload a file to create your first knowledge note."}
            </p>
            {!showSubmit && (
              <button
                onClick={() => setShowSubmit(true)}
                className="mt-6 flex items-center gap-2 px-5 py-3 text-[11px] font-black uppercase tracking-wider bg-[#E85234] text-white border-2 border-[#1C1C1C] shadow-[4px_4px_0px_#1C1C1C] hover:shadow-[2px_2px_0px_#1C1C1C] hover:translate-x-[2px] hover:translate-y-[2px] transition-all"
              >
                <Plus className="h-4 w-4" />
                Add Your First Video
              </button>
            )}
          </div>
        ) : (
          <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-3 xl:grid-cols-4 gap-4">
            {visibleNotes.map((note) => (
              <NoteCard key={note.id} note={note} collectionsById={collectionsById} />
            ))}
          </div>
        )}
      </main>
    </div>
  );
}
