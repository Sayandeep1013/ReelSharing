// Claude, through Anthropic's SDK.
import Anthropic from "@anthropic-ai/sdk";
import type { Route } from "./models.ts";
import type { CallModel, ModelRequest, Step } from "./types.ts";
import { classify, ProviderError } from "./errors.ts";
import { retold } from "./openai.ts";

export function claudeMessages(request: ModelRequest, route: Route): Anthropic.MessageParam[] {
  const out: Anthropic.MessageParam[] = [];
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
    // Claude's own turn goes back unchanged: its thinking blocks belong with its tool calls.
    out.push({ role: "assistant", content: step.raw as Anthropic.ContentBlockParam[] });
    out.push({
      role: "user",
      content: step.calls.map((call, i) => ({ type: "tool_result" as const, tool_use_id: call.id, content: step.results[i] })),
    });
  }
  flush();
  return out;
}

export function anthropic(route: Route, fetcher?: typeof fetch): CallModel {
  return async (key, request, onText, signal) => {
    const client = new Anthropic({ apiKey: key, maxRetries: 0, ...(fetcher ? { fetch: fetcher } : {}) });
    let message: Anthropic.Message;
    try {
      const stream = client.messages.stream({
        model: route.model,
        max_tokens: request.maxTokens,
        system: request.system,
        messages: claudeMessages(request, route),
        tools: request.tools.map((t) => ({
          name: t.name, description: t.description, input_schema: t.parameters as Anthropic.Tool.InputSchema,
        })),
        tool_choice: { type: request.allowTools ? "auto" : "none" },
        thinking: { type: "adaptive" },
        output_config: { effort: "low" },
      }, { signal });
      stream.on("text", (delta) => onText(delta));
      message = await stream.finalMessage();
    } catch (e) {
      if (e instanceof Anthropic.APIUserAbortError) throw new ProviderError("server", "Timed out", 30);
      if (e instanceof Anthropic.APIError && typeof e.status === "number") {
        throw classify(e.status, JSON.stringify(e.error ?? e.message), e.headers ?? { get: () => null });
      }
      throw e;
    }
    if (message.stop_reason === "refusal") throw new ProviderError("refused", "Claude declined this question");
    const text = message.content.flatMap((b) => (b.type === "text" ? [b.text] : [])).join("");
    const calls = message.content.flatMap((b) =>
      b.type === "tool_use"
        ? [{ id: b.id, name: b.name, args: (b.input ?? {}) as Record<string, unknown>, bad: message.stop_reason === "max_tokens" }]
        : []
    );
    if (!text.trim() && !calls.length) throw new ProviderError("server", "Empty reply", 0);
    return { text, calls, raw: message.content, usage: { in: message.usage.input_tokens, out: message.usage.output_tokens } };
  };
}
