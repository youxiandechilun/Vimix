import { assetGenerationOrder } from "./algorithms";
import type { CreationAsset, CreationAssetKind } from "./types";

export const assetIsLocked = (asset: CreationAsset): boolean => asset.identityLocked === true;
export const hasAssetImage = (asset: CreationAsset): boolean => Number.isSafeInteger(asset.assetId) && asset.assetId! > 0
  && typeof asset.imageUrl === "string" && !!asset.imageUrl.trim();

export const hasFinishedAssetImage = (asset: CreationAsset): boolean => hasAssetImage(asset)
  && (asset.imageSource !== undefined || asset.identityLocked === true);

export function isUnnamedAssetDraft(asset: CreationAsset): boolean {
  const name = asset.name.normalize("NFKC").trim();
  return !name || /^未命名(?:人物|角色|场景|道具|物品)(?:\s*[-#]?\s*\d+|\s*\(\d+\))?$/u.test(name);
}

export function assetImageInputIssue(asset: CreationAsset): string | undefined {
  if (isUnnamedAssetDraft(asset)) return "请先填写正式设定名称";
  if (!asset.description.trim() && !asset.imagePrompt?.trim()) return `请先为“${asset.name}”填写设定描述或图片提示词`;
}

export function missingAssetImages(assets: CreationAsset[]): CreationAsset[] {
  return assets.filter(asset => !isUnnamedAssetDraft(asset) && !hasFinishedAssetImage(asset));
}

/** Authored setting inputs, including uploaded files; generated results are updated explicitly after adoption. */
export function assetWorkflowSignature(asset: CreationAsset): string {
  const bound=(id:number|undefined)=>Number.isSafeInteger(id)&&id!>0;
  return JSON.stringify({ id: asset.id, kind: asset.kind, name: asset.name, description: asset.description,
    identityId: asset.identityId ?? null, lookStage: asset.lookStage ?? null, lookEvidence: asset.lookEvidence ?? null,
    voiceDescription: asset.voiceDescription ?? null, identityLocked: asset.identityLocked === true,
    assetId: asset.assetId ?? null, imageUrl: bound(asset.assetId) ? null : asset.imageUrl ?? null,
    imageSource: asset.imageSource ?? null, mainReferenceAssetId: asset.mainReferenceAssetId ?? null, mainReferenceImageUrl: bound(asset.mainReferenceAssetId) ? null : asset.mainReferenceImageUrl ?? null,
    layoutStyle: asset.layoutStyle ?? null, imageAspectRatio: asset.imageAspectRatio ?? null, imagePrompt: asset.imagePrompt ?? null,
    referenceAssetIds: asset.referenceAssetIds ?? [], referenceImages: (asset.referenceImages ?? []).map((url,index)=>bound(asset.referenceAssetIds?.[index])?null:url) });
}

/** Older journals included expiring URLs. Compare their same stable bindings without changing saved requests. */
export function assetWorkflowSignatureMatches(asset:CreationAsset,saved:string):boolean {
  const current=assetWorkflowSignature(asset);if(current===saved)return true;
  try { const previous=JSON.parse(saved) as CreationAsset;
    return !!previous&&typeof previous==="object"&&assetWorkflowSignature(previous)===current;
  } catch {return false;}
}

/** A saved generated image can finish an older queue without changing its
 * authored inputs. Keep this separate from execution's full input guard. */
export function assetWorkflowGeneratedResultMatches(asset:CreationAsset,saved:string):boolean {
  if(!hasFinishedAssetImage(asset)||asset.imageSource!=="GENERATED"
    ||asset.imageCandidateId!==undefined&&(!Number.isSafeInteger(asset.imageCandidateId)||asset.imageCandidateId<1))return false;
  try{
    const before=JSON.parse(saved) as CreationAsset;
    if(!before||typeof before!=="object"||Array.isArray(before))return false;
    if(before.imageSource==="UPLOAD"||before.imageSource==="LIBRARY")return false;
    // A previous generated image is not delivery of a failed replacement request.
    if(before.imageSource==="GENERATED"&&before.assetId===asset.assetId)return false;
    const current={...asset,assetId:before.assetId,imageUrl:before.imageUrl,imageSource:before.imageSource,identityLocked:before.identityLocked};
    // Adoption promotes an untyped legacy input to its explicit main reference.
    if(!before.imageSource&&hasAssetImage(before)&&!before.mainReferenceAssetId
      &&asset.mainReferenceAssetId===before.assetId){
      current.mainReferenceAssetId=before.mainReferenceAssetId;current.mainReferenceImageUrl=before.mainReferenceImageUrl;
    }
    return assetWorkflowSignatureMatches(current,saved);
  }catch{return false;}
}

/** Missing parents are included so a new look never runs before its real identity image exists. */
export function missingAssetGenerationOrder(assets: CreationAsset[], selectedIds?: string[]): CreationAsset[] {
  const ordered = assetGenerationOrder(assets), byId = new Map(assets.map(asset => [asset.id, asset]));
  const selected = selectedIds ?? missingAssetImages(assets).map(asset => asset.id);
  if (new Set(selected).size !== selected.length) throw Error("设定选择重复，请重新选择");
  const requested = new Set<string>();
  const include = (id: string) => {
    if (requested.has(id)) return;
    const asset = byId.get(id); if (!asset) throw Error("部分设定已不存在，请重新选择");
    if (hasFinishedAssetImage(asset)) return;
    if (assetIsLocked(asset)) throw Error(`“${asset.name}”已固定但缺少可用设定图，请先解锁并核实图片`);
    const issue = assetImageInputIssue(asset);
    if (issue) throw Error(issue);
    requested.add(id);
    if (asset.identityId) {
      const parent = byId.get(asset.identityId);
      if (parent && isUnnamedAssetDraft(parent)) throw Error(`请先填写“${asset.name}”关联的主角色名称`);
      if (!parent || !hasAssetImage(parent)) include(asset.identityId);
    }
  };
  selected.forEach(include);
  return ordered.filter(asset => requested.has(asset.id));
}

/** Each wave uses one media kind, and every image dependency belongs to an earlier wave. */
export function assetGenerationWaves(assets: CreationAsset[], selectedIds?: string[]): CreationAsset[][] {
  const pending = missingAssetGenerationOrder(assets, selectedIds), waiting = new Map(pending.map(asset => [asset.id, asset]));
  const done = new Set(assets.filter(hasFinishedAssetImage).map(asset => asset.id)), waves: CreationAsset[][] = [];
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
