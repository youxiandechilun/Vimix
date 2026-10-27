export interface OriginalAssetStyle { presetId:string;customPrompt?:string }
export interface OriginalAssetDefinition {
  id:string;name:string;description:string;voiceDescription?:string;identityId?:string;identityLocked?:boolean;
  lookStage?:string;lookEvidence?:string;imageUrl?:string;referenceImages?:string[];layoutStyle?:string;imagePrompt?:string;
}
export interface OriginalAssetProject {
  id:string;scriptText:string;visualStyle:OriginalAssetStyle;
  characters:OriginalAssetDefinition[];scenes:OriginalAssetDefinition[];props:OriginalAssetDefinition[];
  storyboards?:Record<string,unknown>[];
  [field:string]:unknown;
}
export interface OriginalExtractedDefinition { name:string;description:string;voiceDescription?:string;identityName?:string;lookStage?:string;lookEvidence?:string }
export interface OriginalExtractedAssets { characters:OriginalExtractedDefinition[];scenes:OriginalExtractedDefinition[];props:OriginalExtractedDefinition[] }
export interface OriginalPendingLook { item:OriginalExtractedDefinition;reason:string }
export interface OriginalAssetPrompt { system:string;content:string }
export function buildGeneralAssetPrompt(project:OriginalAssetProject):OriginalAssetPrompt;
export function buildFastAssetPrompt(project:OriginalAssetProject):OriginalAssetPrompt;
export function parseAssetResponse(raw:string):OriginalExtractedAssets;
export function normalizeExtractedAssets(project:OriginalAssetProject,assets:OriginalExtractedAssets):{assets:OriginalExtractedAssets;pendingLooks:OriginalPendingLook[]};
export function mergeExtractedAssets<T extends OriginalAssetProject>(project:T,assets:OriginalExtractedAssets,idFactory?:()=>string):{project:T;error?:string};
export function validateOriginalAssetStyle(value:unknown):OriginalAssetStyle|null;
export function assetDescriptionWarnings(assets:OriginalExtractedAssets,style:OriginalAssetStyle):string[];
export function assetStyleWarnings(assets:OriginalExtractedAssets,style:OriginalAssetStyle):string[];
export function missingVisualCastWarnings(project:OriginalAssetProject,assets:OriginalExtractedAssets):string[];
export function isOriginalAssetFastModel(modelKey:unknown):boolean;
export function originalAssetOutputTokens(modelKey:string|undefined,mode:string):number;
