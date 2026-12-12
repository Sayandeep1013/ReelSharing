// Shapes shared by the agent, the providers and the tools.

export interface ToolSpec {
  name: string;
  description: string;
  parameters: Record<string, unknown>;
}

export interface ToolCall {
  id: string;
  name: string;
  args: Record<string, unknown>;
  bad?: boolean; // the arguments weren't valid JSON
}

/** One model turn that called tools, and what came back. `raw` is replayed only to the route that made it. */
export interface Step {
  route: string;
  raw: unknown;
  calls: ToolCall[];
  results: string[];
}

export interface Turn {
  role: "user" | "assistant";
  text: string;
}

export interface ModelRequest {
  system: string;
  history: Turn[];
  question: string;
  steps: Step[];
  tools: ToolSpec[];
  allowTools: boolean;
  maxTokens: number;
}

export interface ModelReply {
  text: string;
  calls: ToolCall[];
  raw: unknown;
  usage: { in: number; out: number } | null; // null: the provider didn't say
}

/** Runs one model call. `onText` gets text as it arrives. */
export type CallModel = (
  key: string,
  request: ModelRequest,
  onText: (delta: string) => void,
  signal: AbortSignal,
) => Promise<ModelReply>;
