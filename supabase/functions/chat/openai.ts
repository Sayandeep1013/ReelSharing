// Groq, Gemini, OpenRouter, OpenAI and Mistral: all speak OpenAI's chat format.
import type { Route } from "./models.ts";
import type { CallModel, ModelRequest, Step, ToolCall } from "./types.ts";
import { classify, ProviderError } from "./errors.ts";

type Message = Record<string, unknown>;
interface RawCall {
  id: string;
  type: "function";
  function: { name: string; arguments: string };
  extra_content?: unknown; // Gemini's thought signature: it has to come back with the call
}

/** What earlier tools found, as plain text: used when another model made those calls. */
export function retold(steps: Step[]): string {
  const parts = steps.flatMap((s) => s.calls.map((c, i) => `### ${c.name} ${JSON.stringify(c.args)}\n${s.results[i]}`));
  return "Tools already ran for this question. Don't repeat them; their results:\n\n" + parts.join("\n\n");
}

export function messages(request: ModelRequest, route: Route): Message[] {
  const out: Message[] = [{ role: "system", content: request.system }];
  for (const turn of request.history) out.push({ role: turn.role, content: turn.text });
  out.push({ role: "user", content: request.question });
  let foreign: Step[] = [];
  const flush = () => {
    if (foreign.length) out.push({ role: "user", content: retold(foreign) });
    foreign = [];
  };
  for (const step of request.steps) {
    if (step.route !== route.id) {
      foreign.push(step);
      continue;
    }
    flush();
    out.push(step.raw as Message);
    step.calls.forEach((call, i) => out.push({ role: "tool", tool_call_id: call.id, content: step.results[i] }));
  }
  flush();
  return out;
}

export function parseCall(id: string, name: string, json: string): ToolCall {
  try {
    const args = JSON.parse(json || "{}");
    if (args && typeof args === "object" && !Array.isArray(args)) return { id, name, args };
  } catch { /* told to the model below */ }
  return { id, name, args: {}, bad: true };
}

/** Server-sent events → the JSON after each "data:". */
export async function* events(body: ReadableStream<Uint8Array>): AsyncGenerator<Record<string, unknown>> {
  const decoder = new TextDecoder();
  let buffer = "";
  for await (const chunk of body as unknown as AsyncIterable<Uint8Array>) {
    buffer += decoder.decode(chunk, { stream: true });
    let end;
    while ((end = buffer.indexOf("\n")) >= 0) {
      const line = buffer.slice(0, end).trim();
      buffer = buffer.slice(end + 1);
      if (!line.startsWith("data:")) continue;
      const data = line.slice(5).trim();
      if (data === "[DONE]") return;
      try {
        yield JSON.parse(data);
      } catch { /* a keep-alive or half a line: skip */ }
    }
  }
}

export function openaiCompatible(route: Route, fetcher: typeof fetch = fetch): CallModel {
  return async (key, request, onText, signal) => {
    const longName = route.provider === "openai" || route.provider === "groq";
    const response = await fetcher(route.url!, {
      method: "POST",
      signal,
      headers: { "Content-Type": "application/json", Authorization: `Bearer ${key}` },
      body: JSON.stringify({
        model: route.model,
        messages: messages(request, route),
        tools: request.tools.map((t) => ({ type: "function", function: t })),
        tool_choice: request.allowTools ? "auto" : "none",
        stream: true,
        ...(route.provider === "mistral" ? {} : { stream_options: { include_usage: true } }),
        [longName ? "max_completion_tokens" : "max_tokens"]: request.maxTokens,
        ...route.extra,
      }),
    });
    if (!response.ok || !response.body) throw classify(response.status, await response.text().catch(() => ""), response.headers);

    let text = "";
    let finish = "";
    let usage: { in: number; out: number } | null = null;
    const raw: RawCall[] = [];
    for await (const event of events(response.body)) {
      if (event.error) {
        const error = event.error as { code?: number; message?: string };
        throw classify(typeof error.code === "number" ? error.code : 500, JSON.stringify(error), response.headers);
      }
      const used = event.usage as { prompt_tokens?: number; completion_tokens?: number } | undefined;
      if (used) usage = { in: used.prompt_tokens ?? 0, out: used.completion_tokens ?? 0 };
      const choice = (event.choices as { delta?: Record<string, unknown>; finish_reason?: string }[] | undefined)?.[0];
      if (choice?.finish_reason) finish = choice.finish_reason;
      const delta = choice?.delta;
      if (!delta) continue;
      if (typeof delta.content === "string" && delta.content) {
        text += delta.content;
        onText(delta.content);
      }
      for (const part of (delta.tool_calls ?? []) as (Partial<RawCall> & { index?: number })[]) {
        // Parts of one call share an index; a provider without indexes sends each call whole.
        const at = part.index ?? (part.id ? raw.length : Math.max(0, raw.length - 1));
        const call = (raw[at] ??= { id: "", type: "function", function: { name: "", arguments: "" } });
        if (part.id) call.id = part.id;
        if (part.function?.name) call.function.name = part.function.name;
        if (part.function?.arguments) call.function.arguments += part.function.arguments;
        if (part.extra_content) call.extra_content = part.extra_content;
      }
    }
    const made = raw.filter((c) => c?.function.name);
    made.forEach((c, i) => (c.id ||= `call_${i}`));
    if (finish === "content_filter") throw new ProviderError("refused", "The provider declined this question");
    // Cut off in the middle of a tool call: its arguments can't be trusted.
    const calls = made.map((c) => parseCall(c.id, c.function.name, c.function.arguments));
    if (finish === "length") calls.forEach((c) => (c.bad = true));
    if (!text.trim() && !calls.length) throw new ProviderError("server", "Empty reply", 0);
    return {
      text, calls, usage,
      raw: { role: "assistant", content: text || null, ...(made.length ? { tool_calls: made } : {}) },
    };
  };
}
