"use client";

import { useState, useEffect, useCallback, useRef } from "react";
import Link from "next/link";
import { User } from "@supabase/supabase-js";
import { toast } from "sonner";
import { ArrowLeft, Brain, ExternalLink, ChevronDown, ChevronUp, Loader2, MapPin, Trash2, RefreshCw } from "lucide-react";
import { fetchNote, deleteNote, updateCategory, addContentDetails, markOpened, retryNote } from "@/lib/api";
import { useAccessToken } from "@/lib/use-access-token";
import { EVIDENCE_NOTES } from "@/lib/memory";
import NoteMemory from "./NoteMemory";
import NoteCollections from "./NoteCollections";
import { Note } from "@/types";
import JobStatusBadge from "./JobStatusBadge";
import NoteCover, { coverCandidates } from "./NoteCover";
import { processingFailure } from "@/lib/processing-failure";
import TagEditor from "./TagEditor";
import TranscriptViewer from "./TranscriptViewer";
import KeyFrameGallery from "./KeyFrameGallery";
import { useRouter } from "next/navigation";

import { CATEGORIES, CONTENT_TYPES, clipDuration, formatOffset, getContentDetails, placeMapsUrl, sourceDate } from "@/lib/content-details";

function Section({ title, children, defaultOpen = true }: {
  title: string;
  children: React.ReactNode;
  defaultOpen?: boolean;
}) {
  const [open, setOpen] = useState(defaultOpen);
  return (
    <div className="border-2 border-[#1C1C1C]">
      <button
        onClick={() => setOpen((v) => !v)}
        className="w-full flex items-center justify-between px-5 py-3.5 bg-[#E0DCD4] hover:bg-[#D8D3CA] transition-colors text-left border-b-2 border-[#1C1C1C]"
      >
        <span className="font-black text-[11px] uppercase tracking-widest text-[#1C1C1C]">{title}</span>
        {open
          ? <ChevronUp className="h-4 w-4 text-[#6B6560]" />
          : <ChevronDown className="h-4 w-4 text-[#6B6560]" />}
      </button>
      {open && <div className="px-5 py-4 bg-[#F0EDE6]">{children}</div>}
    </div>
  );
}

interface Props {
  noteId: string;
  user: User;
}

// Realtime rows don't carry the save's collections or tags. A change to them (from the phone,
// the AI or another tab) touches the note; refetch them once a burst of updates settles.
const JOINS_REFRESH_MS = 1_500;
const FOCUS_REFRESH_MS = 30_000;

type Joins = Pick<Note, "note_tags" | "note_collections">;

export default function NoteDetailPage({ noteId, user }: Props) {
  const { token, supabase } = useAccessToken();
  const router = useRouter();
  const openedOnce = useRef(false);
  const lastStatus = useRef<string | null>(null);
  const [retrying, setRetrying] = useState(false);
  const [note, setNote] = useState<Note | null>(null);
  const [loading, setLoading] = useState(true);
  const [deleting, setDeleting] = useState(false);
  const [enriching, setEnriching] = useState(false);
  // Counts this page's own collection changes. A fetch that started before one of them
  // keeps the collections we have instead of putting back the older ones.
  const collectionEdits = useRef(0);
  const noteSeq = useRef(0);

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
      if (mine === noteSeq.current) toast.error("Failed to load note");
    } finally {
      if (mine === noteSeq.current) setLoading(false);
    }
  }, [token, noteId]);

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
  }, [token, noteId]);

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
        if (updated.status === "done" && before !== "done") { loadNote(); toast.success("Processing complete!"); return; }
        setNote((prev) => (prev
          ? { ...prev, ...updated, note_tags: prev.note_tags, note_frames: prev.note_frames,
              note_collections: prev.note_collections } : null));
        if (updated.status === "done" && joinsTimer.current === null) {
          joinsTimer.current = window.setTimeout(() => { joinsTimer.current = null; refreshJoins(); }, JOINS_REFRESH_MS);
        }
      })
      .subscribe();
    return () => { supabase.removeChannel(channel); };
  }, [token, noteId, loadNote, refreshJoins, supabase]);

  async function handleRetry() {
    if (!token || retrying) return;
    setRetrying(true);
    try {
      await retryNote(token, noteId);
      setNote((prev) => (prev ? { ...prev, status: "pending", status_message: "Queued for retry...", error_message: null, error_code: null } : prev));
      toast.success("Retrying — you can leave this page");
    } catch (err: unknown) {
      toast.error(err instanceof Error ? err.message : "Retry failed");
    } finally {
      setRetrying(false);
    }
  }

  async function handleDelete() {
    if (!confirm("Delete this note? This cannot be undone.")) return;
    setDeleting(true);
    try {
      await deleteNote(token, noteId);
      router.push("/dashboard");
      toast.success("Note deleted");
    } catch (err: unknown) {
      toast.error(err instanceof Error ? err.message : "Delete failed");
      setDeleting(false);
    }
  }

  async function handleCategoryChange(category: string) {
    if (!note || !token) return;
    try {
      await updateCategory(token, noteId, category);
      setNote((prev) => (prev ? { ...prev, category } : null));
      toast.success("Category updated");
    } catch { toast.error("Failed to update category"); }
  }

  async function handleAddDetails() {
    if (!note || !token || enriching) return;
    setEnriching(true);
    try {
      const { metadata, duration_seconds } = await addContentDetails(token, noteId);
      setNote((prev) => prev ? { ...prev, metadata, duration_seconds } : prev);
      if (getContentDetails(metadata)) toast.success("Structured details added");
      else toast.info("No structured details found. Your original note is unchanged.");
    } catch (err: unknown) {
      toast.error(err instanceof Error ? err.message : "Could not extract details");
    } finally {
      setEnriching(false);
    }
  }

  if (loading) {
    return (
      <div
        className="min-h-screen flex items-center justify-center"
        style={{ backgroundColor: "#F0EDE6" }}
      >
        <div className="flex flex-col items-center gap-4">
          <div className="w-12 h-12 border-2 border-[#E85234] border-t-transparent animate-spin" />
          <p className="text-[11px] font-black uppercase tracking-widest text-[#6B6560]">Loading...</p>
        </div>
      </div>
    );
  }

  if (!note) {
    return (
      <div
        className="min-h-screen flex flex-col items-center justify-center gap-4"
        style={{ backgroundColor: "#F0EDE6" }}
      >
        <p className="text-[#6B6560] font-bold uppercase tracking-wider text-sm">Note not found.</p>
        <Link href="/dashboard" className="text-[11px] font-black uppercase tracking-widest text-[#E85234] border-b-2 border-[#E85234]">
          Back to Dashboard
        </Link>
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
      <header className="sticky top-0 z-30 border-b-2 border-[#1C1C1C]" style={{ backgroundColor: "#F0EDE6" }}>
        <div className="max-w-5xl mx-auto px-4 sm:px-6 h-14 flex items-center justify-between gap-4">
          <div className="flex items-center gap-3">
            <Link
              href="/dashboard"
              className="flex items-center gap-1.5 text-[#6B6560] hover:text-[#1C1C1C] transition text-[11px] font-black uppercase tracking-widest"
            >
              <ArrowLeft className="h-4 w-4" />
              <span className="hidden sm:inline">Dashboard</span>
            </Link>
            <div className="h-4 w-px bg-[#1C1C1C]/20" />
            <Brain className="h-4 w-4 text-[#E85234]" />
          </div>
          <div className="flex items-center gap-1">
            <button
              onClick={loadNote}
              className="p-2 text-[#6B6560] hover:text-[#1C1C1C] border-2 border-transparent hover:border-[#1C1C1C] transition"
              title="Refresh"
            >
              <RefreshCw className="h-4 w-4" />
            </button>
            <button
              onClick={handleDelete}
              disabled={deleting}
              className="p-2 text-[#6B6560] hover:text-red-600 border-2 border-transparent hover:border-red-600 transition disabled:opacity-50"
              title="Delete note"
            >
              <Trash2 className="h-4 w-4" />
            </button>
          </div>
        </div>
      </header>

      <main className="max-w-5xl mx-auto px-4 sm:px-6 py-8 space-y-4">
        {/* Title block */}
        <div className="border-2 border-[#1C1C1C] bg-[#E8E4DC] p-6 space-y-3">
          <div className="flex items-center gap-3 flex-wrap">
            <JobStatusBadge status={note.status} message={note.status_message} />
            {note.platform && (
              <span className="text-[10px] font-black uppercase tracking-widest text-[#8A8580]">
                {note.platform}
              </span>
            )}
            {note.original_url && (
              <a
                href={note.original_url}
                target="_blank"
                rel="noopener noreferrer"
                className="flex items-center gap-1 text-[10px] font-black uppercase tracking-wider text-[#E85234] border-b border-[#E85234]"
              >
                Original Video <ExternalLink className="h-3 w-3" />
              </a>
            )}
          </div>

          <h1 className="text-2xl sm:text-3xl font-black leading-tight uppercase tracking-tight">
            {note.title}
          </h1>

          <div className="flex items-center gap-2">
            <span className="text-[10px] font-black uppercase tracking-widest text-[#8A8580]">Category:</span>
            <select
              aria-label="Category"
              value={note.category ?? ""}
              onChange={(e) => handleCategoryChange(e.target.value)}
              className="px-2 py-1 border-2 border-[#1C1C1C] bg-[#F0EDE6] text-[11px] font-black uppercase tracking-wider text-[#1C1C1C] focus:outline-none focus:border-[#E85234]"
            >
              <option value="">Uncategorized</option>
              {note.category && !CATEGORIES.includes(note.category) && (
                <option value={note.category}>{note.category}</option>
              )}
              {CATEGORIES.map((c) => <option key={c} value={c}>{c}</option>)}
            </select>
          </div>

          {token && (
            <NoteCollections token={token} note={note}
              onChange={(note_collections) => {
                collectionEdits.current++;
                setNote((prev) => (prev ? { ...prev, note_collections } : prev));
              }} />
          )}
        </div>

        {/* Clip length, source date and vault save time are different. */}
        <div className="flex flex-wrap gap-3 text-xs text-[#6B6560]">
          <span>Saved <time dateTime={note.created_at}>{new Date(note.created_at).toLocaleDateString()}</time></span>
          <span>Clip length: {duration === null ? "Unavailable" : formatOffset(duration)}</span>
          {published && <span>Source published: <time dateTime={published}>{published}</time></span>}
        </div>

        {failure && (
          <div className="p-4 border-2 border-red-600 bg-red-50 text-red-700 text-sm space-y-1">
            <p><strong className="font-black uppercase tracking-wider">Processing failed: </strong>{failure.reason}</p>
            <p>{failure.nextStep}</p>
            <div className="flex flex-wrap items-center gap-2">
              {failure.settingsLink && (
                <Link href="/settings"
                  className="mt-2 px-3 py-1.5 text-[11px] font-black uppercase tracking-wider bg-[#F0EDE6] text-[#1C1C1C] border-2 border-[#1C1C1C] shadow-[3px_3px_0px_#1C1C1C]">
                  {failure.settingsLink}
                </Link>
              )}
              {note.original_url && (
                <button type="button" onClick={handleRetry} disabled={retrying || !token}
                  className="mt-2 px-3 py-1.5 text-[11px] font-black uppercase tracking-wider bg-[#E85234] text-white border-2 border-[#1C1C1C] shadow-[3px_3px_0px_#1C1C1C] disabled:opacity-50">
                  {retrying ? "Retrying…" : "Retry this link"}
                </button>
              )}
            </div>
          </div>
        )}

        {note.status === "done" && EVIDENCE_NOTES[note.evidence ?? "video"] && (
          <div className="p-3 border-2 border-dashed border-[#1C1C1C] bg-[#FFF6CC] text-xs text-[#1C1C1C]">
            {EVIDENCE_NOTES[note.evidence ?? "video"]}
          </div>
        )}

        {/* Thumbnail + summary */}
        <div className="grid md:grid-cols-3 gap-4">
          {hasCover && (
            <div className="md:col-span-1 border-2 border-[#1C1C1C] overflow-hidden aspect-video">
              <NoteCover note={note} className="w-full h-full object-cover" />
            </div>
          )}
          {note.summary && (
            <div className={`${hasCover ? "md:col-span-2" : "md:col-span-3"} border-2 border-[#1C1C1C] bg-[#E8E4DC] p-5`}>
              <p className="text-[10px] font-black uppercase tracking-widest text-[#E85234] mb-2">Summary</p>
              <p className="text-[#1C1C1C] leading-relaxed text-sm">{note.summary}</p>
            </div>
          )}
        </div>

        <NoteMemory token={token} note={note}
          onChange={(fields) => setNote((prev) => (prev ? { ...prev, ...fields } : prev))} />

        {details ? (
          <Section title={`Structured details · ${CONTENT_TYPES[details.type]}`}>
            <p className="text-xs text-[#6B6560] mb-4">AI-extracted from the clip. Time badges mark a position in the original video.</p>
            {details.type === "massage" && (
              <p className="text-xs text-[#6B6560] mb-4">Describes the demonstration and the source’s cautions. Not medical advice.</p>
            )}
            {details.type === "product" && (
              <p className="text-xs text-[#6B6560] mb-4">Prices and shops are as shown in the clip and may have changed.</p>
            )}
            <div className="grid gap-5 sm:grid-cols-2">
              {details.fields.map(({ key, label, items }) => (
                <div key={key}>
                  <h3 className="text-xs font-black uppercase tracking-wider mb-2">{label}</h3>
                  <ol className="space-y-2">
                    {items.map(({ text, timestamp_seconds }, index) => {
                      const mapsUrl = details.type === "travel" && key === "places" ? placeMapsUrl(text) : null;
                      return (
                        <li key={index} className="flex gap-2 text-sm">
                          {key === "steps" && <span className="font-bold">{index + 1}.</span>}
                          {typeof timestamp_seconds === "number" && Number.isFinite(timestamp_seconds) && timestamp_seconds >= 0 && (
                            <span className="shrink-0 mt-0.5 bg-[#E0DCD4] h-fit px-1.5 text-[11px] font-bold">
                              {formatOffset(timestamp_seconds)}
                            </span>
                          )}
                          <span>
                            {text}
                            {mapsUrl && (
                              <a href={mapsUrl} target="_blank" rel="noopener noreferrer"
                                className="ml-2 inline-flex items-center gap-1 text-[10px] font-black uppercase tracking-wider text-[#E85234] border-b border-[#E85234] whitespace-nowrap">
                                <MapPin className="h-3 w-3" aria-hidden="true" />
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
          <Section title="Structured details">
            {canEnrich ? (
              <button type="button" onClick={handleAddDetails} disabled={enriching || !token}
                className="text-xs font-black uppercase border-2 border-[#1C1C1C] px-3 py-2 disabled:opacity-50">
                {enriching ? "Extracting details…" : "Extract from saved captions and frames"}
              </button>
            ) : (
              <p className="text-sm text-[#6B6560]">Not available without saved captions or usable key frames.</p>
            )}
          </Section>
        )}

        {/* Key points */}
        {note.key_points?.length > 0 && (
          <Section title={`Key Points (${note.key_points.length})`}>
            <ul className="space-y-2.5">
              {note.key_points.map((point, i) => (
                <li key={i} className="flex gap-3 text-sm text-[#1C1C1C]">
                  <span className="shrink-0 font-black text-[#E85234]">{String(i + 1).padStart(2, "0")}.</span>
                  {point}
                </li>
              ))}
            </ul>
          </Section>
        )}

        {/* Important moments */}
        {note.important_moments?.length > 0 && (
          <Section title="Important Moments">
            <div className="space-y-3">
              {note.important_moments.map((moment, i) => (
                <div key={i} className="flex gap-3">
                  <span className="shrink-0 text-[10px] font-black bg-[#E85234] text-white px-2 py-1 h-fit tracking-wider">
                    {moment.timestamp}
                  </span>
                  <div>
                    <p className="text-sm font-bold text-[#1C1C1C]">{moment.description}</p>
                    {moment.reason && <p className="text-xs text-[#6B6560] mt-0.5">{moment.reason}</p>}
                  </div>
                </div>
              ))}
            </div>
          </Section>
        )}

        {/* Key frames */}
        <Section title={`Key Frames (${frames.length})`}>
          <KeyFrameGallery frames={frames} />
        </Section>

        {/* Transcript */}
        <Section title="Transcript" defaultOpen={false}>
          <TranscriptViewer segments={note.transcript ?? []} />
        </Section>

        {/* Tags */}
        <Section title="Tags">
          {token && <TagEditor noteId={noteId} token={token} tags={tags} onChanged={loadNote} />}
        </Section>

        {/* Visible text */}
        {note.visible_text?.length > 0 && (
          <Section title="Text Seen In Video" defaultOpen={false}>
            <div className="flex flex-wrap gap-2">
              {note.visible_text.map((text, i) => (
                <span key={i} className="px-2.5 py-1 border-2 border-[#1C1C1C] text-sm font-mono text-[#1C1C1C]">
                  {text}
                </span>
              ))}
            </div>
          </Section>
        )}

        {/* Related resources */}
        {note.resources?.length > 0 && (
          <Section title="Related Resources">
            <div className="space-y-2">
              {note.resources.map((res, i) => (
                <a
                  key={i}
                  href={res.url}
                  target="_blank"
                  rel="noopener noreferrer"
                  className="flex items-start gap-3 p-3 border-2 border-[#1C1C1C] bg-[#E8E4DC] hover:bg-[#E0DCD4] hover:shadow-[3px_3px_0px_#1C1C1C] hover:-translate-x-[2px] hover:-translate-y-[2px] transition-all group"
                >
                  <ExternalLink className="h-4 w-4 text-[#E85234] shrink-0 mt-0.5" />
                  <div>
                    <p className="text-sm font-bold text-[#1C1C1C] group-hover:text-[#E85234] transition-colors">
                      {res.title}
                    </p>
                    {res.reason && <p className="text-xs text-[#6B6560] mt-0.5">{res.reason}</p>}
                  </div>
                </a>
              ))}
            </div>
          </Section>
        )}

        {/* Review questions */}
        {note.review_questions?.length > 0 && (
          <Section title="Review Questions" defaultOpen={false}>
            <ol className="space-y-2.5">
              {note.review_questions.map((q, i) => (
                <li key={i} className="text-sm text-[#1C1C1C] flex gap-3">
                  <span className="shrink-0 font-black text-[#E85234]">{String(i + 1).padStart(2, "0")}.</span>
                  {q}
                </li>
              ))}
            </ol>
          </Section>
        )}
      </main>
    </div>
  );
}
