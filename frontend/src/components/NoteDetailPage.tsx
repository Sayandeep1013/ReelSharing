"use client";

import { useState, useEffect, useCallback, useRef } from "react";
import Link from "next/link";
import { useRouter } from "next/navigation";
import { toast } from "sonner";
import { ArrowLeft, ChevronDown, ExternalLink, MapPin, MessageCircle, RefreshCw, Trash2 } from "lucide-react";
import { fetchNote, deleteNote, updateCategory, addContentDetails, markOpened, retryNote, errorMessage } from "@/lib/api";
import { EVIDENCE_NOTES } from "@/lib/memory";
import { useVault } from "@/lib/vault";
import NoteMemory from "./NoteMemory";
import NoteCollections from "./NoteCollections";
import { Note } from "@/types";
import JobStatusBadge from "./JobStatusBadge";
import NoteCover, { coverCandidates } from "./NoteCover";
import { processingFailure } from "@/lib/processing-failure";
import TagEditor from "./TagEditor";
import TranscriptViewer from "./TranscriptViewer";
import KeyFrameGallery from "./KeyFrameGallery";
import { CATEGORIES, CONTENT_TYPES, clipDuration, formatOffset, getContentDetails, placeMapsUrl, sourceDate } from "@/lib/content-details";

function Section({ title, children, defaultOpen = true }: { title: string; children: React.ReactNode; defaultOpen?: boolean }) {
  const [open, setOpen] = useState(defaultOpen);
  return (
    <section className="border-t border-line">
      <button type="button" onClick={() => setOpen((v) => !v)} aria-expanded={open}
        className="w-full flex items-center justify-between py-4 text-left hover:text-link">
        <h2 className="text-[26px]">{title}</h2>
        <ChevronDown className={`size-5 text-dim transition-transform ${open ? "rotate-180" : ""}`} aria-hidden="true" />
      </button>
      {open && <div className="pb-6">{children}</div>}
    </section>
  );
}

// Realtime rows don't carry the save's collections or tags. A change to them (from the phone,
// the AI or another tab) touches the note; refetch them once a burst of updates settles.
const JOINS_REFRESH_MS = 1_500;
const FOCUS_REFRESH_MS = 30_000;

type Joins = Pick<Note, "note_tags" | "note_collections">;

export default function NoteDetailPage({ noteId }: { noteId: string }) {
  const v = useVault();
  const { token, supabase } = v;
  const router = useRouter();
  const openedOnce = useRef(false);
  const lastStatus = useRef<string | null>(null);
  const [retrying, setRetrying] = useState(false);
  const [note, setNoteState] = useState<Note | null>(null);
  const [loading, setLoading] = useState(true);
  const [deleting, setDeleting] = useState(false);
  const [enriching, setEnriching] = useState(false);
  // Counts this page's own collection changes. A fetch that started before one of them
  // keeps the collections we have instead of putting back the older ones.
  const collectionEdits = useRef(0);
  const noteSeq = useRef(0);

  // Changes here show on Home and Saves at once too.
  const patchVault = v.patchNote;
  const setNote = useCallback((update: (prev: Note | null) => Note | null) => {
    setNoteState((prev) => {
      const next = update(prev);
      if (next && prev !== next) {
        const { transcript: _t, ...rest } = next;
        void _t;
        queueMicrotask(() => patchVault(next.id, rest));
      }
      return next;
    });
  }, [patchVault]);

  const loadNote = useCallback(async () => {
    if (!token) return;
    const mine = ++noteSeq.current;
    const edits = collectionEdits.current;
    try {
      const data: Note = await fetchNote(token, noteId);
      if (mine !== noteSeq.current) return;
      lastStatus.current = data.status;
      setNote((prev) => (prev && edits !== collectionEdits.current
        ? { ...data, note_collections: prev.note_collections } : data));
      // Opening a note feeds the memory layer ("never opened" resurfacing).
      if (!openedOnce.current && data.status === "done") {
        openedOnce.current = true;
        markOpened(token, noteId)
          .then((r) => setNote((prev) => (prev ? { ...prev, ...r } : prev)))
          .catch(() => { openedOnce.current = false; });
      }
    } catch {
      if (mine === noteSeq.current) toast.error("Couldn’t load this save.");
    } finally {
      if (mine === noteSeq.current) setLoading(false);
    }
  }, [token, noteId, setNote]);

  useEffect(() => { if (token) loadNote(); }, [loadNote, token]);

  /** Just the save's tags and collections, which realtime rows leave out. */
  const joinsSeq = useRef(0);
  const refreshJoins = useCallback(async () => {
    if (!token) return;
    const mine = ++joinsSeq.current;
    const edits = collectionEdits.current;
    try {
      const data: Joins = await fetchNote(token, noteId);
      if (mine !== joinsSeq.current) return;
      setNote((prev) => (prev ? {
        ...prev,
        note_tags: data.note_tags ?? prev.note_tags,
        note_collections: edits === collectionEdits.current
          ? data.note_collections ?? prev.note_collections : prev.note_collections,
      } : prev));
    } catch {
      // Background refresh: keep what we show.
    }
  }, [token, noteId, setNote]);

  const joinsTimer = useRef<number | null>(null);
  useEffect(() => () => { if (joinsTimer.current !== null) window.clearTimeout(joinsTimer.current); }, []);

  useEffect(() => {
    let last = Date.now();
    function onVisible() {
      if (document.visibilityState !== "visible" || Date.now() - last < FOCUS_REFRESH_MS) return;
      last = Date.now();
      refreshJoins();
    }
    window.addEventListener("focus", onVisible);
    document.addEventListener("visibilitychange", onVisible);
    return () => {
      window.removeEventListener("focus", onVisible);
      document.removeEventListener("visibilitychange", onVisible);
    };
  }, [refreshJoins]);

  useEffect(() => {
    if (!token) return;
    const channel = supabase
      .channel(`note_${noteId}`)
      .on("postgres_changes", {
        event: "UPDATE", schema: "public", table: "notes", filter: `id=eq.${noteId}`,
      }, (payload) => {
        const updated = payload.new as Note;
        const before = lastStatus.current;
        lastStatus.current = updated.status;
        if (updated.status === "done" && before !== "done") { loadNote(); toast.success("It’s ready"); return; }
        setNote((prev) => (prev
          ? { ...prev, ...updated, note_tags: prev.note_tags, note_frames: prev.note_frames,
              note_collections: prev.note_collections } : null));
        if (updated.status === "done" && joinsTimer.current === null) {
          joinsTimer.current = window.setTimeout(() => { joinsTimer.current = null; refreshJoins(); }, JOINS_REFRESH_MS);
        }
      })
      .subscribe();
    return () => { supabase.removeChannel(channel); };
  }, [token, noteId, loadNote, refreshJoins, supabase, setNote]);

  async function handleRetry() {
    if (!token || retrying) return;
    setRetrying(true);
    try {
      await retryNote(token, noteId);
      setNote((prev) => (prev ? { ...prev, status: "pending", status_message: "Waiting to try again…", error_message: null, error_code: null } : prev));
      toast.success("Trying again. You can leave this page.");
    } catch (err: unknown) {
      toast.error(errorMessage(err, "Couldn’t try again. Try in a minute."));
    } finally {
      setRetrying(false);
    }
  }

  async function handleDelete() {
    if (!confirm("Delete this save? This can’t be undone.")) return;
    setDeleting(true);
    try {
      await deleteNote(token, noteId);
      v.refreshNotes(true);
      v.refreshRecap();
      router.push("/saves");
      toast.success("Save deleted");
    } catch (err: unknown) {
      toast.error(errorMessage(err, "Couldn’t delete it. Try again."));
      setDeleting(false);
    }
  }

  async function handleCategoryChange(category: string) {
    if (!note || !token) return;
    try {
      await updateCategory(token, noteId, category);
      setNote((prev) => (prev ? { ...prev, category } : null));
      toast.success("Category changed");
    } catch { toast.error("Couldn’t change the category. Try again."); }
  }

  async function handleAddDetails() {
    if (!note || !token || enriching) return;
    setEnriching(true);
    try {
      const { metadata, duration_seconds } = await addContentDetails(token, noteId);
      setNote((prev) => prev ? { ...prev, metadata, duration_seconds } : prev);
      if (getContentDetails(metadata)) toast.success("Details added");
      else toast.info("No details found. Nothing else changed.");
    } catch (err: unknown) {
      toast.error(errorMessage(err, "Couldn’t pull out details."));
    } finally {
      setEnriching(false);
    }
  }

  const back = <Link href="/saves" className="quiet text-sm"><ArrowLeft className="size-4" aria-hidden="true" />Saves</Link>;

  if (loading) {
    return (
      <div className="max-w-4xl space-y-4" aria-busy="true" aria-label="Loading the save">
        {back}
        <div className="pulse h-12 w-2/3 rounded-xl" />
        <div className="grid md:grid-cols-[260px_1fr] gap-6"><div className="pulse aspect-[3/4] rounded-2xl" /><div className="pulse h-48 rounded-2xl" /></div>
      </div>
    );
  }

  if (!note) {
    return (
      <div className="max-w-4xl space-y-4">
        {back}
        <p className="lead"><em>This save isn’t here. It may have been deleted.</em></p>
      </div>
    );
  }

  const details = getContentDetails(note.metadata);
  const duration = clipDuration(note);
  const published = sourceDate(note.metadata);
  const canEnrich = Boolean(note.evidence === "page" || note.transcript?.length
    || note.note_frames?.some((frame) => frame.description?.trim() || frame.ocr_text?.trim()));
  const tags = note.note_tags ?? [];
  const hasCover = coverCandidates(note).length > 0;
  const failure = note.status === "failed" ? processingFailure(note.platform, note.error_message, note.error_code) : null;
  const frames = [...(note.note_frames ?? [])].sort((a, b) => a.timestamp_seconds - b.timestamp_seconds);

  return (
    <article className="max-w-4xl">
      <div className="flex items-center justify-between gap-3 mb-5">
        {back}
        <div className="flex items-center gap-1">
          <button type="button" onClick={loadNote} className="quiet p-2 rounded-lg hover:bg-raised" aria-label="Refresh" title="Refresh">
            <RefreshCw className="size-[18px]" aria-hidden="true" />
          </button>
          <button type="button" onClick={handleDelete} disabled={deleting} className="quiet p-2 rounded-lg hover:bg-raised hover:!text-danger disabled:opacity-50"
            aria-label="Delete this save" title="Delete this save">
            <Trash2 className="size-[18px]" aria-hidden="true" />
          </button>
        </div>
      </div>

      <div className="flex items-center gap-3 flex-wrap mb-3 text-sm">
        <JobStatusBadge status={note.status} message={note.status_message} />
        {note.platform && <span className="text-dim capitalize">{note.platform}</span>}
        {note.original_url && (
          <a href={note.original_url} target="_blank" rel="noopener noreferrer" className="inline-flex items-center gap-1 font-semibold text-link">
            Open the original <ExternalLink className="size-3.5" aria-hidden="true" />
          </a>
        )}
      </div>

      <h1 className="text-[44px] sm:text-[56px] leading-[.95] mb-4">{note.title || "Reading…"}</h1>

      {/* Clip length, source date and vault save time are different. */}
      <p className="flex flex-wrap gap-x-4 gap-y-1 text-sm text-dim mb-5">
        <span>Saved <time dateTime={note.created_at}>{new Date(note.created_at).toLocaleDateString()}</time></span>
        <span>Clip length: {duration === null ? "unknown" : <span className="font-mono">{formatOffset(duration)}</span>}</span>
        {published && <span>Published <time dateTime={published}>{published}</time></span>}
      </p>

      <div className="flex flex-wrap items-center gap-3 mb-3">
        <label className="flex items-center gap-2 text-sm text-dim">
          Category
          <select aria-label="Category" value={note.category ?? ""} onChange={(e) => handleCategoryChange(e.target.value)} className="pick">
            <option value="">None</option>
            {note.category && !CATEGORIES.includes(note.category) && <option value={note.category}>{note.category}</option>}
            {CATEGORIES.map((c) => <option key={c} value={c}>{c}</option>)}
          </select>
        </label>
        {note.status === "done" && (
          <Link href={`/ask?note=${encodeURIComponent(note.id)}`} className="soft">
            <MessageCircle className="size-4" aria-hidden="true" />Ask about this save
          </Link>
        )}
      </div>

      {token && (
        <div className="mb-6">
          <NoteCollections token={token} note={note}
            onChange={(note_collections) => {
              collectionEdits.current++;
              setNote((prev) => (prev ? { ...prev, note_collections } : prev));
              v.refreshCollections();
            }} />
        </div>
      )}

      {failure && (
        <div className="box p-5 mb-6 space-y-2 border-danger">
          <p><b className="font-semibold text-danger">Couldn’t read it. </b>{failure.reason}</p>
          <p className="text-dim">{failure.nextStep}</p>
          <div className="flex flex-wrap items-center gap-2 pt-1">
            {failure.settingsLink && <Link href="/settings/ai-keys" className="soft">{failure.settingsLink}</Link>}
            {note.original_url && (
              <button type="button" onClick={handleRetry} disabled={retrying || !token} className="cta">
                {retrying ? "Trying again…" : "Retry this link"}
              </button>
            )}
          </div>
        </div>
      )}

      {note.status === "done" && EVIDENCE_NOTES[note.evidence ?? "video"] && (
        <p className="note-line mb-6">{EVIDENCE_NOTES[note.evidence ?? "video"]}</p>
      )}

      {(hasCover || note.summary) && (
        <div className={`grid gap-6 mb-6 ${hasCover && note.summary ? "md:grid-cols-[240px_minmax(0,1fr)]" : ""}`}>
          {hasCover && (
            <div className="rounded-2xl overflow-hidden aspect-[3/4] bg-raised max-w-[240px]">
              <NoteCover note={note} className="w-full h-full object-cover" alt="" />
            </div>
          )}
          {note.summary && (
            <div>
              <h2 className="text-[26px] mb-2">What it’s about</h2>
              <p className="leading-relaxed text-[16px]">{note.summary}</p>
            </div>
          )}
        </div>
      )}

      <NoteMemory token={token} note={note}
        onChange={(fields) => setNote((prev) => (prev ? { ...prev, ...fields } : prev))} />

      {details ? (
        <Section title={`Details · ${CONTENT_TYPES[details.type]}`}>
          <p className="text-sm text-dim mb-4">Pulled out of the clip by AI. A time marks the moment in the video.</p>
          {details.type === "massage" && (
            <p className="text-sm text-dim mb-4">This describes what the video shows and the cautions it gives. It isn’t medical advice.</p>
          )}
          {details.type === "product" && (
            <p className="text-sm text-dim mb-4">Prices and shops are as shown in the clip and may have changed.</p>
          )}
          <div className="grid gap-6 sm:grid-cols-2">
            {details.fields.map(({ key, label, items }) => (
              <div key={key}>
                <h3 className="text-[20px] mb-2">{label}</h3>
                <ol className="space-y-2">
                  {items.map(({ text, timestamp_seconds }, index) => {
                    const mapsUrl = details.type === "travel" && key === "places" ? placeMapsUrl(text) : null;
                    return (
                      <li key={index} className="flex gap-2 text-[15px]">
                        {key === "steps" && <span className="font-semibold text-dim font-mono">{index + 1}.</span>}
                        {typeof timestamp_seconds === "number" && Number.isFinite(timestamp_seconds) && timestamp_seconds >= 0 && (
                          <span className="shrink-0 mt-0.5 h-fit px-1.5 rounded-md bg-raised text-[12px] font-mono">{formatOffset(timestamp_seconds)}</span>
                        )}
                        <span>
                          {text}
                          {mapsUrl && (
                            <a href={mapsUrl} target="_blank" rel="noopener noreferrer"
                              className="ml-2 inline-flex items-center gap-1 text-[13px] font-semibold text-link whitespace-nowrap">
                              <MapPin className="size-3.5" aria-hidden="true" />
                              Open in Google Maps
                              <span className="sr-only"> (opens in a new tab)</span>
                            </a>
                          )}
                        </span>
                      </li>
                    );
                  })}
                </ol>
              </div>
            ))}
          </div>
        </Section>
      ) : note.status === "done" && (
        <Section title="Details">
          {canEnrich ? (
            <button type="button" onClick={handleAddDetails} disabled={enriching || !token} className="soft">
              {enriching ? "Pulling out details…" : "Pull out details from the captions and frames"}
            </button>
          ) : (
            <p className="text-sm text-dim">Not possible without saved captions or usable frames.</p>
          )}
        </Section>
      )}

      {note.key_points?.length > 0 && (
        <Section title={`Key points (${note.key_points.length})`}>
          <ul className="space-y-2.5">
            {note.key_points.map((point, i) => (
              <li key={i} className="flex gap-3">
                <span className="shrink-0 font-mono text-signal">{String(i + 1).padStart(2, "0")}</span>
                {point}
              </li>
            ))}
          </ul>
        </Section>
      )}

      {note.important_moments?.length > 0 && (
        <Section title="Moments that matter">
          <div className="space-y-3">
            {note.important_moments.map((moment, i) => (
              <div key={i} className="flex gap-3">
                <span className="shrink-0 h-fit px-2 py-0.5 rounded-md bg-signal text-on-signal text-[12px] font-mono">{moment.timestamp}</span>
                <div>
                  <p className="font-semibold">{moment.description}</p>
                  {moment.reason && <p className="text-sm text-dim mt-0.5">{moment.reason}</p>}
                </div>
              </div>
            ))}
          </div>
        </Section>
      )}

      <Section title={`Frames (${frames.length})`}>
        <KeyFrameGallery frames={frames} />
      </Section>

      <Section title="What was said" defaultOpen={false}>
        <TranscriptViewer segments={note.transcript ?? []} />
      </Section>

      <Section title="Tags">
        {token && <TagEditor noteId={noteId} token={token} tags={tags} onChanged={loadNote} />}
      </Section>

      {note.visible_text?.length > 0 && (
        <Section title="Text on screen" defaultOpen={false}>
          <div className="flex flex-wrap gap-2">
            {note.visible_text.map((text, i) => <span key={i} className="chip font-mono text-[13px]">{text}</span>)}
          </div>
        </Section>
      )}

      {note.resources?.length > 0 && (
        <Section title="Links to look at">
          <div className="space-y-2">
            {note.resources.map((res, i) => (
              <a key={i} href={res.url} target="_blank" rel="noopener noreferrer" className="hit group">
                <ExternalLink className="size-4 text-signal shrink-0 ml-1" aria-hidden="true" />
                <span className="w">
                  <b className="group-hover:text-link">{res.title}</b>
                  {res.reason && <span>{res.reason}</span>}
                </span>
              </a>
            ))}
          </div>
        </Section>
      )}

      {note.review_questions?.length > 0 && (
        <Section title="Questions to test yourself" defaultOpen={false}>
          <ol className="space-y-2.5">
            {note.review_questions.map((q, i) => (
              <li key={i} className="flex gap-3">
                <span className="shrink-0 font-mono text-signal">{String(i + 1).padStart(2, "0")}</span>
                {q}
              </li>
            ))}
          </ol>
        </Section>
      )}
    </article>
  );
}
