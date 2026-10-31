import { parseScreenplay } from "./algorithms";
import type { CreationAsset } from "./types";
import type { StudioDocument } from "./studio-document";

const normalized = (value: string) => value.normalize("NFKC").replace(/\s+/gu, "").toLowerCase();
const key = (asset: Pick<CreationAsset, "kind" | "name">) => asset.kind + ":" + normalized(asset.name);
type Scope = Pick<StudioDocument, "script" | "assets" | "assetScope">;

function currentAssets(document: Scope, assets: CreationAsset[], sourceAssets?: CreationAsset[]) {
  const parsed = parseScreenplay(document.script);
  const names = new Set(parsed.assets.map(key)), script = normalized(document.script);
  const verified = new Set(document.assetScope?.script === document.script ? document.assetScope.ids : []);
  const grounded = (asset: CreationAsset) => names.has(key(asset))
    || !!normalized(asset.name) && script.includes(normalized(asset.name))
    || verified.has(asset.id);
  const previous = new Set((sourceAssets ?? assets).map(key));
  const kept = assets.filter(asset => grounded(asset) || !!sourceAssets && !previous.has(key(asset)));

  // Keep the primary identity when a current-script costume variant depends on it.
  const byId = new Map(assets.map(asset => [asset.id, asset])), ids = new Set(kept.map(asset => asset.id));
  for (let index = 0; index < kept.length; index++) {
    const identityId = kept[index]!.identityId;
    const parent = identityId ? byId.get(identityId) : undefined;
    if (parent && !ids.has(parent.id)) { kept.push(parent); ids.add(parent.id); }
  }
  const seen = new Set(kept.map(key));
  for (const asset of parsed.assets) if (!seen.has(key(asset))) { kept.push(asset); seen.add(key(asset)); }
  if (kept.length > 300) throw Error("素材超过300项，请分项目管理");
  return {
    assets: kept, beats: parsed.beats, warnings: parsed.warnings,
    assetScope: { script: document.script, ids: kept.map(asset => asset.id) },
    removed: assets.filter(asset => !ids.has(asset.id)).map(asset => asset.id),
  };
}

/** Next follows the current script; matching names keep their authored fields and images. */
export function reconcileScriptAssets(document: Scope) { return currentAssets(document, document.assets); }

/** Keep new recognized definitions, removing unrelated entries inherited from the frozen request. */
export function reconcileRecognizedAssets(document: Scope, assets: CreationAsset[], sourceAssets: CreationAsset[]) {
  return currentAssets(document, assets, sourceAssets);
}
