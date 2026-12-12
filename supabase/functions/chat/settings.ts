// The user's chat settings: order, what's off, monthly limits, and a model per purpose.
import { BETTER, GROUPS } from "./models.ts";

export const PURPOSES = ["everyday", "big", "actions", "general"] as const;
export type Purpose = (typeof PURPOSES)[number];

export interface Settings {
  order: string[]; // group ids, first tried first
  off: string[]; // group ids the user turned off
  limits: Record<string, number>; // provider -> dollars a month. No limit set: a paid key is never used.
  purposes: Partial<Record<Purpose, string>>; // purpose -> group id, or "anthropic_better"
  only_chosen: boolean; // don't fall back to another model
}

export const MAX_LIMIT = 100;
const IDS = GROUPS.map((g) => g.id);
const PAID = [...new Set(GROUPS.filter((g) => g.paid).map((g) => g.provider as string))];

/** Anything stored or sent becomes valid settings; unknown parts are dropped. */
export function cleanSettings(raw: unknown): Settings {
  const value = (raw && typeof raw === "object" ? raw : {}) as Record<string, unknown>;
  const list = (v: unknown) => (Array.isArray(v) ? [...new Set(v.filter((x): x is string => IDS.includes(x as string)))] : []);
  const order = list(value.order);
  const limits: Record<string, number> = {};
  for (const [name, amount] of Object.entries((value.limits ?? {}) as Record<string, unknown>)) {
    if (PAID.includes(name) && typeof amount === "number" && Number.isFinite(amount) && amount > 0) {
      limits[name] = Math.min(MAX_LIMIT, Math.round(amount * 100) / 100);
    }
  }
  const purposes: Settings["purposes"] = {};
  for (const purpose of PURPOSES) {
    const choice = ((value.purposes ?? {}) as Record<string, unknown>)[purpose];
    if (typeof choice === "string" && (IDS.includes(choice) || choice === BETTER.id)) purposes[purpose] = choice;
  }
  return {
    order: [...order, ...IDS.filter((id) => !order.includes(id))],
    off: list(value.off),
    limits,
    purposes,
    only_chosen: value.only_chosen === true,
  };
}
