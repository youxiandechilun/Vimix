import type { LaomaAssetInput,LaomaPersistedShot,LaomaRawShot,LaomaSourcePlan } from "./laoma-kernel.js";
export interface CalibrationProject {
  id:string;scriptText:string;visualStyle?:unknown;characters:LaomaAssetInput[];scenes:LaomaAssetInput[];props:LaomaAssetInput[];
  storyboards:LaomaPersistedShot[];[field:string]:unknown;
}
export interface CalibrationDiagnostics { issues:string[];confirmedPreparations:{shot:number;segment:number;action:string}[] }
export interface CalibrationQuestion {id:number;shot:number;question:string}
export interface CalibrationChange {
  shot:number;reason:string;sourceQuotes:string[];sceneName?:string;characters?:string[];props?:string[];
  states?:{segment:number;start?:string;end?:string}[];
}
export interface CalibrationReview {id:number;shot:number;status:"verified"|"corrected"|"unresolved";reason:string;sourceQuotes:string[]}
export interface CalibrationReceipt {content:string;validationError?:string}
export interface CalibrationContext {source:string;sourceLines:{id:number;text:string}[];diagnostics:CalibrationDiagnostics;
  reviewQuestions:CalibrationQuestion[];assets:Record<string,{name:string;description:string}[]>;shots:Record<string,unknown>[]}
export interface CalibrationPrompt {system:string;content:string;context:CalibrationContext}
export interface CalibrationPatchResult {shots:LaomaPersistedShot[];changes:CalibrationChange[];mediaAffected:number[]}
export interface CalibrationResult extends CalibrationPatchResult {attempts:CalibrationReceipt[];reviews:CalibrationReview[];unresolved:CalibrationReview[]}
export interface CalibrationIssue {severity:string;message:string;code?:string;names?:string[]}
export function buildCalibrationPrompt(project:CalibrationProject,shots:LaomaPersistedShot[],diagnostics:CalibrationDiagnostics):CalibrationPrompt;
export function parseCalibrationPatch(raw:string,project:CalibrationProject,shots:LaomaPersistedShot[]):CalibrationPatchResult;
export function parseCalibrationReviews(raw:string,project:CalibrationProject,questions:CalibrationQuestion[],changes:CalibrationChange[]):CalibrationReview[];
export function calibrationRepairTargets(project:CalibrationProject,shots:LaomaPersistedShot[]):Record<string,unknown>[];
export function runCalibration(input:{project:CalibrationProject;shots:LaomaPersistedShot[];modelId:string;diagnostics:CalibrationDiagnostics;signal:AbortSignal;
  onProgress?:(message:string)=>void;onReceipt?:(receipts:CalibrationReceipt[])=>void;validate:(shots:LaomaPersistedShot[])=>void|Promise<void>},
  transport:(modelId:string,system:string,content:string,options:{signal:AbortSignal})=>Promise<{content:string}>):Promise<CalibrationResult>;
export function calibrationShotSignature(shots:LaomaPersistedShot[]):string;
export function calibrationInputSignature(project:CalibrationProject,episodeId:string|null|undefined,modelId:string,duration:number,template:string,
  stateReviewModelId?:string,directorSettings?:unknown):string;
export function parseSourceCues(source:string,characters:string[]):{speaker:string;text:string}[];
export function buildDialogueUnits(cues:{speaker:string;text:string}[],duration:number):LaomaSourcePlan["dialogueUnits"];
export function buildSourcePlan(source:string,characters:string[],cues:{speaker:string;text:string}[],units:LaomaSourcePlan["dialogueUnits"]):LaomaSourcePlan;
export function characterRelations(source:string,characters:string[]):unknown;
export function sourceSetupProofs(source:string,names:{characters:string[];scenes:string[]}):unknown;
export function sourceActionProofs(plan:LaomaSourcePlan,shots:LaomaRawShot[]):unknown;
export function shotIssues(shot:LaomaRawShot,context:Record<string,unknown>):CalibrationIssue[];
export function confirmedPreparations(shots:LaomaRawShot[],context:Record<string,unknown>):{shotIndex:number;segmentIndex:number;action:string}[];
export function validateDialogue(cues:{speaker:string;text:string}[],shots:LaomaRawShot[],characters:string[]):void;
export function continuityIssues(shots:LaomaRawShot[],context:Record<string,unknown>):{shotIndex:number;segmentIndex:number;issue:string;suggestion:string}[];
export function parseStructuredShots(raw:string,duration:number,strict?:boolean):LaomaRawShot[];
export function hasDirectorDesignPrefix(prompt?:string):boolean;
