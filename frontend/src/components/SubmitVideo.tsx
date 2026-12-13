"use client";

import { useState, useRef } from "react";
import { toast } from "sonner";
import { Link2, Loader2, Upload, X } from "lucide-react";
import { useRouter } from "next/navigation";
import { errorMessage, submitUrl, submitUpload } from "@/lib/api";
import type { ProcessResponse } from "@/types";

interface Props {
  token: string;
  onSubmitted: (noteId: string, ai?: ProcessResponse["ai"]) => void;
}

export default function SubmitVideo({ token, onSubmitted }: Props) {
  const router = useRouter();
  const [mode, setMode] = useState<"url" | "file">("url");
  const [url, setUrl] = useState("");
  const [file, setFile] = useState<File | null>(null);
  const [loading, setLoading] = useState(false);
  const fileRef = useRef<HTMLInputElement>(null);

  async function handleSubmit(e: React.FormEvent) {
    e.preventDefault();
    if (loading) return;
    if (mode === "url" && !url.trim()) { toast.error("Paste a link to a video first."); return; }
    if (mode === "file" && !file) { toast.error("Choose a video file first."); return; }
    setLoading(true);
    try {
      const result = mode === "url" ? await submitUrl(token, url.trim()) : await submitUpload(token, file!);
      const keys = { label: "Add a key", onClick: () => router.push("/settings/ai-keys") };
      if (result.ai?.mode === "none") {
        toast.warning("Saved. Add your AI key to have it read.", { action: keys, duration: 10000 });
      } else if (result.ai?.mode === "free") {
        const left = result.ai.free_left;
        toast.success(left > 0
          ? `Saved. It’s being read now. ${left} free ${left === 1 ? "reel" : "reels"} left.`
          : "Saved. That was your last free reel. Add your free Groq key for the next ones.",
        left > 0 ? undefined : { action: keys, duration: 10000 });
      } else {
        toast.success("Saved. It’s being read now, and you can keep going.");
      }
      setUrl("");
      setFile(null);
      onSubmitted(result.note_id, result.ai);
    } catch (err: unknown) {
      toast.error(errorMessage(err, "Couldn’t add that video. Try again."));
    } finally {
      setLoading(false);
    }
  }

  return (
    <div>
      <div className="flex gap-2 mb-4" role="group" aria-label="How to add it">
        <button type="button" className="pill" aria-pressed={mode === "url"} onClick={() => setMode("url")}>
          <Link2 className="size-4" aria-hidden="true" /> Paste a link
        </button>
        <button type="button" className="pill" aria-pressed={mode === "file"} onClick={() => setMode("file")}>
          <Upload className="size-4" aria-hidden="true" /> Upload a file
        </button>
      </div>

      <form onSubmit={handleSubmit} className="flex flex-col sm:flex-row gap-2">
        {mode === "url" ? (
          <input type="url" value={url} onChange={(e) => setUrl(e.target.value)} className="field flex-1"
            placeholder="A YouTube, Instagram, TikTok or X link" aria-label="Video link" disabled={loading} />
        ) : (
          <div className="flex-1 flex items-center gap-2 min-w-0">
            <button type="button" onClick={() => fileRef.current?.click()} className="field flex-1 text-left truncate text-dim">
              {file ? <span className="text-ink font-semibold">{file.name}</span> : "Choose an MP4, MOV, WebM or AVI file"}
            </button>
            {file && (
              <button type="button" onClick={() => setFile(null)} className="quiet p-2" aria-label="Remove the file">
                <X className="size-4" aria-hidden="true" />
              </button>
            )}
            <input ref={fileRef} type="file" className="hidden"
              accept=".mp4,.mov,.webm,.avi,video/mp4,video/quicktime,video/webm,video/x-msvideo"
              onChange={(e) => setFile(e.target.files?.[0] ?? null)} />
          </div>
        )}
        <button type="submit" disabled={loading} className="cta">
          {loading ? <><Loader2 className="size-4 spin" aria-hidden="true" /> Adding…</> : "Add it"}
        </button>
      </form>

      <p className="text-[13px] text-dim mt-4">
        Up to 3 minutes. It’s read in the background, so you can close this and keep going.
      </p>
    </div>
  );
}
