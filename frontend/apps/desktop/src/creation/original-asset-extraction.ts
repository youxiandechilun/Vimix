import { buildGeneralAssetPrompt,buildFastAssetPrompt,parseAssetResponse,normalizeExtractedAssets,mergeExtractedAssets,
  validateOriginalAssetStyle,assetDescriptionWarnings,assetStyleWarnings,missingVisualCastWarnings,isOriginalAssetFastModel,originalAssetOutputTokens,
  type OriginalAssetProject,type OriginalExtractedAssets,type OriginalPendingLook } from "./laoma-asset-extraction-engine.js";
export type { OriginalAssetProject,OriginalAssetDefinition,OriginalAssetStyle,OriginalExtractedDefinition,OriginalExtractedAssets,OriginalPendingLook } from "./laoma-asset-extraction-engine.js";
export interface OriginalAssetRequest {
  version:1;mode:"asset-extraction-fast"|"asset-extraction-single";modelKey:string;system:string;content:string;maxOutputTokens:number;
}
export interface OriginalAssetResponse<T extends OriginalAssetProject=OriginalAssetProject> {
  project:T;assets:OriginalExtractedAssets;pendingLooks:OriginalPendingLook[];warnings:string[];
}
function style(project:OriginalAssetProject){const value=validateOriginalAssetStyle(project.visualStyle);if(!value)throw Error("请先选择画面风格，再分析剧本");return value;}

/** Original uv: nu(model) ? pp(project) : gp(project). No task is created here.
 * mode is a gateway contract alongside the real prompt, never a substitute system command.
 */
export function buildOriginalAssetRequest(project:OriginalAssetProject,modelKey=""):OriginalAssetRequest {
  if(!project.scriptText.trim())throw Error("请先输入剧本");style(project);
  const fast=isOriginalAssetFastModel(modelKey),mode=fast?"asset-extraction-fast":"asset-extraction-single";
  const prompt=fast?buildFastAssetPrompt(project):buildGeneralAssetPrompt(project);
  return {version:1,mode,modelKey,...prompt,maxOutputTokens:originalAssetOutputTokens(modelKey,mode)};
}

/** Original uv local receive path: mC(project,S1(raw)) -> su(project,assets),
 * followed by description/style/missing-cast diagnostics. It does not invoke
 * a missing-assets task, retry, image generation, or mutate the caller's project.
 */
export function decodeOriginalAssetResponse<T extends OriginalAssetProject>(project:T,raw:string,options:{idFactory?:()=>string;mergeProject?:T}={}):OriginalAssetResponse<T> {
  const visualStyle=style(project),normalized=normalizeExtractedAssets(project,parseAssetResponse(raw)),assets=normalized.assets;
  if(!assets.characters.length&&!assets.scenes.length&&!assets.props.length){
    const pending=normalized.pendingLooks.map(({item,reason})=>`“${item.name}”：${reason}`).join("；");
    throw Error(`识别结果已保留，${pending||"没有可应用的素材"}；再次点击仅恢复原结果，不会重复调用模型。`);
  }
  if(options.mergeProject){
    let dryId=0;const dry=mergeExtractedAssets(project,assets,()=>`discarded-extraction-${++dryId}`);
    if(dry.error)throw Error(`${dry.error}；未自动重试，原素材保留`);
  }
  // uv freezes the normalization source, then su merges into the latest project.
  // Project/script/style freshness belongs to the caller before this local step.
  const merged=mergeExtractedAssets(options.mergeProject??project,assets,options.idFactory);
  if(merged.error)throw Error(`${merged.error}；未自动重试，原素材保留`);
  const warnings=[...assetStyleWarnings(assets,visualStyle),...assetDescriptionWarnings(assets,visualStyle),...missingVisualCastWarnings(project,assets)];
  return {project:merged.project,assets,pendingLooks:normalized.pendingLooks,warnings};
}
