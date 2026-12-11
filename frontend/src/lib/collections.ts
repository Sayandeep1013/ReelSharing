import type { Collection, CollectionChange, Note } from "@/types";

/** "🏖 Goa trip", or just the name when there is no emoji. */
export function collectionLabel(c: Pick<Collection, "name" | "emoji">) {
  const emoji = c.emoji?.trim();
  return emoji ? `${emoji} ${c.name}` : c.name;
}

export function noteCollectionIds(note: Pick<Note, "note_collections">): string[] {
  return (note.note_collections ?? []).map((ref) => ref.collection_id);
}

/** Match ignoring case and spacing. The server's same_name() is looser and gets the final say. */
export function findCollectionByName(collections: Collection[], name: string) {
  const key = name.trim().replace(/\s+/g, " ").toLowerCase();
  return key ? collections.find((c) => c.name.trim().replace(/\s+/g, " ").toLowerCase() === key) : undefined;
}

function nameOf(value: unknown): string {
  if (typeof value === "string") return value;
  if (typeof value === "object" && value !== null && typeof (value as { name?: unknown }).name === "string") {
    return (value as { name: string }).name;
  }
  return "";
}

/** How many saves an add/remove change moved: a list of note refs or a plain number. */
function noteCount(change: CollectionChange): number | null {
  for (const key of ["notes", "note_ids", "added", "removed", "count"]) {
    const value = change[key];
    if (Array.isArray(value)) return value.length;
    if (typeof value === "number" && Number.isFinite(value)) return value;
  }
  return null;
}

function saves(n: number | null) {
  return n === null ? "saves" : `${n} ${n === 1 ? "save" : "saves"}`;
}

/** One line per applied change, for the command box. */
export function describeChange(change: CollectionChange): string {
  const name = nameOf(change.collection) || "a collection";
  switch (change.op) {
    case "create":
      return `Created “${name}”`;
    case "rename": {
      const to = nameOf(change.name) || nameOf(change.to) || nameOf(change.new_name);
      return to ? `Renamed “${name}” to “${to}”` : `Renamed “${name}”`;
    }
    case "delete":
      return `Deleted “${name}” (its saves stay in your vault)`;
    case "add":
      return `Added ${saves(noteCount(change))} to “${name}”`;
    case "remove":
      return `Removed ${saves(noteCount(change))} from “${name}”`;
    default:
      return `${String(change.op)}: “${name}”`;
  }
}
