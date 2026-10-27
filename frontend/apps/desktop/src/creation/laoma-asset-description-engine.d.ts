import type {OriginalAssetDefinition,OriginalAssetProject,OriginalAssetStyle,OriginalAssetPrompt} from "./laoma-asset-extraction-engine.js";
export type OriginalDescriptionKind="characters"|"scenes"|"props";
export function buildAssetDescriptionPrompt(project:OriginalAssetProject,kind:OriginalDescriptionKind,asset:Pick<OriginalAssetDefinition,"name"|"description">):OriginalAssetPrompt;
export function parseAssetDescriptionValue(value:unknown,kind:OriginalDescriptionKind,name:string):string;
export function parseModelJson(raw:string):unknown;
export function assetDescriptionWarnings(value:unknown,style:OriginalAssetStyle):string[];
