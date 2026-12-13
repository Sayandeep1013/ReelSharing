// The user's chat settings: order, what's off, monthly limits, a model per purpose, and the
// models they picked from their keys for chat and for saving reels (docs/model-picking.md).
import { BETTER, GROUPS, type Pick, type Provider, PROVIDERS } from "./models.ts";

export const PURPOSES = ["everyday", "big", "actions", "general"] as const;
export type Purpose = (typeof PURPOSES)[number];

/** A model that saves reels: which key, and which model on it. */
export interface SavePick extends Pick {
  provider: Provider;
}

export interface Saving {
  text: SavePick[]; // writes summaries, facts and shelves, first tried first
  vision: SavePick[]; // reads video frames
}

export interface Settings {
  order: string[]; // group ids, first tried first
  off: string[]; // group ids the user turned off
  limits: Record<string, number>; // provider -> dollars a month. No limit set: a paid key is never used.
  purposes: Partial<Record<Purpose, string>>; // purpose -> group id, or "anthropic_better"
  only_chosen: boolean; // don't fall back to another model
  models: Record<string, Pick[]>; // group id -> the models picked for it, first tried first
  saving: Saving;
}

export const MAX_LIMIT = 100;
export const MAX_PICKS = 3; // per chat group
export const MAX_SAVE_PICKS = 5; // per saving list
const IDS = GROUPS.map((g) => g.id);
const PAID = [...new Set(GROUPS.filter((g) => g.paid).map((g) => g.provider as string))];

type Raw = Record<string, unknown>;
const object = (v: unknown): Raw => (v && typeof v === "object" && !Array.isArray(v) ? v as Raw : {});

/** A stored pick, or null. Only the shape is checked here: picks sent by an app go through picks.ts first. */
export function cleanPick(raw: unknown): Pick | null {
  const v = object(raw);
  const model = typeof v.model === "string" ? v.model.trim() : "";
  if (!model || model.length > 200) return null;
  const name = typeof v.name === "string" && v.name.trim() ? v.name.trim().slice(0, 80) : model;
  const p = object(v.price);
  const price = [p.in, p.out].every((n) => typeof n === "number" && Number.isFinite(n) && n >= 0)
    ? { in: p.in as number, out: p.out as number } : undefined;
  return { model, name, ...(price ? { price } : {}) };
}

function cleanSavePicks(raw: unknown): SavePick[] {
  const out: SavePick[] = [];
  for (const item of Array.isArray(raw) ? raw : []) {
    const provider = object(item).provider as Provider;
    const pick = PROVIDERS.includes(provider) ? cleanPick(item) : null;
    if (pick && !out.some((o) => o.provider === provider && o.model === pick.model)) out.push({ provider, ...pick });
  }
  return out.slice(0, MAX_SAVE_PICKS);
}

export function cleanModels(raw: unknown): Record<string, Pick[]> {
  const models: Record<string, Pick[]> = {};
  for (const [id, list] of Object.entries(object(raw))) {
    if (!IDS.includes(id) || !Array.isArray(list)) continue;
    const picks: Pick[] = [];
    for (const item of list) {
      const pick = cleanPick(item);
      if (pick && !picks.some((p) => p.model === pick.model)) picks.push(pick);
    }
    if (picks.length) models[id] = picks.slice(0, MAX_PICKS);
  }
  return models;
}

export function cleanSaving(raw: unknown): Saving {
  const v = object(raw);
  return { text: cleanSavePicks(v.text), vision: cleanSavePicks(v.vision) };
}

/** Anything stored or sent becomes valid settings; unknown parts are dropped. */
export function cleanSettings(raw: unknown): Settings {
  const value = object(raw);
  const list = (v: unknown) => (Array.isArray(v) ? [...new Set(v.filter((x): x is string => IDS.includes(x as string)))] : []);
  const order = list(value.order);
  const limits: Record<string, number> = {};
  for (const [name, amount] of Object.entries(object(value.limits))) {
    if (PAID.includes(name) && typeof amount === "number" && Number.isFinite(amount) && amount > 0) {
      limits[name] = Math.min(MAX_LIMIT, Math.round(amount * 100) / 100);
    }
  }
  const purposes: Settings["purposes"] = {};
  for (const purpose of PURPOSES) {
    const choice = object(value.purposes)[purpose];
    if (typeof choice === "string" && (IDS.includes(choice) || choice === BETTER.id)) purposes[purpose] = choice;
  }
  return {
    order: [...order, ...IDS.filter((id) => !order.includes(id))],
    off: list(value.off),
    limits,
    purposes,
    only_chosen: value.only_chosen === true,
    models: cleanModels(value.models),
    saving: cleanSaving(value.saving),
  };
}
