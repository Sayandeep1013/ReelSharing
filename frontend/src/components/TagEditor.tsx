"use client";

import { useState } from "react";
import { toast } from "sonner";
import { Plus, X } from "lucide-react";
import { NoteTag } from "@/types";
import { addTag, removeTag } from "@/lib/api";

interface Props {
  noteId: string;
  token: string;
  tags: NoteTag[];
  onChanged: () => void;
}

export default function TagEditor({ noteId, token, tags, onChanged }: Props) {
  const [input, setInput] = useState("");
  const [loading, setLoading] = useState<string | null>(null);

  async function handleAdd(e: React.FormEvent) {
    e.preventDefault();
    const tag = input.trim().toLowerCase();
    if (!tag) return;
    if (tags.some((t) => t.tag === tag)) { toast.error("It already has that tag."); return; }
    setLoading("add");
    try {
      await addTag(token, noteId, tag);
      setInput("");
      onChanged();
      toast.success(`Added: ${tag}`);
    } catch (err: unknown) {
      toast.error(err instanceof Error ? err.message : "Couldn’t add the tag.");
    } finally {
      setLoading(null);
    }
  }

  async function handleRemove(tag: string) {
    setLoading(tag);
    try {
      await removeTag(token, noteId, tag);
      onChanged();
    } catch (err: unknown) {
      toast.error(err instanceof Error ? err.message : "Couldn’t remove the tag.");
    } finally {
      setLoading(null);
    }
  }

  return (
    <div className="space-y-4">
      <div className="flex flex-wrap gap-2">
        {tags.length === 0 && <span className="text-sm text-dim">No tags yet.</span>}
        {tags.map(({ tag, source }) => (
          <span key={tag} className="chip" title={source === "ai" ? "Added by AI" : "Added by you"}>
            {source === "ai" && <span className="text-[11px] text-signal font-semibold">AI</span>}
            {tag}
            <button type="button" onClick={() => handleRemove(tag)} disabled={loading === tag} aria-label={`Remove the tag ${tag}`} className="quiet">
              <X className="size-3.5" aria-hidden="true" />
            </button>
          </span>
        ))}
      </div>

      <form onSubmit={handleAdd} className="flex gap-2 max-w-md">
        <input type="text" value={input} onChange={(e) => setInput(e.target.value)} placeholder="Add a tag"
          aria-label="New tag" className="field flex-1" maxLength={40} />
        <button type="submit" disabled={loading === "add" || !input.trim()} className="soft">
          <Plus className="size-4" aria-hidden="true" /> Add
        </button>
      </form>
    </div>
  );
}
