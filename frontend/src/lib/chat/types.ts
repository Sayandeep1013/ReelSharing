// The chat function's shapes ("Contract: chat sync", docs/website.md).

export interface ChatFocus { id: string; title: string }

export interface Chat {
  id: string;
  title: string;
  pinned: boolean;
  created_at: string;
  updated_at: string;
  deleted?: boolean;
  focus: ChatFocus[];
}

export interface ChatMessage {
  id: string;
  chat_id: string;
  role: "user" | "assistant";
  reply_to: string | null;
  text: string;
  data: Record<string, unknown>;
  created_at: string;
  /** Only on this browser's copy of a question: still being answered, or it failed. */
  state?: "asking" | "failed";
  why?: { code: string; message: string; retry_at: string | null };
}

export type ChatOp =
  | { id: string; type: "rename"; chat_id: string; title: string }
  | { id: string; type: "pin"; chat_id: string; pinned: boolean }
  | { id: string; type: "delete"; chat_id: string };

/** Something an answer asks the device to do (data.actions). */
export interface ChatAction {
  id: string;
  type: string;
  note_id: string;
  args: Record<string, unknown>;
  label: string;
  title: string;
}

/** What became of an action on this browser. */
export interface Outcome {
  s: "done" | "failed" | "ask" | "undone" | "deleted";
  why?: string;
  undo?: Record<string, unknown>;
}

export type AskEvent =
  | { type: "status"; text: string }
  | { type: "text"; delta: string }
  | { type: "reset" }
  | { type: "done"; message: ChatMessage }
  | { type: "error"; code: string; message: string; retry_at: string | null };
