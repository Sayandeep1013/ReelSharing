export type NoteStatus =
  | "pending"
  | "downloading"
  | "extracting"
  | "transcribing"
  | "analyzing"
  | "embedding"
  | "researching"
  | "summarizing"
  | "done"
  | "failed";

export interface TranscriptSegment {
  start: number;
  end: number;
  text: string;
}

export interface ImportantMoment {
  timestamp: string;
  description: string;
  reason: string;
}

export interface Resource {
  title: string;
  url: string;
  reason: string;
}

export interface NoteFrame {
  frame_index: number;
  timestamp_seconds: number;
  public_url: string | null;
  description: string | null;
  ocr_text: string | null;
}

export interface NoteTag {
  tag: string;
  source: "ai" | "user";
}

export type Intent = "try" | "learn" | "buy" | "watch" | "visit" | "inspiration" | "reference" | "fun";
export type UserState = "new" | "opened" | "done" | "archived";
export type Evidence = "video" | "captions" | "page";

export interface NextAction {
  id: string;
  text: string;
  done: boolean;
  source?: "ai" | "user";
}

export interface Note {
  id: string;
  user_id: string;
  title: string;
  platform: string;
  original_url: string | null;
  thumbnail_url: string | null;
  duration_seconds: number | null;
  status: NoteStatus;
  status_message: string | null;
  error_message: string | null;
  category: string | null;
  summary: string | null;
  key_points: string[];
  important_moments: ImportantMoment[];
  visible_text: string[];
  transcript: TranscriptSegment[];
  resources: Resource[];
  review_questions: string[];
  metadata: Record<string, unknown>;
  note_tags: NoteTag[];
  note_frames: NoteFrame[];
  created_at: string;
  updated_at: string;
  // Memory layer
  intent: Intent | null;
  next_actions: NextAction[];
  user_state: UserState;
  last_opened_at: string | null;
  open_count: number;
  remind_at: string | null;
  evidence: Evidence;
  // Bring your own AI key
  error_code?: string | null;
  ai_keys?: "own" | "free" | null;
  // Living collections. Optional: realtime rows don't carry it.
  note_collections?: NoteCollectionRef[];
}

// ── Living collections (docs/collections.md) ─────────────────────────────────
export interface NoteCollectionRef {
  collection_id: string;
}

export interface Collection {
  id: string;
  name: string;
  emoji: string | null;
  description: string | null;
  source: "ai" | "user";
  created_at: string;
  updated_at: string;
  /** Number of saves in it. */
  count: number;
}

export type CollectionOp = "create" | "rename" | "delete" | "add" | "remove";

/** One applied change from POST /collections/command. Fields past op/collection vary by op. */
export interface CollectionChange {
  op: CollectionOp | string;
  collection: string;
  [key: string]: unknown;
}

export interface CollectionCommandResult {
  reply: string;
  changes: CollectionChange[];
  /** What the server left out, one short phrase each ("no collection called “X”"). */
  skipped?: string[];
  collections: Collection[];
}

export type AiMode = "own" | "free" | "none";

export interface AiKeyStatus {
  provider: string;
  label: string;
  required: boolean;
  purpose: string;
  get_key_url: string;
  set: boolean;
  last4: string | null;
  status: "ok" | "invalid" | "limited" | null;
  last_error: string | null;
  verified_at: string | null;
}

export interface AiAccount {
  mode: AiMode;
  free_reels: { used: number; limit: number; left: number };
  keys: AiKeyStatus[];
}

export interface ProcessResponse {
  note_id: string;
  status: string;
  ai?: { mode: AiMode; free_left: number } | null;
}

export interface MemoryCard {
  id: string;
  title: string;
  category: string | null;
  intent: Intent | null;
  platform: string | null;
  thumbnail_url: string | null;
  status: NoteStatus;
  user_state: UserState;
  created_at: string;
  remind_at: string | null;
}

export interface Recap {
  since: string | null;
  first_visit: boolean;
  headline: string;
  new_saves: MemoryCard[];
  new_count: number;
  open_actions: { note: MemoryCard; action: NextAction }[];
  due_reminders: MemoryCard[];
  resurface: MemoryCard[];
  interests: {
    recent_categories: { name: string; count: number }[];
    top_tags: { name: string; count: number }[];
    intents: { name: Intent; count: number }[];
  };
  totals: {
    all: number; ready: number; unopened: number; open_actions: number;
    completed: number; processing: number; failed: number;
  };
  backfilling: number;
}

export interface RelatedNote {
  id: string;
  title: string;
  category: string | null;
  intent: Intent | null;
  platform: string | null;
  thumbnail_url: string | null;
  created_at: string;
  user_state: UserState;
  similarity: number;
}
