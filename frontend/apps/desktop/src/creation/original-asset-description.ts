import {buildAssetDescriptionPrompt,parseAssetDescriptionValue,parseModelJson,assetDescriptionWarnings,type OriginalDescriptionKind} from "./laoma-asset-description-engine.js";
import type {OriginalAssetDefinition,OriginalAssetProject,OriginalAssetStyle} from "./laoma-asset-extraction-engine.js";
export type {OriginalDescriptionKind} from "./laoma-asset-description-engine.js";
export interface OriginalDescriptionTarget {id:string;kind:OriginalDescriptionKind;name:string;description:string}
export interface OriginalAssetDescriptionRequest {
  version:1;mode:"original-asset-description-v1";system:string;content:string;maxOutputTokens:8192;
  outputContract:{kind:"asset-description";assetKind:OriginalDescriptionKind;assetName:string;visualStyle:OriginalAssetStyle};
}
export interface OriginalDescriptionPreview {description:string;original:string;name:string}
/** rC makes one er() call. cc defaults to 8192 in both desktop recovery and browser transport.
 * The mode is local frozen-request metadata, never a replacement for the original $E message.
 */
export function buildOriginalAssetDescriptionRequest(project:OriginalAssetProject,kind:OriginalDescriptionKind,asset:Pick<OriginalAssetDefinition,"name"|"description">):OriginalAssetDescriptionRequest {
  return{version:1,mode:"original-asset-description-v1",...buildAssetDescriptionPrompt(project,kind,asset),maxOutputTokens:8192,
    outputContract:{kind:"asset-description",assetKind:kind,assetName:asset.name,visualStyle:{...project.visualStyle}}};
}
/** Exact rC result order: ct -> jE -> pl. No auto correction, model retry, or image request. */
export function decodeOriginalAssetDescriptionResponse(project:OriginalAssetProject,target:OriginalDescriptionTarget,raw:string):OriginalDescriptionPreview {
  const value=parseModelJson(raw),description=parseAssetDescriptionValue(value,target.kind,target.name),warnings=assetDescriptionWarnings(value,project.visualStyle);
  if(warnings.length)throw Error(warnings[0]);
  return{description,original:target.description,name:target.name};
}
