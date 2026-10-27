import {buildAssetCoveragePrompt,parseAssetCoveragePatch,previewAssetCoverage,applyAssetCoveragePatch,assetStyleWarnings,assetDescriptionWarnings,
  type OriginalAssetCoveragePatch,type OriginalCoveragePreview} from "./laoma-asset-coverage-engine.js";
import type {OriginalAssetProject,OriginalAssetStyle} from "./laoma-asset-extraction-engine.js";
export type {OriginalAssetCoveragePatch,OriginalCoverageChange,OriginalCoverageRow,OriginalPropCheck,OriginalCoverageKind,OriginalCoveragePreview} from "./laoma-asset-coverage-engine.js";
export interface OriginalAssetCoverageRequest {
  version:1;system:string;content:string;maxOutputTokens:8192;
  outputContract:{kind:"asset-coverage";visualStyle:OriginalAssetStyle};
}
export interface OriginalAssetCoverageResponse<T extends OriginalAssetProject=OriginalAssetProject> {
  patch:OriginalAssetCoveragePatch;preview:OriginalCoveragePreview;project:T;skipped:string[];
}

/** Original uv.A issues one er() request with this real system/content and outputContract.
 * Network recovery and billing mode are a separate transport contract, not a prompt sentinel.
 */
export function buildOriginalAssetCoverageRequest(source:OriginalAssetProject,candidate:OriginalAssetProject=source):OriginalAssetCoverageRequest {
  return{version:1,...buildAssetCoveragePrompt(source,candidate),maxOutputTokens:8192,outputContract:{kind:"asset-coverage",visualStyle:{...source.visualStyle}}};
}

/** Original zE -> LE -> gl/pl guard -> BE(current, source, patch).
 * No model retry, identity inference, source rewrite, or image generation is performed here.
 */
export function decodeOriginalAssetCoverageResponse<T extends OriginalAssetProject>(source:T,raw:string,options:{candidate?:OriginalAssetProject;mergeProject?:T;idFactory?:()=>string}={}):OriginalAssetCoverageResponse<T> {
  const patch=parseAssetCoveragePatch(raw,source,options.candidate??source),preview=previewAssetCoverage(source,patch);
  const warnings=[...assetStyleWarnings(preview,source.visualStyle),...assetDescriptionWarnings(preview,source.visualStyle)];
  if(warnings.length)throw Error(warnings[0]);
  const result=applyAssetCoveragePatch(options.mergeProject??source,source,patch,options.idFactory);
  return{patch,preview,project:result.project,skipped:result.skipped};
}
