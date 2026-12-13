"use client";

import { useEffect, useRef, useState } from "react";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { toast } from "sonner";
import { Grid2x2, Grid3x3, LayoutGrid, List, Plus, Sparkles } from "lucide-react";
import CollectionsBar from "@/components/CollectionsBar";
import NoteCard from "@/components/NoteCard";
import { errorMessage, fetchNotes, semanticSearch } from "@/lib/api";
import { matchesState, type StateFilter } from "@/lib/memory";
import { CATEGORIES, CONTENT_TYPES, getContentDetails, sortNotes, type SortOrder } from "@/lib/content-details";
import { isReady, useVault } from "@/lib/vault";
import type { Note } from "@/types";
import CoverCell from "./CoverCell";

const PROGRESS: [StateFilter, string][] = [
  ["active", "Active"], ["new", "Not opened"], ["opened", "In progress"], ["done", "Done"], ["archived", "Archived"], ["all", "Everything"],
];
const SIZE_KEY = "rs-cover-size";
const VIEW_KEY = "rs-saves-view";

function stored(key: string, fallback: string) {
  try { return localStorage.getItem(key) ?? fallback; } catch { return fallback; }
}
function store(key: string, value: string) {
  try { localStorage.setItem(key, value); } catch { /* private mode */ }
}

export default function Saves({ collection }: { collection: string }) {
  const v = useVault();
  const router = useRouter();
  const [stateFilter, setStateFilter] = useState<StateFilter>("active");
  const [searchMode, setSearchMode] = useState<"text" | "semantic">("text");
  const [category, setCategory] = useState("");
  const [contentType, setContentType] = useState("");
  const [sortOrder, setSortOrder] = useState<SortOrder>("default");
  const [selectedCollection, setSelectedCollection] = useState(collection);
  const [size, setSize] = useState(190);
  const [view, setView] = useState<"covers" | "details">("covers");
  const [found, setFound] = useState<Note[] | null>(null);
  const [searching, setSearching] = useState(false);
  const [wordSearch, setWordSearch] = useState(false);

  // Remembered per browser; read after the first paint so the server's HTML matches.
  useEffect(() => {
    const s = Number(stored(SIZE_KEY, ""));
    if (s >= 120 && s <= 340) setSize(s);
    else if (window.innerWidth < 760) setSize(150);
    if (stored(VIEW_KEY, "covers") === "details") setView("details");
  }, []);

  useEffect(() => { setSelectedCollection(collection); }, [collection]);

  // A collection that was deleted or merged away can't stay selected.
  useEffect(() => {
    if (selectedCollection && v.collectionsLoaded && !v.collections.some((c) => c.id === selectedCollection)) {
      setSelectedCollection("");
    }
  }, [v.collections, v.collectionsLoaded, selectedCollection]);

  // Searching asks the server (words or meaning); only the newest reply may land.
  const seq = useRef(0);
  const query = v.query.trim();
  useEffect(() => {
    const mine = ++seq.current;
    if (!query || !v.token) { setFound(null); setSearching(false); setWordSearch(false); return; }
    setSearching(true);
    const timer = window.setTimeout(async () => {
      try {
        const semantic = searchMode === "semantic";
        const data = semantic ? await semanticSearch(v.token, query) : await fetchNotes(v.token, { search: query });
        if (mine !== seq.current) return;
        setWordSearch(semantic && data.mode === "text");
        setFound(Array.isArray(data.notes) ? data.notes : []);
      } catch (err: unknown) {
        if (mine === seq.current) toast.error(errorMessage(err, "The search didn’t work. Try again."));
      } finally {
        if (mine === seq.current) setSearching(false);
      }
    }, 250);
    return () => window.clearTimeout(timer);
  }, [query, searchMode, v.token]);

  function pickCollection(id: string) {
    setSelectedCollection(id);
    router.replace(id ? `/saves?collection=${encodeURIComponent(id)}` : "/saves", { scroll: false });
  }

  // Search results are newer rows from the server; show the vault's copy when it has one.
  const byId = new Map(v.notes.map((n) => [n.id, n] as const));
  const source = found ? found.map((n) => byId.get(n.id) ?? n) : v.notes;
  const filtered = source.filter((note) =>
    matchesState(note, stateFilter)
    && (!category || note.category === category)
    && (!selectedCollection || (note.note_collections ?? []).some((c) => c.collection_id === selectedCollection))
    && (!contentType || (contentType === "unstructured"
      ? getContentDetails(note.metadata) === null
      : getContentDetails(note.metadata)?.type === contentType)));
  const visible = sortNotes(filtered, sortOrder);
  const collectionsById = new Map(v.collections.map((c) => [c.id, c] as const));
  const hasSaves = (v.recap?.totals.ready ?? 0) > 0 || v.notes.some(isReady);
  const filtersOn = Boolean(query || category || contentType || selectedCollection || stateFilter !== "active");
  const loading = !v.notesLoaded || (searching && !found);

  return (
    <div>
      <div className="tools">
        <div role="group" aria-label="Progress" className="flex flex-wrap gap-2">
          {PROGRESS.map(([value, label]) => (
            <button key={value} type="button" className="pill" aria-pressed={stateFilter === value} onClick={() => setStateFilter(value)}>{label}</button>
          ))}
        </div>
        {view === "covers" && (
          <label className="size">
            <Grid3x3 className="size-5" aria-hidden="true" />
            <input type="range" min={120} max={340} value={size} aria-label="Cover size"
              onChange={(e) => { setSize(+e.target.value); store(SIZE_KEY, e.target.value); }} />
            <Grid2x2 className="size-5" aria-hidden="true" />
          </label>
        )}
      </div>

      <div className="tools">
        <button type="button" className="pill" aria-pressed={searchMode === "semantic"}
          onClick={() => setSearchMode((m) => (m === "text" ? "semantic" : "text"))}
          title="Find saves by what they mean, not only the words in them">
          <Sparkles className="size-4" aria-hidden="true" />Search by meaning
        </button>
        <select aria-label="Category" value={category} onChange={(e) => setCategory(e.target.value)} className="pick">
          <option value="">All categories</option>
          {CATEGORIES.map((c) => <option key={c} value={c}>{c}</option>)}
        </select>
        <select aria-label="Content type" value={contentType} onChange={(e) => setContentType(e.target.value)} className="pick">
          <option value="">All kinds of content</option>
          {Object.entries(CONTENT_TYPES).map(([type, label]) => <option key={type} value={type}>{label}</option>)}
          <option value="unstructured">No structured details</option>
        </select>
        <select aria-label="Sort" value={sortOrder} onChange={(e) => setSortOrder(e.target.value as SortOrder)} className="pick">
          <option value="default">{query && searchMode === "semantic" ? "Best match first" : "Newest saved first"}</option>
          <option value="newest">Newest saved</option>
          <option value="oldest">Oldest saved</option>
          <option value="shortest">Shortest clip</option>
          <option value="longest">Longest clip</option>
        </select>
        <div role="group" aria-label="Show as" className="theme ml-auto w-auto">
          <button type="button" aria-pressed={view === "covers"} onClick={() => { setView("covers"); store(VIEW_KEY, "covers"); }}>
            <LayoutGrid className="size-4" aria-hidden="true" />Covers
          </button>
          <button type="button" aria-pressed={view === "details"} onClick={() => { setView("details"); store(VIEW_KEY, "details"); }}>
            <List className="size-4" aria-hidden="true" />Details
          </button>
        </div>
      </div>

      {wordSearch && query && searchMode === "semantic" && (
        <p className="text-sm text-dim -mt-1 mb-3">
          Searched the words only. <Link href="/settings/ai-keys" className="text-link font-semibold">Add a Jina key</Link> to search by meaning.
        </p>
      )}

      {v.token && !(v.collectionsFailed && !v.collectionsLoaded) && (v.collections.length > 0 || hasSaves) && (
        <div className="mb-5">
          <CollectionsBar
            token={v.token}
            collections={v.collections}
            loaded={v.collectionsLoaded}
            selectedId={selectedCollection}
            onSelect={pickCollection}
            onCollectionsChange={v.changeCollections}
            reloadCollections={v.refreshCollections}
            reloadNotes={() => v.refreshNotes(true)}
            hasSaves={hasSaves}
            aiMode={v.ai?.mode ?? null}
          />
        </div>
      )}

      {loading ? (
        <div className="sheet" style={{ "--w": `${size}px` } as React.CSSProperties} aria-busy="true" aria-label="Loading your saves">
          {Array.from({ length: 8 }).map((_, i) => <div key={i} className="cell pulse" />)}
        </div>
      ) : visible.length === 0 ? (
        <div className="py-16 max-w-md">
          <p className="lead"><em>{filtersOn ? (query ? "No saves match that. Try fewer words." : "No saves match these filters.") : "Nothing here yet."}</em></p>
          {filtersOn ? (
            <button type="button" className="soft" onClick={() => {
              v.setQuery(""); setCategory(""); setContentType(""); pickCollection(""); setStateFilter("active");
            }}>Clear the search and filters</button>
          ) : (
            <button type="button" className="cta" onClick={() => v.setAddOpen(true)}><Plus className="size-5" aria-hidden="true" />Add a video</button>
          )}
        </div>
      ) : view === "covers" ? (
        <div className="sheet" style={{ "--w": `${size}px` } as React.CSSProperties}>
          {visible.map((note) => <CoverCell key={note.id} note={note} />)}
        </div>
      ) : (
        <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-3 xl:grid-cols-4 gap-4">
          {visible.map((note) => <NoteCard key={note.id} note={note} collectionsById={collectionsById} />)}
        </div>
      )}
    </div>
  );
}
