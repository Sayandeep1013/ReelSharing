// A fake AI provider: each call takes the next reply in the list, and is recorded.

export interface Sent {
  url: string;
  auth: string;
  // deno-lint-ignore no-explicit-any
  body: any;
}

export type Reply =
  | { text: string; usage?: [number, number] }
  | { calls: [name: string, args: Record<string, unknown>][]; text?: string }
  | { status: number; body: unknown; headers?: Record<string, string> }
  | { cut: string } // some text, then the connection breaks
  | { hang: true };

const enc = new TextEncoder();
const sse = (events: unknown[], end = true) =>
  enc.encode(events.map((e) => `data: ${JSON.stringify(e)}\n\n`).join("") + (end ? "data: [DONE]\n\n" : ""));

function openai(reply: Reply): unknown[] {
  if ("calls" in reply) {
    return [
      ...(reply.text ? [{ choices: [{ delta: { content: reply.text } }] }] : []),
      ...reply.calls.flatMap(([name, args], index) => {
        const json = JSON.stringify(args);
        // Arguments arrive in pieces, as the real ones do.
        return [
          { choices: [{ delta: { tool_calls: [{ index, id: `c${index}`, type: "function", function: { name, arguments: "" } }] } }] },
          { choices: [{ delta: { tool_calls: [{ index, function: { arguments: json.slice(0, 5) } }] } }] },
          { choices: [{ delta: { tool_calls: [{ index, function: { arguments: json.slice(5) } }] } }] },
        ];
      }),
      { choices: [{ delta: {}, finish_reason: "tool_calls" }], usage: { prompt_tokens: 100, completion_tokens: 20 } },
    ];
  }
  const text = (reply as { text: string }).text;
  const [a, b] = (reply as { usage?: [number, number] }).usage ?? [100, 20];
  return [
    ...(text.match(/[\s\S]{1,12}/g) ?? []).map((content) => ({ choices: [{ delta: { content } }] })),
    { choices: [{ delta: {}, finish_reason: "stop" }] },
    { choices: [], usage: { prompt_tokens: a, completion_tokens: b } },
  ];
}

function claude(reply: Reply): unknown[] {
  const blocks = "calls" in reply
    ? reply.calls.map(([name, args], i) => ({ start: { type: "tool_use", id: `t${i}`, name, input: {} }, delta: { type: "input_json_delta", partial_json: JSON.stringify(args) } }))
    : [{ start: { type: "text", text: "" }, delta: { type: "text_delta", text: (reply as { text: string }).text } }];
  return [
    { type: "message_start", message: { id: "m", type: "message", role: "assistant", model: "claude", content: [], stop_reason: null, stop_sequence: null, usage: { input_tokens: 100, output_tokens: 1 } } },
    { type: "content_block_start", index: 0, content_block: { type: "thinking", thinking: "", signature: "" } },
    { type: "content_block_delta", index: 0, delta: { type: "signature_delta", signature: "sig" } },
    { type: "content_block_stop", index: 0 },
    ...blocks.flatMap((b, i) => [
      { type: "content_block_start", index: i + 1, content_block: b.start },
      { type: "content_block_delta", index: i + 1, delta: b.delta },
      { type: "content_block_stop", index: i + 1 },
    ]),
    { type: "message_delta", delta: { stop_reason: "calls" in reply ? "tool_use" : "end_turn", stop_sequence: null }, usage: { output_tokens: 20 } },
    { type: "message_stop" },
  ];
}

export function provider(script: Reply[] | ((sent: Sent, n: number) => Reply)) {
  const sent: Sent[] = [];
  const errors: unknown[] = []; // a check that failed inside the script: the chat would take it for a broken provider
  const fetcher = (async (input: string | URL | Request, init?: RequestInit) => {
    const url = String(input instanceof Request ? input.url : input);
    const headers = new Headers(init?.headers);
    const request = { url, auth: headers.get("authorization") ?? headers.get("x-api-key") ?? "", body: JSON.parse(String(init?.body)) };
    let reply: Reply;
    try {
      reply = typeof script === "function" ? script(request, sent.length) : script[sent.length];
      if (!reply) throw new Error(`The fake provider has no reply number ${sent.length}`);
    } catch (e) {
      errors.push(e);
      throw e;
    } finally {
      sent.push(request);
    }
    if ("hang" in reply) {
      return await new Promise((_, no) => init?.signal?.addEventListener("abort", () => no(new DOMException("aborted", "AbortError"))));
    }
    if ("status" in reply) {
      return new Response(JSON.stringify(reply.body), { status: reply.status, headers: { "content-type": "application/json", ...reply.headers } });
    }
    const anthropic = url.includes("anthropic");
    if ("cut" in reply) {
      const part = sse([{ choices: [{ delta: { content: reply.cut } }] }], false);
      let first = true;
      return new Response(new ReadableStream({
        pull(c) {
          if (first) c.enqueue(part);
          else c.error(new Error("connection reset"));
          first = false;
        },
      }), { status: 200 });
    }
    const body = anthropic
      ? enc.encode((claude(reply) as { type: string }[]).map((e) => `event: ${e.type}\ndata: ${JSON.stringify(e)}\n\n`).join(""))
      : sse(openai(reply));
    return new Response(body, { status: 200, headers: { "content-type": "text/event-stream" } });
  }) as typeof fetch;
  return { fetcher, sent, errors };
}
