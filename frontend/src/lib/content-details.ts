import type { Note } from "@/types";

export const CATEGORIES = [
  "Education", "Cooking", "Fitness", "Tech/Coding", "Finance", "Travel",
  "Entertainment", "Health", "Design", "Business", "Gaming", "Other",
];

export const CONTENT_TYPES = {
  recipe: "Recipe", massage: "Massage", gaming: "Gaming",
  tutorial: "Tutorial", travel: "Travel", product: "Product",
  ideas: "Ideas", general: "General",
} as const;
export type ContentType = keyof typeof CONTENT_TYPES;
export type SortOrder = "default" | "newest" | "oldest" | "shortest" | "longest";
type ContentItem = { text: string; timestamp_seconds: number | null };

const FIELD_LABELS: Record<string, string> = {
  ingredients: "Ingredients", steps: "Steps", timing: "Method timing",
  servings: "Servings", substitutions: "Substitutions",
  target_areas: "Target areas", techniques: "Techniques shown", cautions: "Source cautions",
  game: "Game", mode_or_map: "Mode or map", strategy: "Strategy",
  settings: "Settings", mistakes: "Mistakes to avoid", tools: "Tools",
  prerequisites: "Prerequisites", pitfalls: "Pitfalls", practical_details: "Practical details",
  places: "Places", tips: "Tips", best_time: "Best time to go", costs: "Costs",
  products: "Products", where_to_buy: "Where to buy", prices: "Prices", alternatives: "Alternatives",
  ideas: "Ideas", facts: "Facts", explore_next: "Explore next",
};

const PLACE_SEPARATOR = " — ";

/**
 * Google Maps search link for a travel `places` item ("Name — area — why it's worth it"):
 * searches the text before the second " — " (name and area), the same as the phone.
 */
export function placeMapsUrl(text: string): string | null {
  const query = text.split(PLACE_SEPARATOR).slice(0, 2).join(PLACE_SEPARATOR).trim();
  return query ? `https://www.google.com/maps/search/?api=1&query=${encodeURIComponent(query)}` : null;
}

export function getContentDetails(metadata?: Record<string, unknown>) {
  const raw = metadata?.reelsharing_content_v1;
  if (typeof raw !== "object" || raw === null) return null;
  const data = raw as Record<string, unknown>;
  const kind = data.type;
  if (data.version !== 1 || typeof kind !== "string" || !Object.prototype.hasOwnProperty.call(CONTENT_TYPES, kind)
      || typeof data.fields !== "object" || data.fields === null) return null;
  const fields = Object.entries(data.fields).flatMap(([key, entries]) => {
    if (!Object.prototype.hasOwnProperty.call(FIELD_LABELS, key) || !Array.isArray(entries)) return [];
    const items: ContentItem[] = entries.filter((item): item is ContentItem =>
      item != null && typeof item.text === "string" && item.text.trim() !== "");
    return items.length ? [{ key, label: FIELD_LABELS[key], items }] : [];
  });
  return fields.length ? { type: kind as ContentType, fields } : null;
}

export function clipDuration(note: Pick<Note, "duration_seconds" | "metadata">) {
  const value = note.duration_seconds ?? note.metadata?.duration;
  return typeof value === "number" && Number.isFinite(value) && value > 0
    ? Math.max(1, Math.floor(value)) : null;
}

export function formatOffset(value: number) {
  const seconds = Math.floor(value);
  const hours = Math.floor(seconds / 3600);
  const minutes = Math.floor(seconds / 60) % 60;
  const tail = String(seconds % 60).padStart(2, "0");
  return hours ? `${hours}:${String(minutes).padStart(2, "0")}:${tail}` : `${minutes}:${tail}`;
}

export function sourceDate(metadata?: Record<string, unknown>) {
  const date = metadata?.upload_date;
  if (typeof date !== "string") return null;
  if (/^\d{4}-\d{2}-\d{2}$/.test(date)) return date;
  const compact = date.match(/^(\d{4})(\d{2})(\d{2})$/);
  return compact ? compact.slice(1).join("-") : null;
}

export function sortNotes(notes: Note[], order: SortOrder) {
  if (order === "default") return notes;
  return [...notes].sort((a, b) => {
    const dateDiff = Date.parse(a.created_at) - Date.parse(b.created_at);
    if (order === "oldest") return dateDiff;
    if (order === "newest") return -dateDiff;
    const left = clipDuration(a), right = clipDuration(b);
    if (left === null || right === null) {
      return left === right ? -dateDiff : left === null ? 1 : -1;
    }
    return (order === "shortest" ? left - right : right - left) || -dateDiff;
  });
}
