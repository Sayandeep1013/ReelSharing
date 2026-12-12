// Small text helpers.

export const clip = (text: string, max: number) => (text.length <= max ? text : text.slice(0, Math.max(0, max - 1)).trimEnd() + "…");
export const oneLine = (text: unknown) => String(text ?? "").replace(/\s+/g, " ").trim();
export const clock = (s: number | null | undefined) => {
  const at = Math.max(0, Math.round(Number(s) || 0));
  return `${Math.floor(at / 60)}:${String(at % 60).padStart(2, "0")}`;
};

/** Words for comparing: lower case, any script, no punctuation. */
export function words(text: string): string[] {
  return text.toLowerCase().normalize("NFKC").match(/[\p{L}\p{M}\p{N}]+/gu) ?? [];
}

/** "Web-design" and "web designs" are one name; "Goa 2025" and "Goa 2026" aren't. */
export function sameName(a: string, b: string): boolean {
  // "recipes" may be "recipe" or "recip": any form in common counts, as in backend/services/collections.py.
  const forms = (s: string) => {
    const key = words(s).join("");
    return [key, ...["es", "s"].filter((end) => key.endsWith(end) && key.length - end.length >= 3).map((end) => key.slice(0, -end.length))];
  };
  const other = forms(b);
  return other[0] !== "" && forms(a).some((f) => other.includes(f));
}

/** Did the user really type this? Most of its words must be in their own messages. */
export function typedByUser(quote: unknown, typed: string[]): boolean {
  const said = words(String(quote ?? ""));
  if (!said.length) return false;
  const own = new Set(typed.flatMap(words));
  return said.filter((w) => own.has(w)).length / said.length >= 0.6;
}

/** "2026-12-14T09:00" as the user's clock shows it → the moment. null if it isn't a time. */
export function localTime(value: unknown, zone: string): Date | null {
  const match = String(value ?? "").match(/^(\d{4})-(\d\d)-(\d\d)(?:[T ](\d\d):(\d\d)(?::\d\d)?)?$/);
  if (!match) return null;
  const [, y, mo, d, h = "09", mi = "00"] = match;
  const wall = Date.UTC(+y, +mo - 1, +d, +h, +mi);
  if (Number.isNaN(wall) || new Date(wall).getUTCDate() !== +d || +h > 23 || +mi > 59) return null;
  let at = wall;
  for (let i = 0; i < 2; i++) at = wall - offset(at, zone); // twice: the offset itself can change at that time
  return new Date(at);
}

function offset(at: number, zone: string): number {
  const p = Object.fromEntries(new Intl.DateTimeFormat("en-US", {
    timeZone: zone, hourCycle: "h23", year: "numeric", month: "numeric", day: "numeric", hour: "numeric", minute: "numeric", second: "numeric",
  }).formatToParts(at).map((x) => [x.type, x.value]));
  return Date.UTC(+p.year, +p.month - 1, +p.day, +p.hour, +p.minute, +p.second) - Math.floor(at / 1000) * 1000;
}

export function zoneOr(zone: unknown): string {
  try {
    new Intl.DateTimeFormat("en", { timeZone: String(zone) });
    return String(zone);
  } catch {
    return "UTC";
  }
}

export const localDate = (at: Date | string, zone: string) =>
  new Intl.DateTimeFormat("en-CA", { timeZone: zone, year: "numeric", month: "2-digit", day: "2-digit" }).format(new Date(at));
export const longDate = (at: Date | string, zone: string) =>
  new Intl.DateTimeFormat("en-GB", { timeZone: zone, weekday: "long", day: "numeric", month: "long", year: "numeric", hour: "2-digit", minute: "2-digit" }).format(new Date(at));

/** The lines that fit: best matches for the question first, then shown in their own order. */
export function fit(lines: string[], want: string, budget: number): { kept: string[]; cut: boolean } {
  if (lines.reduce((n, l) => n + l.length + 1, 0) <= budget) return { kept: lines, cut: false };
  const stem = (w: string) => w.replace(/(?<=...)s$/, "").slice(0, 5); // flaws = flaw, arrogant = arrogance
  const wanted = new Set(words(want).filter((w) => w.length > 2).map(stem));
  const hits = lines.map((l) => words(l).filter((w) => wanted.has(stem(w))).length);
  const score = lines.map((_, i) => hits[i] * 3 + (hits[i - 1] ?? 0) + (hits[i + 1] ?? 0)); // a match brings its neighbours
  const order = lines.map((_, i) => i).sort((a, b) => score[b] - score[a] || a - b);
  const keep = new Set<number>();
  let used = 0;
  for (const i of order) {
    if (used + lines[i].length + 1 > budget) {
      if (!keep.size) return { kept: [clip(lines[i], budget)], cut: true };
      continue;
    }
    keep.add(i);
    used += lines[i].length + 1;
  }
  return { kept: lines.filter((_, i) => keep.has(i)), cut: true };
}

export const chunks = <T>(list: T[], size: number): T[][] =>
  Array.from({ length: Math.ceil(list.length / size) }, (_, i) => list.slice(i * size, (i + 1) * size));

/** n of them, evenly spread, first and last included. */
export const spread = <T>(list: T[], n: number): T[] =>
  list.length <= n ? list : Array.from({ length: n }, (_, i) => list[Math.round((i * (list.length - 1)) / (n - 1))]);

export const isUuid = (v: unknown): v is string =>
  typeof v === "string" && /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(v);
