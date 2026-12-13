"use client";

import { useEffect, useState } from "react";
import { ArrowDown, ArrowUp, Plus, Search, X } from "lucide-react";
import {
  ChatError, ChatUnavailable, fetchModels, isModelProvider,
  type CatalogModel, type ModelPick, type ModelPrice, type ModelProvider,
} from "@/lib/chat/api";

// ── Small helpers shared by the AI keys page ────────────────────────────────────

function usd(n: number): string {
  if (n === 0) return "$0";
  if (n < 0.1) return `$${Number(n.toPrecision(2))}`;
  return `$${n.toFixed(2).replace(/\.00$/, "")}`;
}

/** "$3 in / $15 out per 1M tokens", or "Free". */
export function priceText(price: ModelPrice | null | undefined, free = !price): string {
  if (free) return "Free";
  if (!price) return "Price not listed";
  return `${usd(price.in)} in / ${usd(price.out)} out per 1M tokens`;
}

/** A sentence for a failed call to the chat function. */
export function pickProblem(err: unknown, fallback: string): string {
  if (err instanceof ChatUnavailable) return "Models can’t be reached from the website right now. Try again later.";
  if (err instanceof ChatError) {
    if (err.code === "offline") return "You’re offline. Connect and try again.";
    return err.message || fallback;
  }
  return fallback;
}

/** The order number of a pick. The first is tried first, so it gets the accent. */
export function OrderNumber({ n, size = "size-6" }: { n: number; size?: string }) {
  return (
    <span
      className={`grid ${size} flex-none place-items-center rounded-full font-mono text-xs ${n === 1 ? "bg-signal text-on-signal" : "bg-raised text-ink"}`}
      aria-hidden="true"
    >
      {n}
    </span>
  );
}

/** Small chips for what a model can do. */
function Abilities({ m }: { m: CatalogModel }) {
  const context = m.context ? `${m.context >= 1_000_000 ? `${Math.round(m.context / 100_000) / 10}M` : `${Math.round(m.context / 1000)}K`} context` : null;
  if (!m.chat && !m.vision && !context) return null;
  return (
    <span className="mt-1 flex flex-wrap gap-1">
      {m.chat && <span className="chip px-2 py-0.5 text-xs">Tools</span>}
      {m.vision && <span className="chip px-2 py-0.5 text-xs">Images</span>}
      {context && <span className="chip px-2 py-0.5 text-xs font-mono">{context}</span>}
    </span>
  );
}

// ── Lists of models, kept a few minutes so opening a second picker is instant ──

const LIST_MS = 5 * 60_000;
const lists = new Map<ModelProvider, { at: number; models: Promise<CatalogModel[]> }>();

function loadModels(token: string, provider: ModelProvider): Promise<CatalogModel[]> {
  const hit = lists.get(provider);
  if (hit && Date.now() - hit.at < LIST_MS) return hit.models;
  const models = fetchModels(token, provider);
  lists.set(provider, { at: Date.now(), models });
  models.catch(() => { if (lists.get(provider)?.models === models) lists.delete(provider); });
  return models;
}

/** After a key is added, replaced or removed its list may be different. No provider: forget all. */
export function forgetModelLists(provider?: string) {
  if (provider === undefined) lists.clear();
  else if (isModelProvider(provider)) lists.delete(provider);
}

const toPick = (m: CatalogModel): ModelPick => ({ model: m.id, name: m.name, ...(!m.free && m.price ? { price: m.price } : {}) });

// ── The picker ─────────────────────────────────────────────────────────────────

interface Props {
  token: string;
  provider: ModelProvider;
  title: string;
  hint?: string;
  /** Models that belong here at all. The rest are not shown. */
  fits: (m: CatalogModel) => boolean;
  /** Why a model that belongs here can't be picked (shown greyed), or null. */
  blocked?: (m: CatalogModel) => string | null;
  /** "order": choose up to `max` in order, then save. "one": choosing a model is the answer. */
  mode: "order" | "one";
  max?: number;
  initial?: ModelPick[];
  /** "one" mode: models already in the list. */
  taken?: string[];
  busy?: boolean;
  onDone: (picks: ModelPick[]) => void;
  onCancel: () => void;
}

export default function ModelPicker({
  token, provider, title, hint, fits, blocked, mode, max = 3, initial = [], taken = [], busy = false, onDone, onCancel,
}: Props) {
  const [models, setModels] = useState<CatalogModel[] | null>(null);
  const [error, setError] = useState("");
  const [attempt, setAttempt] = useState(0);
  const [query, setQuery] = useState("");
  const [chosen, setChosen] = useState<ModelPick[]>(initial);

  useEffect(() => {
    if (!token) return;
    let live = true;
    loadModels(token, provider).then(
      (list) => { if (live) setModels(list); },
      (err: unknown) => { if (live) setError(pickProblem(err, "Couldn’t get the list of models. Try again.")); },
    );
    return () => { live = false; };
  }, [token, provider, attempt]);

  function retry() {
    setModels(null);
    setError("");
    setAttempt((n) => n + 1);
  }

  const fitting = (models ?? []).filter(fits);
  const q = query.trim().toLowerCase();
  const shown = q ? fitting.filter((m) => m.name.toLowerCase().includes(q) || m.id.toLowerCase().includes(q)) : fitting;
  const full = mode === "order" && chosen.length >= max;
  const unchanged = chosen.length === initial.length && chosen.every((c, i) => c.model === initial[i].model);
  const byId = new Map((models ?? []).map((m) => [m.id, m]));

  function toggle(m: CatalogModel) {
    if (mode === "one") { onDone([toPick(m)]); return; }
    setChosen((prev) => (prev.some((c) => c.model === m.id)
      ? prev.filter((c) => c.model !== m.id)
      : prev.length >= max ? prev : [...prev, toPick(m)]));
  }

  function move(i: number, by: number) {
    setChosen((prev) => {
      const j = i + by;
      if (j < 0 || j >= prev.length) return prev;
      const next = [...prev];
      [next[i], next[j]] = [next[j], next[i]];
      return next;
    });
  }

  return (
    <div className="space-y-3">
      <div className="space-y-1">
        <h3 className="text-[21px]">{title}</h3>
        {hint && <p className="text-sm text-dim">{hint}</p>}
      </div>

      {mode === "order" && (
        <div className="space-y-1.5">
          <p className="text-sm font-semibold">Your picks <span className="font-normal text-dim">· up to {max}, the first is tried first</span></p>
          {chosen.length === 0 ? (
            <p className="text-sm text-dim">Nothing picked yet. Choose from the list below.</p>
          ) : (
            <ol className="space-y-1" aria-label="Your picks, in order">
              {chosen.map((c, i) => {
                const m = byId.get(c.model);
                return (
                  <li key={c.model} className="flex items-center gap-3">
                    <OrderNumber n={i + 1} />
                    <span className="min-w-0 flex-1 leading-snug">
                      <span className="font-semibold">{c.name}</span>{" "}
                      <span className="text-[13px] text-dim">{priceText(c.price ?? m?.price, m ? m.free : !c.price)}</span>
                    </span>
                    <span className="flex flex-none items-center">
                      <button type="button" onClick={() => move(i, -1)} disabled={i === 0 || busy} aria-label={`Move ${c.name} up`} title="Move up" className="quiet p-1.5 disabled:opacity-30">
                        <ArrowUp className="size-4" aria-hidden="true" />
                      </button>
                      <button type="button" onClick={() => move(i, 1)} disabled={i === chosen.length - 1 || busy} aria-label={`Move ${c.name} down`} title="Move down" className="quiet p-1.5 disabled:opacity-30">
                        <ArrowDown className="size-4" aria-hidden="true" />
                      </button>
                      <button type="button" onClick={() => setChosen((prev) => prev.filter((p) => p.model !== c.model))} disabled={busy} aria-label={`Remove ${c.name}`} title="Remove" className="quiet p-1.5 hover:!text-danger disabled:opacity-30">
                        <X className="size-4" aria-hidden="true" />
                      </button>
                    </span>
                  </li>
                );
              })}
            </ol>
          )}
        </div>
      )}

      {error ? (
        <div className="note-line bad flex-wrap">
          <span className="flex-1">{error}</span>
          <button type="button" onClick={retry} className="soft">Try again</button>
        </div>
      ) : !models ? (
        <div className="space-y-2" aria-busy="true" aria-label="Loading the models">
          {[0, 1, 2].map((i) => <div key={i} className="pulse h-14 rounded-[11px]" />)}
        </div>
      ) : fitting.length === 0 ? (
        <p className="text-sm text-dim">None of the models on this key fit here.</p>
      ) : (
        <div className="space-y-2">
          {fitting.length > 8 && (
            <label className="find h-11">
              <Search className="size-[18px] flex-none" aria-hidden="true" />
              <span className="sr-only">Find a model</span>
              <input type="search" value={query} onChange={(e) => setQuery(e.target.value)} placeholder={`Find among ${fitting.length} models`} />
            </label>
          )}
          {full && <p className="text-[13px] text-dim">You’ve picked {max}. Remove one to pick another.</p>}
          {shown.length === 0 ? (
            <p className="text-sm text-dim">Nothing matches “{query.trim()}”.</p>
          ) : (
            <ul className="-mx-1 max-h-[380px] space-y-0.5 overflow-y-auto px-1" aria-label="Models">
              {shown.map((m) => {
                const at = chosen.findIndex((c) => c.model === m.id);
                const on = at >= 0;
                const why = m.why ?? blocked?.(m) ?? null;
                const isTaken = mode === "one" && taken.includes(m.id);
                const disabled = busy || !!why || isTaken || (full && !on);
                return (
                  <li key={m.id}>
                    <button
                      type="button"
                      onClick={() => toggle(m)}
                      disabled={disabled}
                      aria-pressed={mode === "order" ? on : undefined}
                      className={`flex w-full items-start gap-3 rounded-[11px] px-2.5 py-2 text-left enabled:hover:bg-raised disabled:cursor-default ${why || isTaken ? "opacity-55" : ""}`}
                    >
                      {on ? (
                        <OrderNumber n={at + 1} size="size-7" />
                      ) : (
                        <span className="grid size-7 flex-none place-items-center rounded-full border-2 border-line text-dim" aria-hidden="true">
                          {mode === "one" && !why && !isTaken && <Plus className="size-3.5" />}
                        </span>
                      )}
                      <span className="min-w-0 flex-1 leading-snug">
                        <span className="block font-semibold">{m.name}</span>
                        <span className="block text-[13px] text-dim">{priceText(m.price, m.free)}</span>
                        {why ? (
                          <span className="block text-[13px] text-dim">Can’t be picked: {why}</span>
                        ) : isTaken ? (
                          <span className="block text-[13px] text-dim">Already in the list</span>
                        ) : (
                          <Abilities m={m} />
                        )}
                        <span className="mt-0.5 block truncate font-mono text-xs text-dim">{m.id}</span>
                      </span>
                    </button>
                  </li>
                );
              })}
            </ul>
          )}
        </div>
      )}

      <div className="flex flex-wrap gap-2 pt-1">
        {mode === "order" && (
          <button type="button" onClick={() => onDone(chosen)} disabled={busy || unchanged} className="cta">
            {busy ? "Saving…" : "Save picks"}
          </button>
        )}
        <button type="button" onClick={onCancel} disabled={busy} className="soft">Cancel</button>
      </div>
    </div>
  );
}
