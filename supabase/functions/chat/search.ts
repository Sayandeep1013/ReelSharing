// Finding saves: words and meaning together.
import type { Store } from "./store.ts";

/** gte-small, built into Supabase. 384 numbers. */
export type Embed = (text: string) => Promise<number[]>;

export interface SearchDeps {
  store: Store;
  embed: Embed | null;
  jinaKey: string | null;
  fetcher: typeof fetch;
}

// Vectors always return something; below these, it isn't about the question.
const FLOOR = { meaning: 0.78, jina: 0.35 };

async function jina(text: string, key: string, fetcher: typeof fetch): Promise<number[]> {
  const response = await fetcher("https://api.jina.ai/v1/embeddings", {
    method: "POST",
    headers: { Authorization: `Bearer ${key}`, "Content-Type": "application/json" },
    // The same model and size as backend/services/embedder.py, or the numbers can't be compared.
    body: JSON.stringify({ model: "jina-embeddings-v3", input: [text], dimensions: 1024, task: "retrieval.query" }),
    signal: AbortSignal.timeout(6000),
  });
  if (!response.ok) throw new Error(`jina ${response.status}`);
  return (await response.json()).data[0].embedding;
}

async function byMeaning(query: string, limit: number, d: SearchDeps): Promise<string[]> {
  if (d.jinaKey) {
    try {
      const hits = await d.store.searchVector("jina", await jina(query, d.jinaKey, d.fetcher), limit);
      return hits.filter((h) => h.similarity >= FLOOR.jina).map((h) => h.id);
    } catch (e) {
      console.warn("chat: jina search failed, using the built-in model", String(e).slice(0, 120));
    }
  }
  if (!d.embed) return [];
  try {
    const hits = await d.store.searchVector("meaning", await d.embed(query), limit);
    return hits.filter((h) => h.similarity >= FLOOR.meaning).map((h) => h.id);
  } catch (e) {
    console.warn("chat: meaning search failed", String(e).slice(0, 120));
    return []; // word search still answers
  }
}

/** Saves that match, best first. One that both searches like goes above one only one of them does. */
export async function findSaves(query: string, limit: number, d: SearchDeps): Promise<string[]> {
  return (await findRanked(query, limit, d)).ids;
}

/** The same, with how well each one's words match (0: found by meaning only). */
export async function findRanked(query: string, limit: number, d: SearchDeps): Promise<{ ids: string[]; ranks: Map<string, number> }> {
  const [byWords, meaning] = await Promise.all([d.store.searchWords(query, 30), byMeaning(query, 20, d)]);
  const lists = [byWords.map((w) => w.id), meaning];
  const score = new Map<string, number>();
  for (const list of lists) list.forEach((id, i) => score.set(id, (score.get(id) ?? 0) + 1 / (10 + i)));
  return {
    ids: [...score].sort((a, b) => b[1] - a[1]).slice(0, limit).map(([id]) => id),
    ranks: new Map(byWords.map((w) => [w.id, w.rank])),
  };
}
