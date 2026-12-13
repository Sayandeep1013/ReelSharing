// Checks models an app picked against the key's own list before they are saved
// (docs/model-picking.md). Name and price always come from the list, never from the app,
// so a monthly limit can't be dodged by sending a price of 0.
import { type CatalogModel, CatalogError } from "./catalog.ts";
import { FREE_PROVIDERS, GROUPS, type Pick, type Provider, PROVIDER_NAMES } from "./models.ts";
import { cleanModels, cleanSaving, type SavePick, type Saving, type Settings } from "./settings.ts";

export type Lister = (provider: Provider) => Promise<CatalogModel[]>;
type Keys = Record<string, { status: string }>;

/** Why a model can't answer chat for this group, or null. */
export function chatProblem(groupId: string, m: CatalogModel): string | null {
  const group = GROUPS.find((g) => g.id === groupId)!;
  if (!m.chat) return "can't use the tools the chat needs";
  if (group.id === "openrouter_free" && !m.free) return "isn't free: pick it under OpenRouter instead";
  if (group.id === "openrouter" && m.free) return "is free: pick it under OpenRouter (free models) instead";
  if (group.paid && !m.price) return m.why ?? "has no listed price";
  return null;
}

/** Why a model can't do this part of saving a reel, or null. */
export function saveProblem(kind: keyof Saving, provider: Provider, m: CatalogModel): string | null {
  if (kind === "text" && !m.text) return "can't read a whole reel at once";
  if (kind === "vision" && !m.vision) return "can't look at images";
  if (!m.free && !FREE_PROVIDERS.includes(provider) && !m.price) return m.why ?? "has no listed price";
  return null;
}

function usable(keys: Keys, provider: Provider): boolean {
  return !!keys[provider] && keys[provider].status !== "invalid";
}

/**
 * The picks to store: unchanged ones as they were, new ones from the key's list.
 * Parts the app didn't send are kept as stored, so an older app can't wipe them.
 */
export async function resolvePicks(sent: unknown, stored: Settings, keys: Keys, list: Lister):
  Promise<{ models: Settings["models"]; saving: Saving; dropped: string[] }> {
  const body = (sent && typeof sent === "object" ? sent : {}) as Record<string, unknown>;
  const dropped: string[] = [];
  const lists = new Map<Provider, Promise<CatalogModel[]>>();
  const lookup = async (provider: Provider, model: string): Promise<CatalogModel | string> => {
    if (!usable(keys, provider)) return `needs a working ${PROVIDER_NAMES[provider]} key`;
    if (!lists.has(provider)) lists.set(provider, list(provider));
    try {
      return (await lists.get(provider)!).find((m) => m.id === model) ?? `isn't on your ${PROVIDER_NAMES[provider]} key`;
    } catch (e) {
      return e instanceof CatalogError ? e.message : `couldn't be checked with ${PROVIDER_NAMES[provider]}`;
    }
  };
  const keep = (m: CatalogModel): Pick => ({ model: m.id, name: m.name, ...(!m.free && m.price ? { price: m.price } : {}) });

  let models = stored.models;
  if ("models" in body) {
    models = {};
    for (const [groupId, picks] of Object.entries(cleanModels(body.models))) {
      const provider = GROUPS.find((g) => g.id === groupId)!.provider;
      const out: Pick[] = [];
      for (const pick of picks) {
        const before = stored.models[groupId]?.find((p) => p.model === pick.model);
        if (before) {
          out.push(before);
          continue;
        }
        const found = await lookup(provider, pick.model);
        const problem = typeof found === "string" ? found : chatProblem(groupId, found);
        if (problem) dropped.push(`${typeof found === "string" ? pick.model : found.name} ${problem}.`);
        else out.push(keep(found as CatalogModel));
      }
      if (out.length) models[groupId] = out;
    }
  }

  let saving = stored.saving;
  if ("saving" in body) {
    const sentSaving = cleanSaving(body.saving);
    const sentParts = (body.saving && typeof body.saving === "object" ? body.saving : {}) as Record<string, unknown>;
    saving = { ...stored.saving };
    for (const kind of ["text", "vision"] as const) {
      if (!(kind in sentParts)) continue;
      const out: SavePick[] = [];
      for (const pick of sentSaving[kind]) {
        const before = stored.saving[kind].find((p) => p.provider === pick.provider && p.model === pick.model);
        if (before) {
          out.push(before);
          continue;
        }
        const found = await lookup(pick.provider, pick.model);
        const problem = typeof found === "string" ? found : saveProblem(kind, pick.provider, found);
        if (problem) dropped.push(`${typeof found === "string" ? pick.model : found.name} ${problem}.`);
        else out.push({ provider: pick.provider, ...keep(found as CatalogModel) });
      }
      saving[kind] = out;
    }
  }
  return { models, saving, dropped };
}
