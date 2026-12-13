"use client";

import { useCallback, useEffect, useRef, useState } from "react";
import { toast } from "sonner";
import { ArrowDown, ArrowUp, Plus, Sparkles, X } from "lucide-react";
import ModelPicker, { OrderNumber, pickProblem, priceText } from "@/components/ModelPicker";
import {
  fetchModelSettings, isModelProvider, MODEL_PROVIDERS, PROVIDER_NAMES, saveModelSettings,
  type CatalogModel, type ModelPick, type ModelProvider, type ModelSettings, type ModelSettingsView,
  type SaveKind, type SavePick,
} from "@/lib/chat/api";
import type { AiKeyStatus } from "@/types";

// ── The picks, loaded once for the page ────────────────────────────────────────

export function useModelSettings(token: string) {
  const [view, setView] = useState<ModelSettingsView | null>(null);
  const [error, setError] = useState("");
  const [saving, setSaving] = useState(false);
  const inFlight = useRef(false);

  const load = useCallback(async () => {
    if (!token) return;
    try {
      setView(await fetchModelSettings(token));
      setError("");
    } catch (err: unknown) {
      setError(pickProblem(err, "Couldn’t load the models you picked."));
    }
  }, [token]);

  useEffect(() => { load(); }, [load]);

  /**
   * Saves a change to the picks. Returns the server's sentences about picks it refused, or null
   * when another save is still running. Throws an Error with a sentence when it fails.
   */
  const save = useCallback(async (change: (s: ModelSettings) => ModelSettings): Promise<string[] | null> => {
    if (!view || !token || inFlight.current) return null;
    inFlight.current = true;
    setSaving(true);
    try {
      const next = await saveModelSettings(token, change(view.settings));
      setView(next);
      return next.dropped ?? [];
    } catch (err: unknown) {
      throw new Error(pickProblem(err, "Couldn’t save your picks. Try again."));
    } finally {
      inFlight.current = false;
      setSaving(false);
    }
  }, [token, view]);

  return { view, error, saving, load, save };
}

export type ModelSettingsState = ReturnType<typeof useModelSettings>;

/** Sentences from the server about picks it left out. */
function Dropped({ lines }: { lines: string[] }) {
  if (!lines.length) return null;
  return (
    <div className="note-line bad items-start" role="status">
      <div className="space-y-1">
        <p className="font-semibold">{lines.length === 1 ? "One pick was left out" : `${lines.length} picks were left out`}</p>
        <ul className="space-y-0.5">{lines.map((line, i) => <li key={i}>{line}</li>)}</ul>
      </div>
    </div>
  );
}

function limitNote(provider: ModelProvider) {
  return `Paid: used only once ${PROVIDER_NAMES[provider]} has a monthly limit. Set one in the app’s chat settings.`;
}

function isFuture(iso: string | null | undefined): boolean {
  return !!iso && Date.parse(iso) > Date.now();
}

const PAID_PROVIDERS: ModelProvider[] = ["openrouter", "anthropic", "openai", "mistral"];

// ── Chat: the models one key is used with ──────────────────────────────────────

/** Chat groups on each key (supabase/functions/chat/models.ts). OpenRouter has two on one key. */
const CHAT_GROUPS: Record<ModelProvider, { id: string; title: string; paid: boolean }[]> = {
  groq: [{ id: "groq", title: "Models", paid: false }],
  gemini: [{ id: "gemini", title: "Models", paid: false }],
  openrouter: [{ id: "openrouter_free", title: "Free models", paid: false }, { id: "openrouter", title: "Paid models", paid: true }],
  anthropic: [{ id: "anthropic", title: "Models", paid: true }],
  openai: [{ id: "openai", title: "Models", paid: true }],
  mistral: [{ id: "mistral", title: "Models", paid: true }],
};

/** The group rule: a model needs tools; OpenRouter's free group takes free models, its paid group the rest. */
function chatFits(groupId: string) {
  return (m: CatalogModel) => m.chat && (groupId === "openrouter_free" ? m.free : groupId === "openrouter" ? !m.free : true);
}

function chatBlocked(paid: boolean) {
  return (m: CatalogModel) => (paid && !m.price ? "its price isn’t listed, so a monthly limit can’t be kept" : null);
}

function PickList({ picks }: { picks: ModelPick[] }) {
  return (
    <ol className="space-y-1.5">
      {picks.map((p, i) => (
        <li key={p.model} className="flex items-center gap-3">
          <OrderNumber n={i + 1} />
          <span className="min-w-0 flex-1 leading-snug">
            <span className="font-semibold">{p.name}</span>{" "}
            <span className="text-[13px] text-dim">{priceText(p.price)}</span>
          </span>
        </li>
      ))}
    </ol>
  );
}

export function ChatModels({ token, provider, state, prompt = false, onPrompted }: {
  token: string;
  provider: ModelProvider;
  state: ModelSettingsState;
  /** The key was just added: ask for its models. */
  prompt?: boolean;
  onPrompted?: () => void;
}) {
  const [open, setOpen] = useState<string | null>(null);
  const [dropped, setDropped] = useState<string[]>([]);
  const [error, setError] = useState("");
  const box = useRef<HTMLDivElement>(null);
  const { view } = state;

  useEffect(() => {
    if (prompt) box.current?.scrollIntoView({ behavior: "smooth", block: "center" });
  }, [prompt]);

  if (!view) {
    return (
      <div className="border-t pt-4">
        {state.error
          ? <p className="text-sm text-dim">The models this key is used with couldn’t be loaded.</p>
          : <div className="pulse h-12 rounded-[11px]" aria-busy="true" aria-label="Loading the models" />}
      </div>
    );
  }

  const groups = CHAT_GROUPS[provider];
  const picksOf = (id: string) => view.settings.models[id] ?? [];
  const none = groups.every((g) => picksOf(g.id).length === 0);
  const limit = view.settings.limits[provider];
  const single = groups.length === 1;

  async function savePicks(groupId: string, picks: ModelPick[]) {
    setError("");
    setDropped([]);
    try {
      const out = await state.save((s) => {
        const models = { ...s.models };
        if (picks.length) models[groupId] = picks;
        else delete models[groupId];
        return { ...s, models };
      });
      if (out === null) return;
      setDropped(out);
      setOpen(null);
      onPrompted?.();
      if (!out.length) toast.success(picks.length ? "Models saved" : "Models cleared");
    } catch (err: unknown) {
      setError(err instanceof Error ? err.message : "Couldn’t save your picks. Try again.");
    }
  }

  function pickButton(groupId: string, hasPicks: boolean) {
    if (open === groupId) return null;
    return (
      <button type="button" onClick={() => { setOpen(groupId); setDropped([]); setError(""); }} disabled={state.saving} className="soft">
        {hasPicks ? "Change" : "Pick models"}
      </button>
    );
  }

  return (
    <div ref={box} className="space-y-3 border-t pt-4">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div className="space-y-1">
          <h3 className="text-[21px]">Models</h3>
          <p className="text-sm text-dim">Used in chat. The first is tried first; the next takes over if it fails.</p>
        </div>
        {single && pickButton(groups[0].id, !none)}
      </div>

      {none && (prompt && open === null ? (
        <div className="note-line flex-wrap">
          <Sparkles className="size-[18px]" aria-hidden="true" />
          <span className="flex-1">Key saved. Now pick the models it’s used with: it isn’t used in chat until you do.</span>
          <button type="button" onClick={() => setOpen(groups[0].id)} className="cta">Pick models</button>
        </div>
      ) : (
        <p className="text-sm font-semibold text-link">Pick a model: this key isn’t used in chat until you do.</p>
      ))}

      {groups.map((g) => {
        const picks = picksOf(g.id);
        const resting = view.models.find((v) => v.id === g.id)?.resting_until;
        return (
          <div key={g.id} className="space-y-2">
            {!single && (
              <div className="flex flex-wrap items-center justify-between gap-2 pt-1">
                <h4 className="font-semibold">{g.title}</h4>
                {pickButton(g.id, picks.length > 0)}
              </div>
            )}
            {picks.length > 0 ? <PickList picks={picks} /> : !single && <p className="text-sm text-dim">None picked.</p>}
            {g.paid && picks.length > 0 && !limit && <p className="text-[13px] text-dim">{limitNote(provider)}</p>}
            {picks.length > 0 && isFuture(resting) && (
              <p className="text-[13px] text-dim">
                The first pick hit its limit. It rests until {new Date(resting as string).toLocaleTimeString([], { hour: "numeric", minute: "2-digit" })}, and the next one answers meanwhile.
              </p>
            )}
            {open === g.id && (
              <div className="rounded-[13px] border p-4">
                <ModelPicker
                  token={token}
                  provider={provider}
                  title={single ? `Pick ${PROVIDER_NAMES[provider]} models` : `Pick ${g.title.toLowerCase()}`}
                  hint={g.paid
                    ? `Only models that can use the chat’s tools and have a listed price. Paid models count against your monthly limit for ${PROVIDER_NAMES[provider]}.`
                    : "Only models that can use the chat’s tools are shown."}
                  fits={chatFits(g.id)}
                  blocked={chatBlocked(g.paid)}
                  mode="order"
                  max={view.max_picks}
                  initial={picks}
                  busy={state.saving}
                  onDone={(next) => savePicks(g.id, next)}
                  onCancel={() => setOpen(null)}
                />
              </div>
            )}
          </div>
        );
      })}

      {error && <p className="text-sm font-semibold text-danger" role="alert">{error}</p>}
      <Dropped lines={dropped} />
    </div>
  );
}

// ── Saving reels: who writes summaries and who reads frames ────────────────────

const SAVE_LISTS: { kind: SaveKind; title: string; empty: string; can: string }[] = [
  { kind: "text", title: "Writes summaries", empty: "Nothing picked.", can: "can write summaries" },
  { kind: "vision", title: "Reads frames", empty: "Nothing picked: reels are saved without reading their frames.", can: "can read frames" },
];

function saveFits(kind: SaveKind) {
  return (m: CatalogModel) => (kind === "text" ? m.text : m.vision);
}

function saveBlocked(provider: ModelProvider) {
  return (m: CatalogModel) => (PAID_PROVIDERS.includes(provider) && !m.free && !m.price
    ? "its price isn’t listed, so a monthly limit can’t be kept" : null);
}

export function SavingModels({ token, keys, state }: { token: string; keys: AiKeyStatus[]; state: ModelSettingsState }) {
  const [adding, setAdding] = useState<SaveKind | null>(null);
  const [addFrom, setAddFrom] = useState<ModelProvider | null>(null);
  const [dropped, setDropped] = useState<string[]>([]);
  const [error, setError] = useState("");
  const { view } = state;

  const keyOf = (p: string) => keys.find((k) => k.provider === p);
  const working = MODEL_PROVIDERS.filter((p) => {
    const k = keyOf(p);
    return !!k && k.set && k.status !== "invalid";
  });
  const hasGroq = !!keyOf("groq")?.set;

  async function change(kind: SaveKind, list: SavePick[], done: string): Promise<boolean> {
    setError("");
    setDropped([]);
    try {
      const out = await state.save((s) => ({ ...s, saving: { ...s.saving, [kind]: list } }));
      if (out === null) return false;
      setDropped(out);
      if (!out.length) toast.success(done);
      return true;
    } catch (err: unknown) {
      setError(err instanceof Error ? err.message : "Couldn’t save your picks. Try again.");
      return false;
    }
  }

  function startAdding(kind: SaveKind) {
    setAdding(kind);
    setAddFrom(working.length === 1 ? working[0] : null);
    setDropped([]);
    setError("");
  }

  function stopAdding() {
    setAdding(null);
    setAddFrom(null);
  }

  return (
    <section id="saving-reels" aria-labelledby="saving-heading" className="box scroll-mt-6 space-y-4 p-5">
      <div className="space-y-1">
        <h2 id="saving-heading" className="text-[24px]">Saving reels</h2>
        <p className="text-sm text-dim">
          Which models save reels on your keys. They’re tried in order: when one hits its limit, the next takes over.
          Speech to text stays on Groq.
        </p>
      </div>

      {!view ? (
        state.error ? (
          <div className="note-line bad flex-wrap">
            <span className="flex-1">{state.error}</span>
            <button type="button" onClick={state.load} className="soft">Try again</button>
          </div>
        ) : (
          <div className="space-y-3" aria-busy="true" aria-label="Loading the models">
            {[0, 1].map((i) => <div key={i} className="pulse h-16 rounded-[13px]" />)}
          </div>
        )
      ) : (
        <>
          {!hasGroq && (
            <p className="text-sm text-dim">Saving on your own keys needs a Groq key: it turns speech into text.</p>
          )}
          {hasGroq && view.settings.saving.text.length === 0 && (
            <p className="note-line bad font-semibold" role="alert">
              Reels can’t be saved on your keys until you pick a model that writes summaries.
            </p>
          )}

          {SAVE_LISTS.map(({ kind, title, empty, can }) => {
            const list = view.settings.saving[kind];
            const full = list.length >= view.max_save_picks;
            return (
              <div key={kind} className="space-y-2 border-t pt-4">
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <h3 className="text-[21px]">{title}</h3>
                  {adding !== kind && (
                    <button type="button" onClick={() => startAdding(kind)} disabled={state.saving || full || working.length === 0} className="soft">
                      <Plus className="size-4" aria-hidden="true" /> Add a model
                    </button>
                  )}
                </div>

                {list.length === 0 ? (
                  <p className="text-sm text-dim">{empty}</p>
                ) : (
                  <ol className="space-y-1" aria-label={title}>
                    {list.map((p, i) => {
                      const k = keyOf(p.provider);
                      const keyProblem = !k?.set ? `Needs a ${PROVIDER_NAMES[p.provider]} key.`
                        : k.status === "invalid" ? `Your ${PROVIDER_NAMES[p.provider]} key was rejected.` : "";
                      const move = (by: number) => {
                        const next = [...list];
                        [next[i], next[i + by]] = [next[i + by], next[i]];
                        change(kind, next, "Order saved");
                      };
                      return (
                        <li key={`${p.provider}:${p.model}`} className="flex items-center gap-3 py-1">
                          <OrderNumber n={i + 1} />
                          <span className="min-w-0 flex-1 leading-snug">
                            <span className="font-semibold">{p.name}</span>{" "}
                            <span className="text-[13px] text-dim">{PROVIDER_NAMES[p.provider] ?? p.provider} · {priceText(p.price)}</span>
                            {keyProblem && <span className="block text-[13px] text-danger">{keyProblem}</span>}
                            {!keyProblem && p.price && !view.settings.limits[p.provider] && (
                              <span className="block text-[13px] text-dim">{limitNote(p.provider)}</span>
                            )}
                          </span>
                          <span className="flex flex-none items-center">
                            <button type="button" onClick={() => move(-1)} disabled={i === 0 || state.saving} aria-label={`Move ${p.name} up`} title="Move up" className="quiet p-1.5 disabled:opacity-30">
                              <ArrowUp className="size-4" aria-hidden="true" />
                            </button>
                            <button type="button" onClick={() => move(1)} disabled={i === list.length - 1 || state.saving} aria-label={`Move ${p.name} down`} title="Move down" className="quiet p-1.5 disabled:opacity-30">
                              <ArrowDown className="size-4" aria-hidden="true" />
                            </button>
                            <button type="button" onClick={() => change(kind, list.filter((_, j) => j !== i), `Removed ${p.name}`)} disabled={state.saving} aria-label={`Remove ${p.name}`} title="Remove" className="quiet p-1.5 hover:!text-danger disabled:opacity-30">
                              <X className="size-4" aria-hidden="true" />
                            </button>
                          </span>
                        </li>
                      );
                    })}
                  </ol>
                )}

                {full && adding !== kind && <p className="text-[13px] text-dim">Up to {view.max_save_picks}. Remove one to add another.</p>}
                {working.length === 0 && <p className="text-[13px] text-dim">Add a working key above to pick models.</p>}

                {adding === kind && (
                  <div className="space-y-3 rounded-[13px] border p-4">
                    {working.length > 1 && (
                      <div className="space-y-2">
                        <p className="text-sm font-semibold">From which key?</p>
                        <div role="group" aria-label="From which key" className="flex flex-wrap gap-2">
                          {working.map((p) => (
                            <button key={p} type="button" onClick={() => setAddFrom(p)} aria-pressed={addFrom === p} className="pill">
                              {PROVIDER_NAMES[p]}
                            </button>
                          ))}
                        </div>
                      </div>
                    )}
                    {addFrom ? (
                      <ModelPicker
                        key={`${kind}:${addFrom}`}
                        token={token}
                        provider={addFrom}
                        title={`${PROVIDER_NAMES[addFrom]} models that ${can}`}
                        hint={PAID_PROVIDERS.includes(addFrom)
                          ? `Paid models count against your monthly limit for ${PROVIDER_NAMES[addFrom]}.`
                          : undefined}
                        fits={saveFits(kind)}
                        blocked={saveBlocked(addFrom)}
                        mode="one"
                        taken={list.filter((p) => p.provider === addFrom).map((p) => p.model)}
                        busy={state.saving}
                        onDone={async ([pick]) => {
                          if (!pick) return;
                          if (await change(kind, [...list, { provider: addFrom, ...pick }], `Added ${pick.name}`)) stopAdding();
                        }}
                        onCancel={stopAdding}
                      />
                    ) : (
                      <button type="button" onClick={stopAdding} className="soft">Cancel</button>
                    )}
                  </div>
                )}
              </div>
            );
          })}

          {error && <p className="text-sm font-semibold text-danger" role="alert">{error}</p>}
          <Dropped lines={dropped} />
        </>
      )}
    </section>
  );
}

/** The saved keys whose models are picked here. */
export function isChatKey(k: AiKeyStatus): k is AiKeyStatus & { provider: ModelProvider } {
  return isModelProvider(k.provider);
}
