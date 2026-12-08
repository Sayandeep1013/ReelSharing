import type { Evidence, Intent, Note, UserState } from "@/types";

export const INTENT_LABELS: Record<Intent, string> = {
  try: "To try",
  learn: "To learn",
  buy: "To buy",
  watch: "To watch",
  visit: "To visit",
  inspiration: "Inspiration",
  reference: "Reference",
  fun: "For fun",
};

export const STATE_LABELS: Record<UserState, string> = {
  new: "Not opened",
  opened: "In progress",
  done: "Done",
  archived: "Archived",
};

export const EVIDENCE_NOTES: Record<Evidence, string | null> = {
  video: null,
  captions: "Made from the video's captions (YouTube). Visual details may be missing.",
  page: "The platform blocked the video itself, so this note was made from the post's caption and cover image only.",
};

export type StateFilter = "active" | "all" | UserState;

export function intentLabel(intent: string | null | undefined) {
  return intent && intent in INTENT_LABELS ? INTENT_LABELS[intent as Intent] : null;
}

export function openActionCount(note: Pick<Note, "next_actions">) {
  return (note.next_actions ?? []).filter((a) => !a.done).length;
}

export function matchesState(note: Pick<Note, "user_state">, filter: StateFilter) {
  const state = note.user_state ?? "new";
  if (filter === "all") return true;
  if (filter === "active") return state !== "archived" && state !== "done";
  return state === filter;
}

/** Reminder presets, as ISO strings in the user's local time. */
export function reminderPresets(now = new Date()) {
  const at9 = (d: Date) => { d.setHours(9, 0, 0, 0); return d; };
  const day = (offset: number) => at9(new Date(now.getFullYear(), now.getMonth(), now.getDate() + offset));
  const weekday = now.getDay(); // 0 = Sunday, 6 = Saturday
  const early = now.getHours() < 9;
  // Saturday/Sunday before 9am → today; Saturday later → Sunday; Sunday later → next Saturday.
  const weekendOffset = (weekday === 6 || weekday === 0) && early ? 0
    : weekday === 6 ? 1
    : (6 - weekday + 7) % 7 || 7;
  const tomorrow = day(1);
  const weekend = day(weekendOffset);
  const nextWeek = day(7);
  return [
    { label: "Tomorrow", value: tomorrow.toISOString() },
    { label: weekday === 0 && !early ? "Next weekend" : "This weekend", value: weekend.toISOString() },
    { label: "Next week", value: nextWeek.toISOString() },
  ];
}
