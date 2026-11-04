import { computed, onBeforeUnmount, ref, watch, type Ref } from "vue";
import { ApiError, errorMessage, getToken, newKey, request } from "@/api/http";
import { modelApi } from "@/api/modules";
import type { ModelOption } from "@/types/api";
import type { StudioDocument } from "@/creation/studio-document";
import { freezeOriginalCoverageRequest } from "@/creation/studio-original-coverage";
import { freezeOriginalAssetsRequest } from "@/creation/studio-original-assets";
import { freezeOriginalDescriptionRequest,applyOriginalDescriptionResponse,validateFrozenOriginalDescriptionRequest,type FrozenOriginalDescriptionRequest } from "@/creation/studio-original-description";
import { freezeOriginalCalibrationRequest,originalCalibrationSourceCurrent,decodeOriginalCalibrationResponse,type FrozenOriginalCalibrationRequest } from "@/creation/studio-original-calibration";
import { buildOriginalReorderRequest, decodeOriginalReorderResponse, type FrozenOriginalReorderRequest } from "@/creation/original-repair-workflow";
import { originalStudioApplication, validateOriginalStudioRequest, validateOriginalStudioMessages } from "@/creation/studio-original-operation";
import { freezeOriginalDirectorRequest, portableOriginalTemplate, sameOriginalSnapshot } from "@/creation/studio-original-director";
import { STUDIO_AI_OPERATIONS, StudioAiSourceConflictError, prepareStudioAiApplication, recoveredStudioAiValidationJob, appliedStudioAiStoryboardMatches, studioAiAuthoringKey, type StudioAiApplication, type StudioAiJob, type StudioAiOperation, type StudioAiDescriptionTarget,
  type StudioAiQuote, type StudioAiQuoteRequest, type StudioAiRunRequest } from "@/creation/studio-ai-result";
import { validatedScriptCreationBrief, type ScriptCreationBrief } from "@/creation/script-creation";
import { transientRequestFailure, recoveryDelay } from "@/utils/request-recovery";

export interface StudioAiTransport {
  quote(projectId: number, input: StudioAiQuoteRequest, signal: AbortSignal): Promise<StudioAiQuote>;
  run(projectId: number, input: StudioAiRunRequest, signal: AbortSignal): Promise<StudioAiJob>;
  get(projectId: number, taskId: number, signal: AbortSignal): Promise<StudioAiJob>;
  recent(projectId: number, signal: AbortSignal): Promise<StudioAiJob[]>;
}
const endpoint = (id: number) => `/api/v1/projects/${id}/studio/ai`;
export const studioAiTransport: StudioAiTransport = {
  quote: (id, body, signal) => request(endpoint(id) + "/quote", { method: "POST", body, signal }),
  run: (id, body, signal) => request(endpoint(id), { method: "POST", body, signal }),
  get: (id, taskId, signal) => request(endpoint(id) + `/${taskId}`, { signal }),
  recent: (id, signal) => request(endpoint(id), { signal }),
};
export interface StudioAiOptions {
  ownerId: Readonly<Ref<number | null>>; projectId: Readonly<Ref<number | null>>;
  revision: Readonly<Ref<number>>; document: Readonly<Ref<StudioDocument>>;
  save(): Promise<boolean>;
  apply(application: StudioAiApplication, job: StudioAiJob): void | Promise<void>;
  transport?: StudioAiTransport; pollIntervalMs?: number; preferOriginalAssets?: boolean; originalWorkflowOnly?: boolean;
  viewCurrentStoryboard?():unknown;
}
interface Receipt { request: StudioAiRunRequest; quote: StudioAiQuote; sourceScript: string; taskId?: number; targetAsset?: StudioAiDescriptionTarget;
  scriptBrief?: ScriptCreationBrief; sourceScriptDraft?: string;
  continueReorder?: boolean; submissionAttempted?: boolean; reorderParent?: { job: StudioAiJob; request: StudioAiRunRequest; quote: StudioAiQuote } }
type ContinuationState="idle"|"paused"|"waiting"|"quoting"|"building"|"submitting"|"submitted"|"stopped"|"blocked";
const copy=<T>(value:T):T=>JSON.parse(JSON.stringify(value)) as T;
const continuationOperation=(value:StudioAiOperation)=>value==="ORIGINAL_STORYBOARD_REORDER"||value==="ORIGINAL_STORYBOARD_CALIBRATION";
const continuationKey=(operation:StudioAiOperation,parent:number)=>`${operation==="ORIGINAL_STORYBOARD_CALIBRATION"?"original_calibration_2_":"original_reorder_2_"}${parent}`;
const scriptOperation=(value:StudioAiOperation)=>value==="SCRIPT_CREATE"||value==="SCRIPT_RECOMMEND";
const descriptionOperation=(value:StudioAiOperation)=>value==="ASSET_DESCRIPTION"||value==="ORIGINAL_ASSET_DESCRIPTION";
type FundedOriginalRequest=FrozenOriginalReorderRequest|FrozenOriginalCalibrationRequest;
const validTarget = (value: StudioAiDescriptionTarget | null | undefined): value is StudioAiDescriptionTarget => !!value
  && typeof value.id === "string" && !!value.id.trim() && value.id.length <= 100 && ["character", "scene", "prop"].includes(value.kind)
  && typeof value.name === "string" && !!value.name.trim() && value.name.length <= 100 && typeof value.description === "string" && value.description.length <= 2000;
const sameTarget = (left: StudioAiDescriptionTarget | null | undefined, right: StudioAiDescriptionTarget | null | undefined) => validTarget(left) && validTarget(right)
  && left.id === right.id && left.kind === right.kind && left.name === right.name && left.description === right.description;
const sameBrief = (left:unknown,right:unknown):boolean => {
  try { return JSON.stringify(validatedScriptCreationBrief(left)) === JSON.stringify(validatedScriptCreationBrief(right)); } catch { return false; }
};
function originalDescriptionTarget(value:unknown,expected:{projectId:number;modelId?:number;requestKey?:string;sourceScript:string;targetAssetId?:string}):StudioAiDescriptionTarget {
  validateFrozenOriginalDescriptionRequest(value,expected);
  const target=value.input.target,kind=({characters:"character",scenes:"scene",props:"prop"} as const)[target.kind];
  return{id:target.id,kind,name:target.name,description:target.description};
}
const terminal = (job: StudioAiJob) => ["SUCCEEDED", "FAILED", "CANCELLED"].includes(job.status);
const completeRates = (estimate: StudioAiQuote) => [estimate.rateUncachedInput, estimate.rateOutput, estimate.rateCacheRead, estimate.rateCacheWrite]
  .every(value => typeof value === "number" && Number.isFinite(value) && value >= 0);

/** Budgeted text jobs are staged for application; this composable never mutates the caller's document. */
export function useStudioAi(options: StudioAiOptions) {
  const api = options.transport || studioAiTransport;
  const open = ref(false), operation = ref<StudioAiOperation>("ASSETS"), models = ref<ModelOption[]>([]);
  const descriptionTarget = ref<StudioAiDescriptionTarget | null>(null);
  const descriptionPreview=ref(""),descriptionPreviewTaskId=ref<number|null>(null),descriptionPreviewDiscarded=ref(false);
  const targetShotIds = ref<string[]>([]);
  let invalidVideoPromptTargets=false;
  const modelId = ref<number | null>(null), reasoningEffort = ref<string | null>(null), maxPoints = ref(50);
  const quote = ref<StudioAiQuote | null>(null), activeJob = ref<StudioAiJob | null>(null), recentJobs = ref<StudioAiJob[]>([]);
  const loading = ref(false), quoting = ref(false), launching = ref(false), starting = ref(false), polling = ref(false), applying = ref(false);
  const uncertain = ref(false), receiptBlocked = ref(false), error = ref(""), historyError = ref("");
  const connectionMessage = ref("");
  let panelInitialized=false;
  let connectionFailures = 0;
  let connectionBlocked = false;
  let recoveryInFlight = false;
  const sessionAppliedTaskIds = ref(new Set<number>());
  // The persisted application receipt survives refresh. A response merely
  // sharing a revision or shot count is not evidence that it was applied.
  const appliedTaskIds = computed(() => {
    const ids = new Set(sessionAppliedTaskIds.value);
    for (const job of [activeJob.value, ...recentJobs.value]) if (job&&(job.status === "SUCCEEDED" || recoveredStudioAiValidationJob(job))
      && job.projectId === options.projectId.value && options.document.value.calibrationRecords?.some(record =>
        record.taskId === job.taskId && record.operation === job.operation && record.sourceScript === job.sourceScript
        &&(job.status==="SUCCEEDED"||record.applicationSource==="RECOVERED_RESULT"))) ids.add(job.taskId);
    return ids;
  });
  const continuationState=ref<ContinuationState>("idle"),continuationMessage=ref(""),autoContinue=ref(false);
  let receipt: Receipt | null = null, scopeVersion = 0, quoteVersion = 0;
  let continuationEpoch=0,continuationController:AbortController|null=null,advancing:Promise<void>|null=null;
  let loadController: AbortController | null = null, quoteController: AbortController | null = null, taskController: AbortController | null = null, historyController: AbortController | null = null;
  let timer: ReturnType<typeof setTimeout> | undefined;
  const storageKey = computed(() => options.ownerId.value && options.projectId.value ? `vimix.studio.ai.v1:${options.ownerId.value}:${options.projectId.value}` : null);
  const selectedModel = computed(() => models.value.find(model => model.id === modelId.value) || null);
  const locked = computed(() => launching.value || starting.value || uncertain.value || !!activeJob.value && !terminal(activeJob.value)
    ||!["idle","stopped"].includes(continuationState.value));
  const canResumeContinuation=computed(()=>!!receipt&&continuationOperation(receipt.request.operation)&&!receipt.request.parentTaskId
    &&receipt.continueReorder!==false&&!autoContinue.value&&["paused","waiting","blocked"].includes(continuationState.value));
  const canStopContinuation=computed(()=>!!receipt&&continuationOperation(receipt.request.operation)&&!receipt.request.parentTaskId
    &&receipt.continueReorder!==false&&!!receipt.taskId&&!["submitting","submitted","stopped","idle"].includes(continuationState.value));
  const validBudget = computed(() => Number.isSafeInteger(maxPoints.value) && maxPoints.value >= 1 && maxPoints.value <= 500);
  // Missing private storyboard services now use the explicitly identified Vimix
  // compatibility workflow. Existing original requests keep their own messages.
  const unavailableOperation = computed(() => options.originalWorkflowOnly === true
    && !scriptOperation(operation.value)&&operation.value!=="VIDEO_PROMPT"&&!operation.value.startsWith("ORIGINAL_")&&!operation.value.startsWith("STORYBOARD"));
  const unavailableMessage = "此操作的原版流程尚未接齐，未提交新任务";
  const quoteMatches = computed(() => !!quote.value && quote.value.operation === operation.value && quote.value.textModelId === modelId.value
    && quote.value.reasoningEffort === reasoningEffort.value && quote.value.maxPoints === maxPoints.value && !quote.value.isDev);
  const canQuote = computed(() => !unavailableOperation.value && !!selectedModel.value && validBudget.value && (!descriptionOperation(operation.value) || validTarget(descriptionTarget.value))
    && (!scriptOperation(operation.value) || sameBrief(options.document.value.scriptBrief,options.document.value.scriptBrief))
    && !starting.value && !uncertain.value && !receiptBlocked.value && !loading.value && !activeJob.value
    &&["idle","stopped"].includes(continuationState.value));
  const canConfirm = computed(() => canQuote.value && quoteMatches.value && !quoting.value && !launching.value && !!options.projectId.value && !starting.value);
  const canStart = computed(() => canQuote.value && !quoting.value && !launching.value && !!options.projectId.value);
  const sourceMatches = computed(() => !!activeJob.value && (activeJob.value.operation==="ORIGINAL_ASSET_DESCRIPTION"
    ? sameTarget(activeJob.value.targetAsset,options.document.value.assets.find(asset=>asset.id===activeJob.value?.targetAsset?.id))
    :scriptOperation(activeJob.value.operation) ? activeJob.value.sourceScript===options.document.value.script
      &&sameBrief(activeJob.value.scriptBrief,options.document.value.scriptBrief)&&activeJob.value.sourceScriptDraft===(options.document.value.scriptDraft??"")
    :activeJob.value.sourceScript === options.document.value.script));
  const originalResult = ref<{ taskId: number; application: StudioAiApplication | null; message: string }>({ taskId: 0, application: null, message: "" });
  const preparingResult = ref(false);
  let originalResultVersion = 0;
  watch([activeJob, options.document], async ([job, document]) => {
    const version = ++originalResultVersion;
    originalResult.value = { taskId: job?.taskId ?? 0, application: null, message: "" };
    preparingResult.value=!!job?.operation.startsWith("ORIGINAL_")&&job.status==="SUCCEEDED"&&!appliedTaskIds.value.has(job.taskId);
    if (!preparingResult.value || !job) return;
    try {
      const application=await originalStudioApplication(document,job);
      if(version===originalResultVersion)originalResult.value={taskId:job.taskId,message:"",application};
    } catch (cause) { if (version === originalResultVersion) originalResult.value = { taskId: job.taskId, application: null, message: errorMessage(cause) }; }
    finally { if(version===originalResultVersion)preparingResult.value=false; }
  }, { deep: true });
  const resultState = computed(() => {
    if (activeJob.value?.status !== "SUCCEEDED" || appliedTaskIds.value.has(activeJob.value.taskId)) return { application: null, message: "", sourceChanged: false };
    if (activeJob.value.operation.startsWith("ORIGINAL_")) return originalResult.value.taskId === activeJob.value.taskId
      ? originalResult.value : { application: null, message: "" };
    try { return { application: prepareStudioAiApplication(activeJob.value, options.document.value), message: "", sourceChanged: false }; }
    catch (cause) { return { application: null, message: errorMessage(cause), sourceChanged: cause instanceof StudioAiSourceConflictError }; }
  });
  const baseApplication = computed(() => resultState.value.application);
  const recoveredPreviewOpen=ref(false);
  const appliedStoryboardEvidence=ref<{job:StudioAiJob;signature:string}|null>(null);
  const inspectionControllers=new Set<AbortController>();
  let inspectionEpoch=0;
  const currentAppliedStoryboard=computed(()=>appliedStoryboardEvidence.value
    &&studioAiAuthoringKey(options.document.value)===appliedStoryboardEvidence.value.signature?appliedStoryboardEvidence.value.job:null);
  const viewingHistory=ref(false);
  const isHistoricalJob=computed(()=>!!activeJob.value&&terminal(activeJob.value)&&viewingHistory.value);
  const recoveredValidationJob=computed(()=>recoveredStudioAiValidationJob(activeJob.value));
  const hasRecoveredResult=computed(()=>!!recoveredValidationJob.value);
  const recoveredResult=computed(()=>recoveredValidationJob.value?.result??null);
  const recoveredResultState=computed(()=>{
    const job=recoveredValidationJob.value;if(!job)return{application:null,error:""};
    try{return{application:prepareStudioAiApplication(job,options.document.value),error:""};}
    catch(cause){return{application:null,error:errorMessage(cause)};}
  });
  const recoveredApplication=computed(()=>recoveredResultState.value.application);
  const recoveredResultError=computed(()=>recoveredResultState.value.error);
  const canApplyRecovered=computed(()=>recoveredPreviewOpen.value&&!!recoveredApplication.value&&!applying.value&&!locked.value
    &&!receiptBlocked.value&&!!activeJob.value&&!appliedTaskIds.value.has(activeJob.value.taskId));
  watch(()=>activeJob.value?.taskId,()=>{recoveredPreviewOpen.value=false;viewingHistory.value=false;},{flush:"sync"});
  watch(open,value=>{if(!value)recoveredPreviewOpen.value=false;},{flush:"sync"});
  function clearInspections(){inspectionEpoch++;appliedStoryboardEvidence.value=null;for(const request of inspectionControllers)request.abort();inspectionControllers.clear();}
  watch([options.ownerId,options.projectId],clearInspections,{flush:"sync"});
  onBeforeUnmount(()=>{for(const request of inspectionControllers)request.abort();inspectionControllers.clear();});
  function previewRecoveredResult(){if(!hasRecoveredResult.value)return;recoveredPreviewOpen.value=true;open.value=true;}
  watch([()=>activeJob.value?.taskId??null,baseApplication],([taskId,prepared])=>{
    if(descriptionPreviewTaskId.value!==taskId){descriptionPreviewTaskId.value=null;descriptionPreview.value="";descriptionPreviewDiscarded.value=false;}
    if(taskId&&activeJob.value&&descriptionOperation(activeJob.value.operation)&&prepared?.assetDescription&&descriptionPreviewTaskId.value!==taskId){
      descriptionPreview.value=prepared.assetDescription.description;descriptionPreviewTaskId.value=taskId;
    }
  },{immediate:true,flush:"sync"});
  const descriptionPreviewAvailable=computed(()=>!!activeJob.value&&descriptionOperation(activeJob.value.operation)&&descriptionPreviewTaskId.value===activeJob.value.taskId&&!descriptionPreviewDiscarded.value);
  const descriptionPreviewValid=computed(()=>descriptionPreviewAvailable.value&&!!descriptionPreview.value.trim()&&descriptionPreview.value.length<=2000);
  const application = computed(() => {
    const prepared=baseApplication.value;
    if(!prepared?.assetDescription||!descriptionPreviewAvailable.value)return prepared;
    const target={...prepared.assetDescription,description:descriptionPreview.value.trim()};
    return {...prepared,assetDescription:target,assets:prepared.assets.map(asset=>asset.id===target.id?{...asset,description:target.description}:asset)};
  });
  const resultError = computed(() => receipt&&continuationOperation(receipt.request.operation)&&!receipt.request.parentTaskId
    &&["waiting","quoting","building","paused"].includes(continuationState.value)?"":resultState.value.message);
  const resultSourceChanged = computed(() => "sourceChanged" in resultState.value && resultState.value.sourceChanged === true);
  const canApply = computed(() => !!application.value && !applying.value && !!activeJob.value && !appliedTaskIds.value.has(activeJob.value.taskId)
    &&(!descriptionOperation(activeJob.value.operation)||descriptionPreviewValid.value));
  function setDescriptionPreview(value:string):void {
    if(typeof value!=="string"||!descriptionPreviewAvailable.value||applying.value||activeJob.value&&appliedTaskIds.value.has(activeJob.value.taskId))return;
    descriptionPreview.value=value;
  }
  function discardDescriptionPreview():void {
    if(!descriptionPreviewAvailable.value||launching.value||starting.value||applying.value)return;
    // Original rC c(null) discards the preview only. It never cancels a funded
    // task, clears an UNKNOWN receipt, or rewrites the retained model response.
    descriptionPreview.value="";descriptionPreviewDiscarded.value=true;close();
  }
  const current = () => {
    const version = scopeVersion, owner = options.ownerId.value, project = options.projectId.value, token = getToken();
    return () => scopeVersion === version && owner === options.ownerId.value && project === options.projectId.value && token === getToken();
  };
  function stopTimer() { if (timer) clearTimeout(timer); timer = undefined; }
  function pauseContinuation() {
    autoContinue.value=false;continuationEpoch++;continuationController?.abort();advancing=null;
    if(receipt&&continuationOperation(receipt.request.operation)&&!receipt.request.parentTaskId&&receipt.continueReorder!==false) {
      continuationState.value="paused";continuationMessage.value="后续修正已暂停";
    }
  }
  function cancelRequests() { stopTimer();pauseContinuation();loadController?.abort(); quoteController?.abort(); taskController?.abort(); historyController?.abort(); quoteVersion++; }
  function persistReceipt(value: Receipt | null): boolean {
    if (!storageKey.value) return false;
    try {
      if (value) localStorage.setItem(storageKey.value, JSON.stringify(value)); else localStorage.removeItem(storageKey.value);
      return true;
    } catch { receiptBlocked.value = true; error.value = "无法保存本次请求标识，请先恢复本机存储后再提交；已有任务可从下方列表核实。"; return false; }
  }
  function readReceipt() {
    receipt = null; receiptBlocked.value = false;
    if (!storageKey.value) return;
    try {
      const raw = localStorage.getItem(storageKey.value); if (!raw) return;
      const value = JSON.parse(raw) as Receipt;
      const input = value.request;
      if (!input || !STUDIO_AI_OPERATIONS.includes(input.operation) || !/^[A-Za-z0-9_-]{8,64}$/.test(input.clientRequestId)
        || !Number.isSafeInteger(input.expectedRevision) || input.expectedRevision < 1 || !Number.isSafeInteger(input.textModelId) || input.textModelId <= 0
        || !Number.isSafeInteger(input.priceVersionId) || input.priceVersionId <= 0 || !Number.isSafeInteger(input.maxPoints) || input.maxPoints < 1 || input.maxPoints > 500
        || typeof value.sourceScript !== "string" || !value.quote || value.quote.isDev || !completeRates(value.quote)
        || value.quote.operation !== input.operation || value.quote.textModelId !== input.textModelId || value.quote.priceVersionId !== input.priceVersionId
        || value.quote.reasoningEffort !== input.reasoningEffort || value.quote.maxPoints !== input.maxPoints
        || value.taskId !== undefined && (!Number.isSafeInteger(value.taskId) || value.taskId <= 0)
        ||input.parentTaskId!==undefined&&(!continuationOperation(input.operation)||!Number.isSafeInteger(input.parentTaskId)||input.parentTaskId<1)
        ||value.continueReorder!==undefined&&typeof value.continueReorder!=="boolean"
        ||value.submissionAttempted!==undefined&&typeof value.submissionAttempted!=="boolean"
        || descriptionOperation(input.operation) && (!validTarget(value.targetAsset) || input.targetAssetId !== value.targetAsset.id)
        || !descriptionOperation(input.operation) && input.targetAssetId !== undefined
        || ["STORYBOARD_REFINE","VIDEO_PROMPT"].includes(input.operation) && input.targetShotIds === undefined
        || input.targetShotIds !== undefined && (!["STORYBOARD_REFINE","VIDEO_PROMPT"].includes(input.operation)
          || !Array.isArray(input.targetShotIds) || !input.targetShotIds.length || input.targetShotIds.length > 300
          || input.targetShotIds.some(id => typeof id !== "string" || !id || id.length > 100)
          || new Set(input.targetShotIds).size !== input.targetShotIds.length)) throw Error("invalid receipt");
      if (input.operation.startsWith("ORIGINAL_")) validateOriginalStudioRequest(input.originalRequest,
        { projectId: options.projectId.value!, modelId: input.textModelId, requestKey: input.clientRequestId, sourceScript: value.sourceScript,parentTaskId:input.parentTaskId });
      if(scriptOperation(input.operation)) {
        validatedScriptCreationBrief(value.scriptBrief);
        if(typeof value.sourceScriptDraft!=="string"||value.sourceScriptDraft.length>50000)throw Error("invalid screenplay draft");
      }
      if(input.operation==="ORIGINAL_ASSET_DESCRIPTION"&&!sameTarget(value.targetAsset,originalDescriptionTarget(input.originalRequest,
        {projectId:options.projectId.value!,modelId:input.textModelId,requestKey:input.clientRequestId,sourceScript:value.sourceScript,targetAssetId:input.targetAssetId})))throw Error("invalid original target");
      if(input.parentTaskId!==undefined) {
        if(value.quote.parentTaskId!==input.parentTaskId||value.quote.continuationRequestId!==input.clientRequestId
          ||!Number.isSafeInteger(value.quote.continuationBudgetMicro)||(value.quote.continuationBudgetMicro??0)<1
          ||(value.quote.continuationBudgetMicro??Infinity)>input.maxPoints*1_000_000||!value.reorderParent)throw Error("invalid child receipt");
        verifyParentSnapshot(value,value.reorderParent.job);
      }
      receipt = value;
      if(continuationOperation(input.operation)) {
        continuationState.value=input.parentTaskId?"submitted":value.continueReorder===false?"stopped":"paused";
        continuationMessage.value=input.parentTaskId?"已保留第二轮请求":value.continueReorder===false?"已停止后续修正":"后续修正已暂停";
      }
    } catch { receiptBlocked.value = true; error.value = "本机保存的AI请求记录无法读取。请先核实最近任务，原记录已保留，暂不提交新请求。"; }
  }
  watch([options.ownerId, options.projectId], () => {
    scopeVersion++; cancelRequests(); receipt = null; open.value = false; quote.value = null; activeJob.value = null; descriptionTarget.value = null;
    panelInitialized=false;
    recentJobs.value = []; models.value = []; modelId.value = null; reasoningEffort.value = null;
    loading.value = false; quoting.value = false; launching.value = false; starting.value = false; polling.value = false; applying.value = false;
    uncertain.value = false; receiptBlocked.value = false; error.value = ""; historyError.value = ""; connectionMessage.value = ""; connectionFailures = 0; connectionBlocked = false; recoveryInFlight = false; sessionAppliedTaskIds.value = new Set();
    continuationState.value="idle";continuationMessage.value="";
  }, { immediate: true });
  watch([operation, modelId, reasoningEffort, maxPoints], () => { quoteVersion++; quoteController?.abort(); quoting.value = false; if (!locked.value) quote.value = null; }, { flush: "sync" });
  onBeforeUnmount(() => { scopeVersion++; cancelRequests(); });

  function verifyJob(job: StudioAiJob): StudioAiJob {
    if (!job || job.projectId !== options.projectId.value || !Number.isSafeInteger(job.taskId) || job.taskId <= 0
      || !STUDIO_AI_OPERATIONS.includes(job.operation) || typeof job.sourceScript !== "string"
      ||job.parentTaskId!==undefined&&(!continuationOperation(job.operation)||!Number.isSafeInteger(job.parentTaskId)||job.parentTaskId<1)
      || descriptionOperation(job.operation) && !validTarget(job.targetAsset)
      || !["RUNNING", "UNKNOWN", "CANCEL_REQUESTED", "SUCCEEDED", "FAILED", "CANCELLED"].includes(job.status)) throw Error("任务响应与当前项目不一致");
    if(scriptOperation(job.operation)) {
      validatedScriptCreationBrief(job.scriptBrief);
      if(typeof job.sourceScriptDraft!=="string"||job.sourceScriptDraft.length>50000)throw Error("剧本任务缺少有效的原稿快照");
    }
    if(job.operation==="ORIGINAL_ASSET_DESCRIPTION"&&!sameTarget(job.targetAsset,originalDescriptionTarget(job.originalRequest,
      {projectId:job.projectId,modelId:job.textModelId??undefined,requestKey:job.clientRequestId,sourceScript:job.sourceScript,targetAssetId:job.targetAsset?.id})))throw Error("描述任务与冻结目标不一致，原稿保留");
    return job;
  }
  function receive(job: StudioAiJob) {
    verifyJob(job);
    if (receipt && (job.operation !== receipt.request.operation || job.sourceRevision !== receipt.request.expectedRevision
      || job.sourceScript !== receipt.sourceScript || job.textModelId !== receipt.request.textModelId || job.priceVersionId !== receipt.request.priceVersionId
      ||job.parentTaskId!==receipt.request.parentTaskId
      ||scriptOperation(job.operation)&&(!sameBrief(job.scriptBrief,receipt.scriptBrief)||job.sourceScriptDraft!==receipt.sourceScriptDraft)
      || descriptionOperation(job.operation) && !sameTarget(job.targetAsset, receipt.targetAsset)
      || receipt.request.targetShotIds && JSON.stringify(job.targetShots?.map(shot => shot.id)) !== JSON.stringify(receipt.request.targetShotIds)
      || job.operation.startsWith("ORIGINAL_") && job.originalRequest !== undefined
        && !sameOriginalSnapshot(job.originalRequest, receipt.request.originalRequest)
      || job.clientRequestId !== receipt.request.clientRequestId && job.taskId !== receipt.taskId))
      throw Error("返回任务不属于本次已授权请求，请先核实原任务；原请求标识已保留");
    connectionMessage.value = ""; connectionFailures = 0; connectionBlocked = false;
    activeJob.value = job; operation.value = job.operation; descriptionTarget.value = job.targetAsset ? { ...job.targetAsset } : null; uncertain.value = false;
    if (job.targetShots) targetShotIds.value = job.targetShots.map(shot => shot.id);
    if(job.originalRequest&&"mode" in job.originalRequest&&job.originalRequest.mode==="original-reorder-v1")targetShotIds.value=[...job.originalRequest.targetShotIds];
    recentJobs.value = [job, ...recentJobs.value.filter(item => item.taskId !== job.taskId)].slice(0, 10);
    if (receipt) {
      receipt.taskId = job.taskId;
      if(terminal(job)&&!continuationOperation(job.operation)) { if (persistReceipt(null)) receipt = null; }
      else persistReceipt(receipt);
    }
    if (job.status === "FAILED" || job.status === "CANCELLED") error.value = job.errorMessage || (job.status === "FAILED" ? "AI任务失败，原草稿已保留" : "任务已取消，原草稿已保留");
    schedulePoll();
    if(terminal(job)&&receipt&&continuationOperation(receipt.request.operation))queueMicrotask(()=>{void processReorderReceipt();});
  }
  function schedulePoll() {
    stopTimer();
    const interval = options.pollIntervalMs ?? 2500;
    if (interval <= 0 || connectionBlocked || activeJob.value && terminal(activeJob.value)) return;
    if (activeJob.value || receipt && (uncertain.value || receipt.taskId)) timer = setTimeout(() => {
      timer = undefined;
      if (starting.value || polling.value || recoveryInFlight) { schedulePoll(); return; }
      if (activeJob.value) void poll(); else if (receipt?.taskId) void resume(receipt.taskId); else void recover();
    }, recoveryDelay(interval, connectionFailures));
  }
  function connectionFailed(cause: unknown): void {
    if (transientRequestFailure(cause)) {
      connectionFailures++;
      connectionMessage.value = "连接暂时中断，正在后台核实原任务；草稿和已有结果已保留。";
      error.value = "";
      schedulePoll();
    } else { connectionBlocked = true; connectionMessage.value = ""; error.value = errorMessage(cause); stopTimer(); }
  }
  async function poll() {
    if (!options.projectId.value || !activeJob.value || polling.value) return;
    const check = current(), id = activeJob.value.taskId;
    taskController?.abort(); taskController = new AbortController(); polling.value = true;
    try { const job = await api.get(options.projectId.value, id, taskController.signal); if (check() && activeJob.value?.taskId === id) { error.value = ""; receive(job); } }
    catch (cause) { if (check() && !taskController.signal.aborted) connectionFailed(cause); }
    finally { if (check()) polling.value = false; }
  }
  async function refreshRecent() {
    if (!options.projectId.value) return;
    const check = current(); historyController?.abort(); historyController = new AbortController(); const signal = historyController.signal;
    try { const jobs = await api.recent(options.projectId.value, signal); if (check() && !signal.aborted) { recentJobs.value = jobs.map(verifyJob); historyError.value = ""; } }
    catch (cause) { if (check()) historyError.value = errorMessage(cause); }
  }
  function reorderSourceCurrent(value:Receipt):boolean {
    if(value.request.operation==="ORIGINAL_STORYBOARD_CALIBRATION") {
      try{return originalCalibrationSourceCurrent(options.document.value,value.request.originalRequest as FrozenOriginalCalibrationRequest);}catch{return false;}
    }
    const frozen=value.request.originalRequest as FrozenOriginalReorderRequest|undefined,document=options.document.value;
    return !!frozen&&frozen.mode==="original-reorder-v1"&&document.script===frozen.sourceScript
      &&sameOriginalSnapshot(document.assets,frozen.sourceAssets)&&sameOriginalSnapshot(document.settings,frozen.sourceSettings)
      &&sameOriginalSnapshot(document.shots,frozen.sourceShots)&&sameOriginalSnapshot(document.originalStoryboard,frozen.sourceOriginalState);
  }
  function verifyParentSnapshot(value:Receipt,parent:StudioAiJob) {
    const saved=value.reorderParent,first=saved?.request,child=value.request.originalRequest as FundedOriginalRequest|undefined;
    if(!saved||!first||first.parentTaskId!==undefined||!continuationOperation(first.operation)||value.request.operation!==first.operation
      ||parent.operation!==first.operation||parent.parentTaskId!==undefined||parent.status!=="SUCCEEDED"
      ||parent.taskId!==value.request.parentTaskId||parent.projectId!==options.projectId.value
      ||parent.sourceRevision!==first.expectedRevision||parent.clientRequestId!==first.clientRequestId
      ||parent.textModelId!==first.textModelId||parent.priceVersionId!==first.priceVersionId
      ||parent.sourceScript!==value.sourceScript||typeof parent.result?.originalResponse!=="string"||!parent.result.originalResponse.trim()
      ||!sameOriginalSnapshot(parent.originalRequest,first.originalRequest)||!sameOriginalSnapshot(child?.priorResponses,[parent.result.originalResponse])
      ||saved.quote.textModelId!==first.textModelId||saved.quote.priceVersionId!==first.priceVersionId
      ||saved.quote.reasoningEffort!==first.reasoningEffort||saved.quote.maxPoints!==first.maxPoints
      ||value.request.textModelId!==first.textModelId||value.request.priceVersionId!==first.priceVersionId
      ||value.request.reasoningEffort!==first.reasoningEffort||value.request.maxPoints!==first.maxPoints)
      throw Error("第二轮收据与首轮原任务或原始回包不一致，原记录已保留");
    validateOriginalStudioRequest(first.originalRequest,{projectId:parent.projectId,modelId:first.textModelId,
      requestKey:first.clientRequestId,sourceScript:parent.sourceScript});
    const original=first.originalRequest as FundedOriginalRequest;
    const firstBody=copy(original) as unknown as Record<string,unknown>,childBody=copy(child) as unknown as Record<string,unknown>;
    for(const key of ["attempt","priorResponses","singleRequestKey","system","content","input"]) { delete firstBody[key];delete childBody[key]; }
    if(value.request.operation==="ORIGINAL_STORYBOARD_CALIBRATION") { delete firstBody.parentTaskId;delete childBody.parentTaskId; }
    const firstInput=copy(original.input) as unknown as Record<string,unknown>,childInput=copy(child!.input) as unknown as Record<string,unknown>;
    delete firstInput.singleRequestKey;delete childInput.singleRequestKey;
    if(!sameOriginalSnapshot(firstBody,childBody)||!sameOriginalSnapshot(firstInput,childInput))
      throw Error("第二轮冻结来源或范围与首轮不一致，原记录已保留");
  }
  function finishReorderReceipt(value:Receipt,stopped=false) {
    if(receipt!==value)return;
    autoContinue.value=false;
    if(persistReceipt(null)) { receipt=null;continuationState.value=stopped?"stopped":"idle";continuationMessage.value=stopped?"已停止后续修正":""; }
  }
  function scheduleContinuationWait(value:Receipt) {
    stopTimer();const interval=options.pollIntervalMs??2500;
    if(interval>0&&autoContinue.value&&receipt===value&&value.taskId)
      timer=setTimeout(()=>{void resume(value.taskId!);},interval);
  }
  async function processReorderReceipt():Promise<void> {
    if(advancing)return advancing;
    const funded=receipt,job=activeJob.value;
    if(!funded||!continuationOperation(funded.request.operation)||!job||funded.taskId!==job.taskId||!terminal(job))return;
    const check=current(),epoch=continuationEpoch;
    continuationController?.abort();continuationController=new AbortController();const signal=continuationController.signal;
    const live=()=>check()&&continuationEpoch===epoch&&receipt===funded&&!signal.aborted;
    const work=(async()=>{
      try {
        await validateOriginalStudioMessages(funded.request.originalRequest,{projectId:job.projectId,modelId:funded.request.textModelId,
          requestKey:funded.request.clientRequestId,sourceScript:funded.sourceScript,parentTaskId:funded.request.parentTaskId},signal);
        if(!live())return;
        if(funded.request.parentTaskId!==undefined) { finishReorderReceipt(funded);return; }
        if(funded.continueReorder===false) { finishReorderReceipt(funded,true);return; }
        if(job.status!=="SUCCEEDED") { finishReorderReceipt(funded);return; }
        if(!reorderSourceCurrent(funded))throw Error("剧本、设定、分镜或媒体已变化，后续修正已暂停，原结果保留");
        const first=funded.request.originalRequest as FundedOriginalRequest,calibration=funded.request.operation==="ORIGINAL_STORYBOARD_CALIBRATION";
        if(typeof job.result?.originalResponse!=="string")throw Error("首轮原始回包缺失，原请求保留");
        const outcome=calibration?await decodeOriginalCalibrationResponse(options.document.value,first as FrozenOriginalCalibrationRequest,job.result.originalResponse,signal)
          :await decodeOriginalReorderResponse(options.document.value,first as FrozenOriginalReorderRequest,job.result.originalResponse,signal);
        if(!live())return;
        if(outcome.status==="complete") { finishReorderReceipt(funded);return; }
        if(outcome.status!=="retry")throw Error(outcome.error);
        if(!autoContinue.value) { continuationState.value="paused";continuationMessage.value="后续修正已暂停";return; }
        continuationState.value="quoting";continuationMessage.value="等待首轮用量结清";
        const estimate=await api.quote(job.projectId,{operation:funded.request.operation,textModelId:null,reasoningEffort:null,maxPoints:null,parentTaskId:job.taskId},signal);
        if(!live()||!autoContinue.value)return;
        if(estimate.operation!==funded.request.operation||estimate.parentTaskId!==job.taskId
          ||estimate.continuationRequestId!==continuationKey(funded.request.operation,job.taskId)||estimate.textModelId!==funded.request.textModelId
          ||estimate.priceVersionId!==funded.request.priceVersionId||estimate.reasoningEffort!==funded.request.reasoningEffort
          ||estimate.maxPoints!==funded.request.maxPoints||estimate.isDev||!completeRates(estimate)
          ||!Number.isSafeInteger(estimate.continuationBudgetMicro)||(estimate.continuationBudgetMicro??0)<1
          ||(estimate.continuationBudgetMicro??Infinity)>funded.request.maxPoints*1_000_000
          ||["rateUncachedInput","rateOutput","rateCacheRead","rateCacheWrite"].some(key=>estimate[key as keyof StudioAiQuote]!==funded.quote[key as keyof StudioAiQuote]))
          throw Error("第二轮预算或模型参数与首轮授权不一致，未提交新任务");
        if(!reorderSourceCurrent(funded))throw Error("剧本、设定、分镜或媒体已变化，后续修正已暂停，原结果保留");
        continuationState.value="building";continuationMessage.value=calibration?"正在准备校准修正":"正在准备剩余镜头修正";
        const original="nextRequest" in outcome?await freezeOriginalCalibrationRequest(options.document.value,job.projectId,estimate.textModelId,
          estimate.continuationRequestId!,{request:first as FrozenOriginalCalibrationRequest,priorResponse:job.result.originalResponse,parentTaskId:job.taskId},signal)
          :await buildOriginalReorderRequest(options.document.value,{projectId:job.projectId,modelId:estimate.textModelId,
            requestKey:estimate.continuationRequestId!,shotIds:[...(first as FrozenOriginalReorderRequest).targetShotIds],signal},outcome.continuation);
        await validateOriginalStudioMessages(original,{projectId:job.projectId,modelId:estimate.textModelId,requestKey:estimate.continuationRequestId,
          sourceScript:funded.sourceScript,parentTaskId:job.taskId},signal);
        if(!live()||!autoContinue.value)return;
        if(!reorderSourceCurrent(funded))throw Error("剧本、设定、分镜或媒体已变化，后续修正已暂停，原结果保留");
        const child:Receipt={quote:copy(estimate),sourceScript:funded.sourceScript,request:{operation:funded.request.operation,
          textModelId:estimate.textModelId,priceVersionId:estimate.priceVersionId,reasoningEffort:estimate.reasoningEffort,maxPoints:estimate.maxPoints,
          expectedRevision:options.revision.value,clientRequestId:estimate.continuationRequestId!,parentTaskId:job.taskId,originalRequest:original},
          submissionAttempted:false,reorderParent:{job:copy(job),request:copy(funded.request),quote:copy(funded.quote)}};
        verifyParentSnapshot(child,job);
        if(!persistReceipt(child))return;
        receipt=child;autoContinue.value=false;continuationState.value="submitting";continuationMessage.value=calibration?"正在修正校准问题":"正在修正剩余镜头";quote.value=estimate;
        await submitReceipt();
        if(check()&&receipt===child&&child.submissionAttempted!==false)continuationState.value="submitted";
      } catch(cause) {
        if(!live())return;
        if(cause instanceof ApiError&&["CONFLICT","NETWORK","ABORTED"].includes(cause.code)&&autoContinue.value) {
          continuationState.value="waiting";continuationMessage.value="等待首轮用量结清";scheduleContinuationWait(funded);
        } else {
          autoContinue.value=false;continuationState.value="blocked";continuationMessage.value=errorMessage(cause);error.value=errorMessage(cause);
        }
      }
    })();
    advancing=work;
    try { await work; }
    finally {
      if(advancing===work) {
        advancing=null;
        if(receipt&&receipt!==funded&&activeJob.value&&terminal(activeJob.value))queueMicrotask(()=>{void processReorderReceipt();});
      }
    }
  }
  async function resumeContinuation() {
    if(!canResumeContinuation.value||!receipt)return;
    continuationEpoch++;autoContinue.value=true;continuationState.value="waiting";continuationMessage.value="等待首轮完成";error.value="";
    if(receipt.taskId)await resume(receipt.taskId);else await recover();
    await processReorderReceipt();
  }
  function stopContinuation() {
    if(!canStopContinuation.value||!receipt)return;
    const funded=receipt;pauseContinuation();funded.continueReorder=false;
    if(!persistReceipt(funded))return;
    continuationState.value="stopped";continuationMessage.value="已停止后续修正";stopTimer();
    if(activeJob.value&&terminal(activeJob.value))finishReorderReceipt(funded,true);
    else schedulePoll();
  }
  watch(options.document,()=>{
    if(receipt&&continuationOperation(receipt.request.operation)&&!receipt.request.parentTaskId&&!reorderSourceCurrent(receipt)) {
      pauseContinuation();stopTimer();continuationState.value="blocked";continuationMessage.value="剧本、设定、分镜或媒体已变化，后续修正已暂停，原结果保留";
      schedulePoll();
    }
  },{deep:true});
  async function show(next: StudioAiOperation, target?: string | string[], presentation: { background?: boolean; readOnly?: boolean } = {}) {
    if (launching.value || starting.value || applying.value) return;
    if(!presentation.readOnly)clearInspections();
    scopeVersion++; cancelRequests();panelInitialized=false; const check = current();
    continuationState.value="idle";continuationMessage.value="";
    if(next==="ASSETS"&&options.preferOriginalAssets)next="ORIGINAL_ASSETS";
    if(next==="ASSET_AUDIT"&&options.preferOriginalAssets)next="ORIGINAL_ASSET_COVERAGE";
    if(next==="ASSET_DESCRIPTION"&&(options.originalWorkflowOnly||options.preferOriginalAssets))next="ORIGINAL_ASSET_DESCRIPTION";
    if(next==="STORYBOARD_REFINE"&&options.document.value.originalStoryboard
      &&options.document.value.originalStoryboard.provenance!=="VIMIX_COMPAT")next="ORIGINAL_STORYBOARD_REORDER";
    if (["STORYBOARD", "STORYBOARD_REGENERATE"].includes(next)
      &&options.document.value.originalStoryboard?.provenance!=="VIMIX_COMPAT"&&portableOriginalTemplate(options.document.value)) next = "ORIGINAL_STORYBOARD";
    operation.value = next; open.value = !presentation.background; error.value = ""; historyError.value = ""; connectionMessage.value = ""; connectionFailures = 0; connectionBlocked = false; activeJob.value = null; quote.value = null;
    const targets = options.document.value.assets.filter(asset => asset.id === target);
    const asset = targets.length === 1 ? targets[0] : undefined;
    descriptionTarget.value = descriptionOperation(next) && asset ? { id: asset.id, kind: asset.kind, name: asset.name, description: asset.description } : null;
    const requested = Array.isArray(target) ? new Set(target) : null;
    invalidVideoPromptTargets=next==="VIDEO_PROMPT"&&(!Array.isArray(target)||!target.length||target.length>300||requested?.size!==target.length
      ||target.some(id=>typeof id!=="string"||!id||id.length>100||!options.document.value.shots.some(shot=>shot.id===id)));
    targetShotIds.value = ["STORYBOARD_REFINE", "STORYBOARD_DETAIL", "ORIGINAL_STORYBOARD_REORDER","VIDEO_PROMPT"].includes(next) ? options.document.value.shots.filter(shot=>next==="STORYBOARD_DETAIL"||requested?.has(shot.id)).map(shot=>shot.id) : [];
    loading.value = false; quoting.value = false; polling.value = false; uncertain.value = false;
    models.value = []; modelId.value = null; reasoningEffort.value = null;
    if (!options.ownerId.value || !options.projectId.value) { error.value = "请先创建并保存当前创作项目"; return; }
    readReceipt(); loading.value = true; loadController = new AbortController(); const signal = loadController.signal;
    try {
      const [preferences, jobs] = await Promise.allSettled([modelApi.preferences(signal), api.recent(options.projectId.value, signal)]);
      if (!check() || signal.aborted) return;
      panelInitialized=preferences.status==="fulfilled"&&jobs.status==="fulfilled";
      if (preferences.status === "fulfilled") {
        const preference = preferences.value.find(item => item.kind === "TEXT");
        models.value = (preference?.options || []).filter(model => model.kind === "TEXT" && !model.isDev && model.priceReady
          && Number.isSafeInteger(model.id) && model.id > 0 && Number.isSafeInteger(model.priceVersionId) && (model.priceVersionId || 0) > 0);
        modelId.value = models.value.some(model => model.id === preference?.selectedModelId) ? preference!.selectedModelId
          : models.value.some(model=>model.id===preference?.effective?.id)?preference!.effective!.id:null;
        reasoningEffort.value = selectedModel.value?.reasoningEfforts.includes(preference?.reasoningEffort || "") ? preference!.reasoningEffort : null;
      } else error.value = errorMessage(preferences.reason);
      if (jobs.status === "fulfilled") recentJobs.value = jobs.value.map(verifyJob); else historyError.value = errorMessage(jobs.reason);
      if (receipt) {
        operation.value = receipt.request.operation; modelId.value = receipt.request.textModelId; reasoningEffort.value = receipt.request.reasoningEffort;
        descriptionTarget.value = receipt.targetAsset ? { ...receipt.targetAsset } : null;
        targetShotIds.value = receipt.request.targetShotIds ? [...receipt.request.targetShotIds] : [];
        invalidVideoPromptTargets=false;
        maxPoints.value = receipt.request.maxPoints; quote.value = receipt.quote; uncertain.value = !receipt.taskId;
        const known = recentJobs.value.find(job => job.taskId === receipt?.taskId || !!job.clientRequestId && job.clientRequestId === receipt?.request.clientRequestId);
        if (known) receive(known); else if (receipt.taskId) await resume(receipt.taskId); else schedulePoll();
      } else {
        const running = recentJobs.value.find(job => !terminal(job));
        const completedDescription = descriptionOperation(next) && descriptionTarget.value
          ? recentJobs.value.find(job => job.operation === next && job.status === "SUCCEEDED"
            && !appliedTaskIds.value.has(job.taskId) && sameTarget(job.targetAsset, descriptionTarget.value)) : undefined;
        if (running || completedDescription) receive((running || completedDescription)!);
      }
    } catch (cause) { if (check()) error.value = errorMessage(cause); }
    finally { if (check()) loading.value = false; }
    if (check() && unavailableOperation.value && !activeJob.value && !receipt && !receiptBlocked.value) error.value = unavailableMessage;
    if (check() && canQuote.value && !presentation.readOnly) await refreshQuote();
  }
  async function refreshQuote() {
    if (!canQuote.value || !options.projectId.value) return;
    quoteController?.abort(); quoteController = new AbortController(); const signal = quoteController.signal;
    const version = ++quoteVersion, check = current(); quoting.value = true; error.value = ""; quote.value = null;
    const input: StudioAiQuoteRequest = { operation: operation.value, textModelId: modelId.value!, reasoningEffort: reasoningEffort.value, maxPoints: maxPoints.value };
    try {
      const estimate = await api.quote(options.projectId.value, input, signal);
      if (!check() || signal.aborted || version !== quoteVersion) return;
      if (estimate.operation !== input.operation || estimate.textModelId !== input.textModelId || estimate.reasoningEffort !== input.reasoningEffort || estimate.maxPoints !== input.maxPoints
        || estimate.isDev || !Number.isSafeInteger(estimate.priceVersionId) || estimate.priceVersionId <= 0 || !completeRates(estimate)
        || typeof estimate.modelName !== "string" || !estimate.modelName.trim()) throw Error("AI报价与当前模型、预算或操作不一致，或价格未完整配置，请重新获取");
      quote.value = estimate;
    } catch (cause) { if (check() && !signal.aborted && version === quoteVersion) error.value = errorMessage(cause); }
    finally { if (check() && version === quoteVersion) quoting.value = false; }
  }
  async function submitReceipt() {
    if (!receipt || !options.projectId.value || starting.value) return;
    const funded=receipt;
    const check = current(); starting.value = true; error.value = ""; taskController?.abort(); taskController = new AbortController();
    try {
      if(funded.request.parentTaskId!==undefined) {
        const parent=await api.get(options.projectId.value,funded.request.parentTaskId,taskController.signal);
        if(!check()||receipt!==funded)return;
        verifyJob(parent);verifyParentSnapshot(funded,parent);
        await validateOriginalStudioMessages(funded.request.originalRequest,{projectId:options.projectId.value,modelId:funded.request.textModelId,
          requestKey:funded.request.clientRequestId,sourceScript:funded.sourceScript,parentTaskId:funded.request.parentTaskId},taskController.signal);
        if(!check()||receipt!==funded)return;
        if(funded.submissionAttempted===false) {
          if(!reorderSourceCurrent(funded))throw Error("剧本、设定、分镜或媒体已变化，第二轮尚未提交，原请求保留");
          funded.submissionAttempted=true;
          if(!persistReceipt(funded)) { funded.submissionAttempted=false;return; }
        }
      }
      const job = await api.run(options.projectId.value, funded.request, taskController.signal);
      if (check()) receive(job);
    } catch (cause) {
      if (!check()) return;
      if(funded.request.parentTaskId!==undefined&&funded.submissionAttempted===false) {
        uncertain.value=true;error.value=errorMessage(cause);continuationState.value="blocked";continuationMessage.value=errorMessage(cause);return;
      }
      if (!(cause instanceof ApiError) || transientRequestFailure(cause) || cause.code === "ABORTED") {
        uncertain.value = true;
        if (transientRequestFailure(cause)) connectionFailed(cause);
        else error.value = "提交结果待核实。本次请求标识已保存，请核实最近任务或恢复原请求，勿另起重复任务。";
        await refreshRecent();
      } else {
        error.value = errorMessage(cause);
        if(funded.request.parentTaskId!==undefined) { uncertain.value=true;continuationState.value="submitted"; }
        else { if (persistReceipt(null)) receipt = null; uncertain.value = false; quote.value = null;continuationState.value="idle";autoContinue.value=false; }
      }
    } finally { if (check()) starting.value = false; }
  }
  async function confirm() {
    if (uncertain.value) { await recover(); return; }
    if (!canConfirm.value || !quote.value || starting.value) return;
    const check = current(), snapshot = options.document.value.script, documentSnapshot = JSON.stringify(options.document.value), estimate = { ...quote.value };
    starting.value = true; error.value = "";
    try {
      if (!snapshot.trim()&&operation.value!=="ORIGINAL_ASSET_DESCRIPTION"&&!scriptOperation(operation.value)) throw Error("请先输入剧本");
      if(scriptOperation(operation.value))validatedScriptCreationBrief(options.document.value.scriptBrief);
      if (descriptionOperation(operation.value) && (!validTarget(descriptionTarget.value)
        || !sameTarget(descriptionTarget.value, options.document.value.assets.find(asset => asset.id === descriptionTarget.value?.id))))
        throw Error("目标设定已变化，请关闭窗口后重新选择需要优化的设定");
      if (operation.value.startsWith("STORYBOARD") && (options.document.value.analysedScript !== snapshot || !options.document.value.beats.length)) throw Error("请先识别当前剧本的原文段落并保存，再生成分镜");
      if (["STORYBOARD_DETAIL", "STORYBOARD_REFINE", "ORIGINAL_STORYBOARD_REORDER","VIDEO_PROMPT"].includes(operation.value) && (!targetShotIds.value.length || targetShotIds.value.some(id => !options.document.value.shots.some(shot => shot.id === id)))) throw Error("请选择需要优化的有效镜头");
      if(operation.value==="VIDEO_PROMPT"&&invalidVideoPromptTargets)throw Error("请选择1至300个有效且不重复的镜头，再生成视频提示词");
      if (!await options.save()) throw Error("当前草稿尚未保存，请解决同步问题后再确认");
      if (!check()) return;
      if (documentSnapshot !== JSON.stringify(options.document.value) || !quoteMatches.value || options.revision.value < 1) throw Error("保存期间剧本或报价已变化，请按当前内容重新开始");
      const requestKey = newKey();
      const originalRequest = estimate.operation === "ORIGINAL_ASSET_DESCRIPTION"
        ? freezeOriginalDescriptionRequest(options.document.value,options.projectId.value!,estimate.textModelId,requestKey,descriptionTarget.value!.id)
        :estimate.operation === "ORIGINAL_STORYBOARD_CALIBRATION"
        ? await freezeOriginalCalibrationRequest(options.document.value,options.projectId.value!,estimate.textModelId,requestKey)
        :estimate.operation === "ORIGINAL_ASSET_COVERAGE"
        ? freezeOriginalCoverageRequest(options.document.value,options.projectId.value!,estimate.textModelId,requestKey)
        : estimate.operation === "ORIGINAL_ASSETS"
        ? freezeOriginalAssetsRequest(options.document.value,options.projectId.value!,estimate.textModelId,requestKey,selectedModel.value?.code??"")
        : estimate.operation === "ORIGINAL_STORYBOARD"
        ? await freezeOriginalDirectorRequest(options.document.value, options.projectId.value!, estimate.textModelId, requestKey)
        : estimate.operation === "ORIGINAL_STORYBOARD_REORDER" ? await buildOriginalReorderRequest(options.document.value,{projectId:options.projectId.value!,modelId:estimate.textModelId,requestKey,shotIds:[...targetShotIds.value]}) : undefined;
      if (!check() || documentSnapshot !== JSON.stringify(options.document.value)) throw Error("原版请求准备期间项目已变化，尚未提交");
      const value: Receipt = { quote: estimate, sourceScript: snapshot, request: { operation: estimate.operation, textModelId: estimate.textModelId,
        priceVersionId: estimate.priceVersionId, reasoningEffort: estimate.reasoningEffort, maxPoints: estimate.maxPoints,
        expectedRevision: options.revision.value, clientRequestId: requestKey,
        ...(originalRequest ? { originalRequest } : {}),
        ...(descriptionOperation(estimate.operation) ? { targetAssetId: descriptionTarget.value!.id } : {}),
        ...(["STORYBOARD_REFINE","VIDEO_PROMPT"].includes(estimate.operation) ? { targetShotIds: [...targetShotIds.value] } : {}) },
        ...(descriptionOperation(estimate.operation) ? { targetAsset: { ...descriptionTarget.value! } } : {}),
        ...(scriptOperation(estimate.operation)?{scriptBrief:validatedScriptCreationBrief(options.document.value.scriptBrief),sourceScriptDraft:options.document.value.scriptDraft??""}:{}) };
      if(continuationOperation(estimate.operation))value.continueReorder=true;
      if (!persistReceipt(value)) return; receipt = value;
      if(continuationOperation(estimate.operation)) { autoContinue.value=true;continuationState.value="waiting";continuationMessage.value="等待首轮完成"; }
    } catch (cause) { if (check()) error.value = errorMessage(cause); return; }
    finally { if (check()) starting.value = false; }
    if (check() && receipt) await submitReceipt();
  }
  async function start() {
    if (!canStart.value) return;
    clearInspections();
    const check = current(), documentSnapshot = JSON.stringify(options.document.value);
    const input = JSON.stringify([operation.value, modelId.value, reasoningEffort.value, maxPoints.value, descriptionTarget.value, targetShotIds.value]);
    launching.value = true; error.value = "";
    try {
      if (!quoteMatches.value) await refreshQuote();
      if (!check()) return;
      if (documentSnapshot !== JSON.stringify(options.document.value)
        || input !== JSON.stringify([operation.value, modelId.value, reasoningEffort.value, maxPoints.value, descriptionTarget.value, targetShotIds.value]))
        throw Error("内容或模型已变化，请重新开始。");
      // Keep the quoted request private to this click; confirm immediately takes the submission lock.
      launching.value = false;
      if (canConfirm.value) await confirm();
    } catch (cause) { if (check()) error.value = errorMessage(cause); }
    finally { if (check()) launching.value = false; }
  }
  async function recover() {
    if (!receipt || starting.value || recoveryInFlight) return;
    const check = current();
    recoveryInFlight = true;
    try {
      if (receipt.taskId) { await resume(receipt.taskId); return; }
      await refreshRecent();
      if (!check() || !receipt) return;
      if (receipt.taskId) { await resume(receipt.taskId); return; }
      const known = recentJobs.value.find(job => !!job.clientRequestId && job.clientRequestId === receipt?.request.clientRequestId);
      if (known) receive(known); else await submitReceipt(); // Exact original key, revision, model, price and budget.
    } finally { if (check()) recoveryInFlight = false; }
  }
  async function resume(taskId: number,presentation?:{history?:boolean}) {
    if (!options.projectId.value || starting.value || polling.value) return;
    connectionBlocked = false;
    if(descriptionPreviewTaskId.value===taskId&&descriptionPreviewDiscarded.value){descriptionPreviewTaskId.value=null;descriptionPreviewDiscarded.value=false;}
    const check = current(); taskController?.abort(); taskController = new AbortController(); polling.value = true; error.value = "";
    try { const job = await api.get(options.projectId.value, taskId, taskController.signal); if (check()) {receive(job);if(presentation?.history){viewingHistory.value=true;await inspectCurrentStoryboard();}} }
    catch (cause) { if (check() && !taskController.signal.aborted) connectionFailed(cause); }
    finally { if (check()) polling.value = false; }
  }
  async function inspectJob(taskId:number):Promise<StudioAiJob|null>{
    if(!options.projectId.value)return null;const check=current(),epoch=inspectionEpoch,request=new AbortController();inspectionControllers.add(request);
    try{const job=verifyJob(await api.get(options.projectId.value,taskId,request.signal));return epoch===inspectionEpoch&&job.taskId===taskId&&check()&&!request.signal.aborted?job:null;}
    catch{return null;}finally{inspectionControllers.delete(request);}
  }
  async function inspectAppliedStoryboard(taskId:number):Promise<{job:StudioAiJob;matches:boolean}|null>{
    const job=await inspectJob(taskId);if(!job)return null;const matches=appliedStudioAiStoryboardMatches(job,options.document.value);
    if(matches)appliedStoryboardEvidence.value={job,signature:studioAiAuthoringKey(options.document.value)};
    return{job,matches};
  }
  async function inspectCurrentStoryboard(){
    const check=current(),epoch=inspectionEpoch,records=[...(options.document.value.calibrationRecords??[])].filter(record=>["STORYBOARD","STORYBOARD_REGENERATE"].includes(record.operation)
      &&record.sourceScript===options.document.value.script).sort((a,b)=>b.taskId-a.taskId);
    for(const record of records){const proof=await inspectAppliedStoryboard(record.taskId);if(!check()||epoch!==inspectionEpoch)return;if(proof?.matches)return;}
  }
  function viewCurrentStoryboard(){
    const job=currentAppliedStoryboard.value;if(!job)return;
    const previous=activeJob.value,previousError=error.value;
    const previousFailure=previous&&["FAILED","CANCELLED"].includes(previous.status)
      ?previous.errorMessage||(previous.status==="FAILED"?"AI任务失败，原草稿已保留":"任务已取消，原草稿已保留"):null;
    receive(job);
    if(previousFailure!==null&&previousError===previousFailure&&error.value===previousError)error.value="";
    open.value=false;options.viewCurrentStoryboard?.();
  }
  async function applyResult(): Promise<boolean> {
    if (!canApply.value || !activeJob.value) return false;
    const check = current(), job = activeJob.value, snapshot = JSON.stringify(options.document.value);
    applying.value = true; error.value = "";
    try {
      let prepared: StudioAiApplication;
      if(job.operation==="ORIGINAL_ASSET_DESCRIPTION") {
        const edited=descriptionPreview.value;
        await validateOriginalStudioMessages(job.originalRequest,{projectId:job.projectId,modelId:job.textModelId??undefined,requestKey:job.clientRequestId,sourceScript:job.sourceScript});
        if(!check()||activeJob.value?.taskId!==job.taskId)throw Error("应用期间项目或任务已变化，原结果保留");
        if(!job.result?.originalResponse)throw Error("原描述回复缺失，未修改设定");
        const result=applyOriginalDescriptionResponse(options.document.value,job.originalRequest as FrozenOriginalDescriptionRequest,job.result.originalResponse,edited);
        prepared={...result,operation:job.operation,sourceScript:job.sourceScript};
      } else if(job.operation.startsWith("ORIGINAL_")) {
        prepared=await originalStudioApplication(options.document.value,job);
        if(!check()||activeJob.value?.taskId!==job.taskId||snapshot!==JSON.stringify(options.document.value))throw Error("应用期间项目或草稿已变化，原结果保留");
      } else if(job.operation==="ASSET_DESCRIPTION"&&job.result?.assetDescription) {
        prepared=prepareStudioAiApplication({...job,result:{...job.result,assetDescription:{...job.result.assetDescription,description:descriptionPreview.value.trim()}}},options.document.value);
      } else prepared=prepareStudioAiApplication(job,options.document.value);
      await options.apply(prepared, job); if (!check()) return false;
      sessionAppliedTaskIds.value = new Set([...sessionAppliedTaskIds.value, job.taskId]); return true;
    }
    catch (cause) { if (check()) error.value = errorMessage(cause); return false; }
    finally { if (check()) applying.value = false; }
  }
  async function applyRecoveredResult():Promise<boolean>{
    if(!canApplyRecovered.value||!activeJob.value||!recoveredValidationJob.value)return false;
    const check=current(),job=activeJob.value,validation=recoveredValidationJob.value;
    applying.value=true;error.value="";
    try{
      const prepared=prepareStudioAiApplication(validation,options.document.value);
      await options.apply(prepared,job);if(!check()||activeJob.value?.taskId!==job.taskId)return false;
      sessionAppliedTaskIds.value=new Set([...sessionAppliedTaskIds.value,job.taskId]);recoveredPreviewOpen.value=false;return true;
    }catch(cause){if(check())error.value=errorMessage(cause);return false;}
    finally{if(check())applying.value=false;}
  }
  function selectModel(id: number | null) {
    if (locked.value) return;
    modelId.value = models.value.some(model => model.id === id) ? id : null;
    if (!selectedModel.value?.reasoningEfforts.includes(reasoningEffort.value || "")) reasoningEffort.value = null;
  }
  function selectEffort(value: string | null) { if (!locked.value && (value === null || selectedModel.value?.reasoningEfforts.includes(value))) reasoningEffort.value = value; }
  function setMaxPoints(value: number) { if (!locked.value) maxPoints.value = value; }
  const canRetryFailed = computed(() => !!activeJob.value && ["FAILED", "CANCELLED"].includes(activeJob.value.status)
    && !locked.value && !receiptBlocked.value && !applying.value);
  async function retryFailed(): Promise<void> {
    if (!canRetryFailed.value || !activeJob.value) return;
    const failed = activeJob.value, owner = options.ownerId.value, project = options.projectId.value, token = getToken();
    const target = failed.targetAsset?.id ?? failed.targetShots?.map(shot => shot.id)
      ?? (failed.originalRequest && "targetShotIds" in failed.originalRequest ? [...failed.originalRequest.targetShotIds] : undefined);
    await show(failed.operation, target, { background: true });
    if (owner !== options.ownerId.value || project !== options.projectId.value || token !== getToken()) return;
    if (canStart.value) await start(); else open.value = true;
  }
  function close() { if (launching.value || starting.value || applying.value) return;open.value = false; loadController?.abort(); quoteController?.abort(); }
  function reveal(){
    open.value=true;
    if(!panelInitialized&&!loading.value&&!activeJob.value&&!receipt&&!launching.value&&!starting.value&&!applying.value)
      void show(operation.value,undefined,{readOnly:true});
  }
  function newRequest() { if (locked.value || receiptBlocked.value||receipt&&continuationOperation(receipt.request.operation)) return; clearInspections();activeJob.value = null; quote.value = null; connectionMessage.value="";connectionFailures=0;connectionBlocked=false;error.value = unavailableOperation.value ? unavailableMessage : "";continuationState.value="idle";continuationMessage.value="";void refreshQuote(); }
  return { open, operation, descriptionTarget, descriptionPreview,descriptionPreviewAvailable,descriptionPreviewValid,setDescriptionPreview,discardDescriptionPreview,targetShotIds, models, modelId, selectedModel, reasoningEffort, maxPoints, quote, activeJob, recentJobs,
    loading, quoting, launching, starting, polling, applying, uncertain, receiptBlocked, error, historyError, connectionMessage, locked, validBudget,
    canQuote, canConfirm, canStart, unavailableOperation, sourceMatches, application, preparingResult, resultError, resultSourceChanged, canApply, appliedTaskIds,
    currentRevision: options.revision, canRetryFailed, retryFailed,
    hasRecoveredResult,recoveredResult,recoveredApplication,recoveredResultError,recoveredPreviewOpen,previewRecoveredResult,canApplyRecovered,applyRecoveredResult,isHistoricalJob,
    currentAppliedStoryboard,inspectJob,inspectAppliedStoryboard,viewCurrentStoryboard,
    continuationState,continuationMessage,canResumeContinuation,canStopContinuation,resumeContinuation,stopContinuation,
    reveal, show, close, refreshQuote, confirm, start, recover, resume, refreshRecent, applyResult, selectModel, selectEffort, setMaxPoints, newRequest };
}
export type StudioAiController = ReturnType<typeof useStudioAi>;
