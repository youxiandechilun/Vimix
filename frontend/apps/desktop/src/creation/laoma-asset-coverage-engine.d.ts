import type {OriginalAssetProject,OriginalAssetStyle,OriginalAssetPrompt} from "./laoma-asset-extraction-engine.js";
export type OriginalCoverageKind="characters"|"scenes"|"props";
export interface OriginalCoverageChange {kind:OriginalCoverageKind;name:string;description:string;sourceQuote:string}
export interface OriginalCoverageRow {sourceId:number;assets:{kind:OriginalCoverageKind;name:string}[]}
export interface OriginalPropCheck {name:string;uses:{sourceId:number;state:string}[];fitsAllUses:boolean;changeNames:string[]}
export interface OriginalAssetCoveragePatch {additions:OriginalCoverageChange[];corrections:OriginalCoverageChange[];coverage:OriginalCoverageRow[];propChecks:OriginalPropCheck[]}
export type OriginalCoveragePreview=Record<OriginalCoverageKind,{name:string;description:string}[]>;
export function buildAssetCoveragePrompt(source:OriginalAssetProject,candidate:OriginalAssetProject):OriginalAssetPrompt;
export function parseAssetCoveragePatch(raw:string,source:OriginalAssetProject,candidate:OriginalAssetProject):OriginalAssetCoveragePatch;
export function previewAssetCoverage(source:OriginalAssetProject,patch:OriginalAssetCoveragePatch):OriginalCoveragePreview;
export function applyAssetCoveragePatch<T extends OriginalAssetProject>(current:T,source:OriginalAssetProject,patch:OriginalAssetCoveragePatch,idFactory?:()=>string):{project:T;skipped:string[]};
export function assetDescriptionWarnings(assets:OriginalCoveragePreview,style:OriginalAssetStyle):string[];
export function assetStyleWarnings(assets:OriginalCoveragePreview,style:OriginalAssetStyle):string[];
