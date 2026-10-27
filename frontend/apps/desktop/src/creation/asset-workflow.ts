import { assetGenerationOrder } from "./algorithms";
import type { CreationAsset, CreationAssetKind } from "./types";

export const assetIsLocked = (asset: CreationAsset): boolean => asset.identityLocked === true;
export const hasAssetImage = (asset: CreationAsset): boolean => Number.isSafeInteger(asset.assetId) && asset.assetId! > 0
  && typeof asset.imageUrl === "string" && !!asset.imageUrl.trim();

/** Authored setting inputs, including uploaded files; generated results are updated explicitly after adoption. */
export function assetWorkflowSignature(asset: CreationAsset): string {
  return JSON.stringify({ id: asset.id, kind: asset.kind, name: asset.name, description: asset.description,
    identityId: asset.identityId ?? null, lookStage: asset.lookStage ?? null, lookEvidence: asset.lookEvidence ?? null,
    voiceDescription: asset.voiceDescription ?? null, identityLocked: asset.identityLocked === true,
    assetId: asset.assetId ?? null, imageUrl: asset.imageUrl ?? null,
    imageSource: asset.imageSource ?? null,
    layoutStyle: asset.layoutStyle ?? null, imageAspectRatio: asset.imageAspectRatio ?? null, imagePrompt: asset.imagePrompt ?? null,
    referenceAssetIds: asset.referenceAssetIds ?? [], referenceImages: asset.referenceImages ?? [] });
}

/** Missing parents are included so a new look never runs before its real identity image exists. */
export function missingAssetGenerationOrder(assets: CreationAsset[], selectedIds?: string[]): CreationAsset[] {
  const ordered = assetGenerationOrder(assets), byId = new Map(assets.map(asset => [asset.id, asset]));
  const selected = selectedIds ?? assets.filter(asset => !hasAssetImage(asset)).map(asset => asset.id);
  if (new Set(selected).size !== selected.length) throw Error("设定选择重复，请重新选择");
  const requested = new Set<string>();
  const include = (id: string) => {
    if (requested.has(id)) return;
    const asset = byId.get(id); if (!asset) throw Error("部分设定已不存在，请重新选择");
    if (hasAssetImage(asset)) return;
    if (assetIsLocked(asset)) throw Error(`“${asset.name}”已固定但缺少可用设定图，请先解锁并核实图片`);
    if (!asset.name.trim()) throw Error("请先填写设定名称");
    requested.add(id);
    if (asset.identityId) include(asset.identityId);
  };
  selected.forEach(include);
  return ordered.filter(asset => requested.has(asset.id));
}

/** Each wave uses one media kind, and every image dependency belongs to an earlier wave. */
export function assetGenerationWaves(assets: CreationAsset[], selectedIds?: string[]): CreationAsset[][] {
  const pending = missingAssetGenerationOrder(assets, selectedIds), waiting = new Map(pending.map(asset => [asset.id, asset]));
  const done = new Set(assets.filter(hasAssetImage).map(asset => asset.id)), waves: CreationAsset[][] = [];
  while (waiting.size) {
    let progressed = false;
    for (const kind of ["character", "scene", "prop"] as CreationAssetKind[]) {
      const wave = [...waiting.values()].filter(asset => asset.kind === kind && (!asset.identityId || done.has(asset.identityId)));
      if (!wave.length) continue;
      waves.push(wave);
      wave.forEach(asset => { waiting.delete(asset.id); done.add(asset.id); });
      progressed = true;
    }
    if (!progressed) throw Error("人物造型依赖无法执行，请先核实主身份");
  }
  return waves;
}
