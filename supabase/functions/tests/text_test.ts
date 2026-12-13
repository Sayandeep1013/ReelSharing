import { test } from "node:test";
import assert from "node:assert/strict";
import { fit, localTime, sameName, spread, typedByUser, zoneOr } from "../chat/text.ts";
import { aboutSelf, clipTokens, historyFor, resultsFor, unname, wantsMore, wholeTopic } from "../chat/agent.ts";
import { tokens } from "../chat/router.ts";
import type { Message } from "../chat/store.ts";
import { allowedOrigin } from "../chat/cors.ts";
import { nextQuestions } from "../chat/handler.ts";

test("times are read on the user's clock", () => {
  assert.equal(localTime("2026-12-14T09:00", "Asia/Kolkata")?.toISOString(), "2026-12-14T03:30:00.000Z");
  assert.equal(localTime("2026-12-14", "Asia/Kolkata")?.toISOString(), "2026-12-14T03:30:00.000Z");
  assert.equal(localTime("2026-07-01T09:00", "America/New_York")?.toISOString(), "2026-07-01T13:00:00.000Z");
  assert.equal(localTime("2026-03-08T12:00", "America/New_York")?.toISOString(), "2026-03-08T16:00:00.000Z"); // the day the clocks change
  for (const bad of ["tomorrow", "2026-02-30T09:00", "2026-12-14T25:00", "", null]) assert.equal(localTime(bad, "UTC"), null);
  assert.equal(zoneOr("Mars/Base"), "UTC");
  assert.equal(zoneOr("Asia/Kolkata"), "Asia/Kolkata");
});

test("actions need the user's own words", () => {
  const typed = ["Remind me about the pasta reel tomorrow at 9", "I'm vegetarian btw"];
  assert.ok(typedByUser("remind me about the pasta reel", typed));
  assert.ok(typedByUser("I'm vegetarian", typed));
  assert.ok(typedByUser("कल याद दिलाना", ["मुझे कल याद दिलाना"]));
  assert.ok(!typedByUser("delete every save now", typed));
  assert.ok(!typedByUser("", typed));
  assert.ok(!typedByUser(undefined, typed));
});

test("names match across spelling, not across meaning", () => {
  assert.ok(sameName("Web design", "web-design"));
  assert.ok(sameName("Recipes", "recipe"));
  assert.ok(sameName("शतरंज", "शतरंज"));
  assert.ok(!sameName("Goa 2025", "Goa 2026"));
  assert.ok(!sameName("", ""));
});

test("a long transcript keeps the part the question is about", () => {
  const lines = Array.from({ length: 300 }, (_, i) => `0:${i} filler words number ${i}`);
  lines[200] = "3:20 his biggest flaw is arrogance";
  const { kept, cut } = fit(lines, "what flaws does he have", 1000);
  assert.ok(cut);
  assert.ok(kept.some((l) => l.includes("arrogance")));
  assert.ok(kept.join("\n").length <= 1000);
  assert.deepEqual(kept, lines.filter((l) => kept.includes(l)), "still in order");
  assert.deepEqual(spread([1, 2, 3, 4, 5, 6, 7, 8, 9], 3), [1, 5, 9]);
});

test("on Groq the results of all tools stay inside its limit, newest in full first", () => {
  const big = { call: "x", small: "word ".repeat(3000), large: "L" };
  const fitted = resultsFor("small", [[big, big], [big]]);
  assert.ok(fitted.flat().reduce((n, t) => n + tokens(t), 0) <= 3900);
  assert.ok(fitted[1][0].length > fitted[0][0].length);
  assert.deepEqual(resultsFor("large", [[big]]), [["L"]]);
  assert.ok(tokens(clipTokens("नमस्ते ".repeat(2000), 500)) <= 510);
});

test("a question about every save on a topic is recognised", () => {
  const topics = ["Design", "Web design", "Chess", "शतरंज"];
  assert.equal(wholeTopic("List all the themes across my web-design reels", topics), "Web design");
  assert.equal(wholeTopic("meri saari chess reels ke players", topics), "Chess");
  assert.equal(wholeTopic("मेरी सभी शतरंज रील", topics), "शतरंज");
  assert.equal(wholeTopic("who played in the chess reel", topics), null);
  assert.equal(wholeTopic("list all my cooking reels", topics), null);
});

test("short names at the start of a line go, look-alikes stay", () => {
  const box = { saveOf: (r: unknown) => (r === "S4" ? { title: "T1 BuZz Clutch" } as never : null), todoOf: (r: string) => (r === "T1" ? "Watch the match" : null) };
  assert.equal(unname("**S4 – “T1 BuZz Clutch”**", box), "**“T1 BuZz Clutch”** [S4]");
  assert.equal(unname("- T1: Watch the match\n2. **T1** - Watch the match\n* **T1:** Watch the match", box), "- Watch the match\n2. Watch the match\n* Watch the match");
  assert.equal(unname("• T1 [open] Watch the match\nT1\u202f[done] Watch the match\nS4 “T1 BuZz Clutch”", box), "• Watch the match\nWatch the match (done)\n“T1 BuZz Clutch” [S4]");
  for (const same of ["T1 – YFP 6", "T1: the team won", "S3: cloud storage", "T1 BuZz played"]) assert.equal(unname(same, box), same);
});

test("a message about the user themselves is noticed", () => {
  for (const yes of ["im learning neon in valorant btw", "I’m vegetarian", "what next? my favourite agent is Jett", "मुझे शतरंज पसंद है", "mujhe chess pasand hai"]) assert.ok(aboutSelf(yes), yes);
  for (const no of ["who played in the chess reel", "find the image about Miami", "which reels did i save", "show the swim one"]) assert.ok(!aboutSelf(no), no);
});

test("questions that need more than the reel says are noticed", () => {
  for (const yes of ["what can i pick up from that reel", "list the techniques with a short description of each", "why did they win", "ye kaise karu", "इसे समझाओ"]) assert.ok(wantsMore(yes), yes);
  for (const no of ["who played in the chess reel", "list all the themes", "show me the reel", "what was the score", "how many saves do i have"]) assert.ok(!wantsMore(no), no);
});

test("history starts with the user and drops old numbering", () => {
  const m = (role: "user" | "assistant", text: string) => ({ role, text } as Message);
  const turns = historyFor("small", [m("user", "a"), m("assistant", "b [1]"), m("user", "c"), m("assistant", "It was him [1, 2]."), m("user", "d")]);
  assert.equal(turns[0].role, "user");
  assert.deepEqual(turns.map((t) => t.text), ["c", "It was him.", "d"]);
});

test("only the website and its previews may call from a browser", () => {
  for (const ok of ["https://reel-sharing.vercel.app", "https://reel-sharing-git-feat-x-sayan.vercel.app", "http://localhost:3000"]) assert.equal(allowedOrigin(ok), ok);
  for (const no of ["https://evil.vercel.app", "https://reel-sharing.vercel.app.evil.com", "http://reel-sharing.vercel.app", null]) assert.equal(allowedOrigin(no), null);
});

test("suggested questions never repeat the question", () => {
  const one = { text: "", data: { saves: [{ id: "a" }], actions: [] } };
  assert.ok(!nextQuestions("Anything else like it?", one).includes("Anything else like it?"));
  assert.deepEqual(nextQuestions("hi", { text: "", data: { saves: [{ id: "a" }, { id: "b" }], actions: [{ type: "collection_add" }] } }),
    ["Which one should I open first?", "What's still open on my to-dos?"]);
});
