import { computed, onBeforeUnmount, ref, watch, type Ref } from "vue";
import { creativeApi } from "@/api/creative";
import { assetApi, workApi, workbenchApi } from "@/api/modules";
import { errorMessage, getToken, request } from "@/api/http";
import { assetGenerationOrder } from "@/creation/algorithms";
import { compileAssetDesignPrompt, resolveAssetReferenceIds, assetDesignAspectRatio, type AssetImageRatio } from "@/creation/asset-design";
import { assetImageInputIssue, assetIsLocked, assetWorkflowSignature, assetWorkflowSignatureMatches,assetWorkflowGeneratedResultMatches,hasAssetImage, isUnnamedAssetDraft } from "@/creation/asset-workflow";
import { deduplicateClientOperation } from "@/creation/laoma-queue";
import type { StudioDocument } from "@/creation/studio-document";
import type { CreationAsset, CreationAssetKind } from "@/creation/types";
import type { CanvasCandidate, CreativeHistory } from "@/types/creative";
import type { Asset, AssetDetail, MessageView, PlanDetail, TaskView, Work } from "@/types/content";
import { generationGuardText, unfinishedTask } from "@/utils/generation-guard";
import { definiteStudioSubmissionFailure, readStudioSubmission, studioSubmissionFromQuote, submitStudioPlan, type StudioPlanSubmission } from "@/utils/studio-plan-submission";
import { useStudioResultRecovery } from "./use-studio-result-recovery";

interface AssetPlanInput { expectedRevision: number; title: string; aspectRatio: AssetImageRatio; items: { assetKey: string; prompt: string; referenceAssetIds: number[]; identitySourceKey?: string; aspectRatio: AssetImageRatio }[] }
export interface StudioGenerationTransport {
  recoverResults?: typeof workbenchApi.recoverTaskResults;
  assetPlans?(projectId: number, signal: AbortSignal): Promise<PlanDetail[]>;
  prepare(projectId: number, input: AssetPlanInput, signal: AbortSignal): Promise<PlanDetail>;
  plan(planId: number, signal: AbortSignal): Promise<PlanDetail>;
  messages(projectId: number, signal: AbortSignal): Promise<MessageView[]>;
  history(projectId: number, page: number, signal: AbortSignal): Promise<CreativeHistory>;
  quote: typeof workbenchApi.quote;
  confirm: typeof workbenchApi.confirm;
  saveCandidate?(candidateId: number): Promise<Work>;
  moveWork?(workId: number): Promise<{ id: number }>;
  asset?(assetId: number): Promise<AssetDetail>;
}
export const studioGenerationTransport: StudioGenerationTransport = {
  recoverResults: id=>workbenchApi.recoverTaskResults(id),
  assetPlans: (id, signal) => request(`/api/v1/projects/${id}/studio/asset-plans`, { signal }),
  prepare: (id, body, signal) => request(`/api/v1/projects/${id}/studio/asset-plans`, { method: "POST", body, signal }),
  plan: (id, signal) => workbenchApi.plan(id, signal), messages: (id, signal) => workbenchApi.studioMessages(id, signal),
  history: (id, page, signal) => creativeApi.studioHistory(id, "CANDIDATE", page, signal),
  quote: (id, stage, signal) => workbenchApi.quote(id, stage, signal),
  confirm: (...args) => workbenchApi.confirm(...args),
  saveCandidate: id => workbenchApi.saveCandidate(id), moveWork: id => workApi.move(id), asset: id => assetApi.get(id),
};
export interface StudioGenerationOptions {
  ownerId: Readonly<Ref<number | null>>; projectId: Readonly<Ref<number | null>>;
  document: Readonly<Ref<StudioDocument>>; revision: Readonly<Ref<number>>;
  save(): Promise<boolean>; onError(message: string): void; onChanged?(): unknown;
  transport?: StudioGenerationTransport; pollIntervalMs?: number;
}
export interface StudioAssetFailure {
  assetId:string;planId:number;taskId:number;shotId:number;shotNo:number|null;stepNo:number|null;
  errorCode:string|null;reason:string;taskStatus:string;stepStatus:string;
}
interface Batch {
  planId: number; kind: CreationAssetKind; signature: string; shotToAsset: Record<string, string>;
  phase: "DRAFT" | "AWAITING" | "RUNNING" | "FINISHED"; createdAt: string;
  submission?: StudioPlanSubmission;
  assetSignatures?: Record<string, string>;
  shotNos?: Record<string, number>;
}
const activeStatus = (status: string) => ["QUEUED", "RUNNING", "CANCEL_REQUESTED", "UNKNOWN"].includes(status);
const pendingBatch = (batch: Batch) => batch.phase === "AWAITING" || batch.phase === "RUNNING";
const MAX_BATCHES = 50, MAX_HISTORY_PAGES = 25;
const digest = async (value: string) => [...new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(value)))].map(byte => byte.toString(16).padStart(2, "0")).join("");
function latestTaskSteps(task:TaskView):TaskView["steps"] {
  const latest=new Map<string,TaskView["steps"][number]>();
  for(const step of [...task.steps].sort((a,b)=>a.stepNo-b.stepNo))latest.set(`${step.stepType}:${step.shotNo??`step-${step.stepNo}`}`,step);
  return [...latest.values()];
}

/** 保存并校验设定图方案后直接提交，原请求的确认参数先落盘以支持安全恢复。 */
export function useStudioGeneration(options: StudioGenerationOptions) {
  const api = options.transport || studioGenerationTransport;
  const planId = ref<number | null>(null), confirmOpen = ref(false), busy = ref(false), refreshing = ref(false), error = ref("");
  const batches = ref<Batch[]>([]), candidates = ref<CanvasCandidate[]>([]), storageBlocked = ref(false);
  const taskViews=ref<TaskView[]>([]);
  const adoptingIds = ref<string[]>([]);
  const prepareOperations=new Map<string,Promise<void>>();
  let version = 0, mounted = true, prepareController: AbortController | null = null, resultsController: AbortController | null = null;
  let timer: ReturnType<typeof setTimeout> | undefined, refreshPromise: Promise<boolean> | null = null,readFailures=0;
  const pollingPaused=ref(false);
  const storageKey = computed(() => options.ownerId.value && options.projectId.value ? `vimix.studio.asset-plans.v1:${options.ownerId.value}:${options.projectId.value}` : null);
  const hasPendingSubmission = computed(() => batches.value.some(batch => !!batch.submission));
  const latestBindings=computed(()=>{
    const latest=new Map<string,{batch:Batch;shot:string}>();
    for(const batch of [...batches.value].sort((a,b)=>a.planId-b.planId))for(const [shot,id]of Object.entries(batch.shotToAsset))latest.set(id,{batch,shot});
    return latest;
  });
  const latestTasks=computed(()=>{
    const latest=new Map<number,TaskView>();
    for(const task of taskViews.value){
      if(task.planVersionId===null||task.taskType!=="GENERATE"||task.isDev||task.generationStage&&task.generationStage!=="IMAGES")continue;
      if((latest.get(task.planVersionId)?.id??0)<task.id)latest.set(task.planVersionId,task);
    }
    return latest;
  });
  const adopted=(id:string,batch:Batch)=>options.document.value.assets.some(asset=>asset.id===id&&!!batch.assetSignatures?.[id]
    &&assetWorkflowGeneratedResultMatches(asset,batch.assetSignatures[id]!));
  const availableResults = computed<Record<string, CanvasCandidate>>(() => {
    const output: Record<string, CanvasCandidate> = Object.create(null), mappings = new Map<string, { asset: string; signature: string | undefined }>(batches.value.flatMap(batch => Object.entries(batch.shotToAsset).map(([shot, asset]) => [`${batch.planId}:${shot}`, { asset, signature: batch.assetSignatures?.[asset] }] as const)));
    for (const item of [...candidates.value].sort((a, b) => b.candidateId - a.candidateId)) {
      const mapping = mappings.get(`${item.planVersionId}:${item.shotId}`), asset = mapping?.asset;
      if (asset && latestBindings.value.get(asset)?.batch.planId===item.planVersionId&&options.document.value.assets.some(current => current.id === asset && !assetImageInputIssue(current) && (!mapping.signature || assetWorkflowSignatureMatches(current,mapping.signature)
        ||current.imageCandidateId===item.candidateId&&assetWorkflowGeneratedResultMatches(current,mapping.signature))) && !output[asset] && item.kind === "IMAGE" && !item.isDev
        && ["AVAILABLE", "SAVED"].includes(item.status) && typeof item.previewUrl === "string" && item.previewUrl.trim()
        && (item.status === "SAVED" || !Number.isFinite(Date.parse(item.expiresAt)) || Date.parse(item.expiresAt) > Date.now())) output[asset] = item;
    }
    return output;
  });
  const verifiedResults = computed<Record<string, CanvasCandidate>>(() => Object.fromEntries(Object.entries(availableResults.value)
    .filter(([id, candidate]) => batches.value.some(batch => batch.planId === candidate.planVersionId && !!batch.assetSignatures?.[id]))));
  const generatedImages = computed<Record<string, string>>(() => Object.fromEntries(Object.entries(availableResults.value).map(([id, candidate]) => [id, candidate.previewUrl!])));
  const assetStates=computed(()=>{
    const states=new Map<string,{batch:Batch;shot:string;task:TaskView|undefined;step:TaskView["steps"][number]|undefined;done:boolean;generating:boolean;verifying:boolean;failed:boolean}>();
    for(const [id,{batch,shot}]of latestBindings.value){
      if(!options.document.value.assets.some(asset=>asset.id===id))continue;
      const task=latestTasks.value.get(batch.planId),no=batch.shotNos?.[shot];
      const step=no===undefined?undefined:task?.steps.filter(item=>item.stepType==="IMAGE"&&item.shotNo===no).sort((a,b)=>b.stepNo-a.stepNo)[0];
      const done=!!availableResults.value[id]||adopted(id,batch);
      const status=step?.status??task?.status;
      const generating=!done&&(!!batch.submission||(status?activeStatus(status):pendingBatch(batch))
        ||status==="SUCCEEDED"&&!!task&&activeStatus(task.status));
      const verifying=!done&&(!!batch.submission||status==="UNKNOWN");
      // A succeeded unit whose candidate has not arrived is delivery work, not
      // permission to submit again. Legacy terminal batches still expose gaps.
      const failed=!done&&!generating&&(step?.status==="FAILED"||step?.status==="CANCELLED"||task&&!activeStatus(task.status)||!task&&batch.phase==="FINISHED");
      states.set(id,{batch,shot,task,step,done,generating,verifying,failed:!!failed});
    }
    return states;
  });
  const generatingIds=computed(()=>[...assetStates.value].filter(([,state])=>state.generating).map(([id])=>id));
  const verifyingIds=computed(()=>[...assetStates.value].filter(([,state])=>state.verifying).map(([id])=>id));
  const finishedWithoutResultIds=computed(()=>[...assetStates.value].filter(([,state])=>state.failed).map(([id])=>id));
  const latestFailures=computed<Record<string,StudioAssetFailure>>(()=>{
    const failures:Record<string,StudioAssetFailure>=Object.create(null);
    for(const [id,state]of assetStates.value){
      const {batch,shot,task,step}=state,current=options.document.value.assets.find(asset=>asset.id===id),signature=batch.assetSignatures?.[id];
      if(!state.failed||!task||batch.submission||state.verifying||!current||!signature||!assetWorkflowSignatureMatches(current,signature))continue;
      if(step?step.status!=="FAILED":!["FAILED","PARTIAL"].includes(task.status))continue;
      failures[id]={assetId:id,planId:batch.planId,taskId:task.id,shotId:Number(shot),shotNo:batch.shotNos?.[shot]??null,stepNo:step?.stepNo??null,
        errorCode:step?.errorCode??task.errorCode??null,reason:step?.errorMessage||task.errorMessage||"本项设定图未交付，请查看原任务原因",
        taskStatus:task.status,stepStatus:step?.status??task.status};
    }
    return failures;
  });
  const retryableFailures=computed<Record<string,StudioAssetFailure>>(()=>{
    const retryable:Record<string,StudioAssetFailure>=Object.create(null);
    if(hasPendingSubmission.value||storageBlocked.value||refreshing.value||resultRecovery.blocked.value)return retryable;
    for(const [id,failure]of Object.entries(latestFailures.value)){
      const state=assetStates.value.get(id)!,task=state.task!;
      // Expired/unknown upstream outcomes and backend-exhausted retries never
      // authorize a fresh paid batch. This metadata is advisory, not a submit.
      if(!["FAILED","PARTIAL"].includes(task.status)||!state.step||state.step.status!=="FAILED"
        ||!failure.errorCode||!["MEDIA_NOT_SUBMITTED","PROVIDER_UNAVAILABLE"].includes(failure.errorCode)
        ||task.canRecoverResult||task.recoveryInProgress||latestTaskSteps(task).some(step=>activeStatus(step.status))
        ||/权限|鉴权|认证|余额|积分不足|额度不足|参数|审核|违规|不支持|取消|已停止|auth|forbidden|balance|quota|invalid|moderation|content.?policy|cancel/iu.test(failure.reason))continue;
      retryable[id]=failure;
    }
    return retryable;
  });
  const retryableFailedIds=computed(()=>Object.keys(retryableFailures.value));
  const eligibleRecoveryIds=computed(()=>{
    return new Set([...assetStates.value].filter(([id,state])=>!state.done&&!!state.task
      &&options.document.value.assets.some(asset=>asset.id===id&&(!state.batch.assetSignatures?.[id]||assetWorkflowSignatureMatches(asset,state.batch.assetSignatures[id]!))))
      .map(([,state])=>state.task!.id));
  });
  const resultRecovery=useStudioResultRecovery({ownerId:options.ownerId,projectId:options.projectId,ready:computed(()=>!!options.ownerId.value&&!!options.projectId.value),
    tasks:taskViews,eligibleTaskIds:eligibleRecoveryIds,mediaLabel:"设定图",onError:report,
    refresh:async()=>{if(!await refreshResults())throw Error("设定图找回进度暂不可读取");},
    ...(api.recoverResults?{transport:{recover:api.recoverResults}}:{})});
  async function recoverMissingResults(automatic=false):Promise<boolean>{
    const check=current();if(busy.value||storageBlocked.value)return false;
    if(!await refreshResults()||!check())return false;
    return automatic?resultRecovery.attemptAutomatic():resultRecovery.recover();
  }
  const resultStatus=computed(()=>resultRecovery.running.value?resultRecovery.status.value:verifyingIds.value.length
    ?`${verifyingIds.value.length} 项设定图结果待核实，尚不能确认是否已受理或交付；继续核实原任务，不重复提交。`
    :finishedWithoutResultIds.value.length?`${finishedWithoutResultIds.value.length} 项设定图未交付，已完成的设定保留，可重试未完成项。`:"");
  const current = () => {
    const captured = version, owner = options.ownerId.value, project = options.projectId.value, token = getToken();
    return () => mounted && version === captured && owner === options.ownerId.value && project === options.projectId.value && token === getToken();
  };
  function report(message: string) { error.value = message; options.onError(message); }
  function stopTimer() { if (timer) clearTimeout(timer); timer = undefined; }
  function persist(): boolean {
    if (!storageKey.value) return false;
    try { localStorage.setItem(storageKey.value, JSON.stringify({ batches: batches.value.slice(-MAX_BATCHES) })); return true; }
    catch { storageBlocked.value = true; report("无法保存设定图生成记录，请先恢复本机存储后重试。"); return false; }
  }
  function restore() {
    if (!storageKey.value) return;
    try {
      const raw = localStorage.getItem(storageKey.value); if (!raw) return;
      const data = JSON.parse(raw) as { batches: Batch[] };
      if (!Array.isArray(data.batches) || data.batches.length > MAX_BATCHES || data.batches.some(batch => !Number.isSafeInteger(batch.planId) || batch.planId <= 0
        || !["character", "scene", "prop"].includes(batch.kind) || !["DRAFT", "AWAITING", "RUNNING", "FINISHED"].includes(batch.phase)
        || !/^[0-9a-f]{64}$/.test(batch.signature) || typeof batch.createdAt !== "string" || !batch.shotToAsset || typeof batch.shotToAsset !== "object"
        || Array.isArray(batch.shotToAsset) || !Object.keys(batch.shotToAsset).length || Object.keys(batch.shotToAsset).length > 300
        || Object.entries(batch.shotToAsset).some(([shot, asset]) => !/^[1-9]\d*$/.test(shot) || typeof asset !== "string" || !asset || asset.length > 100)
        || batch.assetSignatures !== undefined && (!batch.assetSignatures || typeof batch.assetSignatures !== "object" || Array.isArray(batch.assetSignatures)
          || Object.keys(batch.assetSignatures).length !== Object.values(batch.shotToAsset).length || Object.values(batch.shotToAsset).some(id => typeof batch.assetSignatures![id] !== "string"))
        || batch.shotNos!==undefined&&(!batch.shotNos||typeof batch.shotNos!=="object"||Array.isArray(batch.shotNos)||Object.keys(batch.shotNos).length!==Object.keys(batch.shotToAsset).length||Object.keys(batch.shotToAsset).some(shot=>!Number.isSafeInteger(batch.shotNos![shot])||batch.shotNos![shot]!<1))
        || batch.submission !== undefined && (!readStudioSubmission(batch.submission) || batch.submission.planId !== batch.planId || batch.submission.stage !== "IMAGES"))) throw Error("invalid mapping");
      batches.value = data.batches; planId.value = data.batches.at(-1)?.planId || null;
    } catch { storageBlocked.value = true; report("本机设定图生成记录无法读取。请先核实原项目任务，原记录已保留，暂不准备重复批次。"); }
  }
  function tasksFrom(messages: MessageView[]): { task: TaskView; createdAt: string }[] {
    const unique = new Map<number, { task: TaskView; createdAt: string }>();
    for (const message of messages) for (const task of [message.task, message.chatTask]) if (task) unique.set(task.id, { task, createdAt: message.createdAt });
    return [...unique.values()];
  }
  function reconcile(messages: MessageView[]) {
    const tasks = tasksFrom(messages);
    taskViews.value=tasks.map(row=>row.task);
    batches.value = batches.value.map(batch => {
      const matching = tasks.filter(row => row.task.planVersionId === batch.planId && row.task.taskType==="GENERATE"&&!row.task.isDev
        &&(!row.task.generationStage||row.task.generationStage==="IMAGES")).sort((a,b)=>b.task.id-a.task.id);
      if (!matching.length) return batch;
      return { ...batch, submission: undefined, phase: activeStatus(matching[0]!.task.status) ? "RUNNING" : "FINISHED" };
    });
    if (batches.value.length && !storageBlocked.value) persist();
    return tasks.flatMap(({ task, createdAt }) => task.candidates.map(item => ({ candidateId: item.id, kind: item.kind, title: item.title, status: item.status,
      taskStatus: task.status, planVersionId: item.planVersionId, shotId: item.shotId, shotNo: item.shotNo, previewUrl: item.url,
      thumbnailUrl: item.kind === "IMAGE" ? item.url : null, textContent: null, generatedAt: createdAt, expiresAt: item.expiresAt,
      selectedForCompose: item.selectedForCompose, selectedForVideo: item.selectedForVideo, canRestore: item.canRestore,
      restoreUnavailableReason: item.restoreUnavailableReason, isDev: item.isDev || task.isDev } satisfies CanvasCandidate)));
  }
  function hydrateAssetPlans(plans: PlanDetail[], projectId: number): void {
    if (storageBlocked.value) return;
    let changed=false;
    for (const plan of plans) {
      const previous=batches.value.find(batch=>batch.planId===plan.plan.id);
      if(previous&&!previous.shotNos){
        previous.shotNos=Object.fromEntries(plan.shots.filter(shot=>previous.shotToAsset[String(shot.id)]).map(shot=>[String(shot.id),shot.shotNo]));changed=true;
      }
      if (plan.plan.projectId!==projectId || plan.plan.outputKind!=="IMAGE"
        || previous&&Object.keys(previous.assetSignatures??{}).length>0&&Object.values(previous.assetSignatures??{}).every(value=>value.includes('"mainReferenceAssetId"'))) continue;
      const shotToAsset:Record<string,string>={},assetSignatures:Record<string,string>={};
      for (const shot of plan.shots) {
        const item=plan.studioAssetItems?.[String(shot.id)];
        let asset=options.document.value.assets.find(asset=>asset.id===item?.assetKey);
        if(item&&!asset){
          const same=options.document.value.assets.filter(current=>{
            if(assetImageInputIssue(current)||assetIsLocked(current)||["UPLOAD","LIBRARY"].includes(current.imageSource??""))return false;
            try{return compileAssetDesignPrompt(current,options.document.value.assets,options.document.value.settings.visualStyle)===shot.prompt
              &&JSON.stringify(resolveAssetReferenceIds(current,options.document.value.assets).sort((a,b)=>a-b))===JSON.stringify([...(plan.shotAssets[String(shot.id)]??[])].sort((a,b)=>a-b));}catch{return false;}
          });
          // Legacy re-identification can change local IDs. Recover only one exact, owned input match.
          if(same.length===1)asset=same[0];
        }
        if (!item || !asset || assetImageInputIssue(asset) || assetIsLocked(asset) || ["UPLOAD","LIBRARY"].includes(asset.imageSource??"")) continue;
        try {
          const reference=resolveAssetReferenceIds(item.identitySourceShotId ? {...asset,identityId:undefined} : asset,options.document.value.assets);
          const bound=plan.shotAssets[String(shot.id)]??[];
          if (compileAssetDesignPrompt(asset,options.document.value.assets,options.document.value.settings.visualStyle)!==shot.prompt
            || JSON.stringify([...reference].sort((a,b)=>a-b))!==JSON.stringify([...bound].sort((a,b)=>a-b))) continue;
          shotToAsset[String(shot.id)]=asset.id;assetSignatures[asset.id]=assetWorkflowSignature(asset);
        } catch { /* Changed or incomplete definitions keep their original result without applying it. */ }
      }
      const first=options.document.value.assets.find(asset=>asset.id===Object.values(shotToAsset)[0]);
      if (!first) continue;
      batches.value=batches.value.filter(batch=>batch.planId!==plan.plan.id);
      batches.value.push({planId:plan.plan.id,kind:first.kind,signature:"0".repeat(64),shotToAsset,assetSignatures,
        shotNos:Object.fromEntries(plan.shots.filter(shot=>shotToAsset[String(shot.id)]).map(shot=>[String(shot.id),shot.shotNo])),
        phase:plan.plan.status==="DRAFT"?"DRAFT":"AWAITING",createdAt:plan.plan.createdAt??new Date().toISOString()});
      changed=true;
    }
    if (changed) { batches.value=batches.value.sort((a,b)=>a.planId-b.planId).slice(-MAX_BATCHES);persist(); }
  }
  function schedule() {
    stopTimer(); const interval = options.pollIntervalMs ?? 3000;
    if (interval > 0 && !pollingPaused.value && generatingIds.value.length) timer = setTimeout(() => { void refreshResults(true); }, interval);
  }
  async function refreshResults(automatic=false): Promise<boolean> {
    if (!options.projectId.value || !options.ownerId.value) return false;
    if (refreshPromise) return refreshPromise;
    if(!automatic&&pollingPaused.value){pollingPaused.value=false;readFailures=0;}
    const check = current(), id = options.projectId.value;
    resultsController?.abort(); resultsController = new AbortController(); const signal = resultsController.signal; refreshing.value = true;
    const work = (async () => {
      let ready = false,readSucceeded=false;
      try {
        if (api.assetPlans) {
          const plans=await api.assetPlans(id,signal);
          if (!check() || signal.aborted) return false;
          hydrateAssetPlans(plans,id);
        }
        const [taskResult, firstPage] = await Promise.allSettled([api.messages(id, signal), api.history(id, 1, signal)]);
        if (!check() || signal.aborted) return false;
        let rows: CanvasCandidate[] = [];
        if (taskResult.status === "fulfilled") { rows = reconcile(taskResult.value); ready = true; }
        else report(`原任务状态读取失败：${errorMessage(taskResult.reason)}`);
        if (firstPage.status === "fulfilled") {
          let page = firstPage.value; rows.push(...page.candidates);
          const targets = new Set(batches.value.filter(batch => batch.phase !== "DRAFT").flatMap(batch => Object.keys(batch.shotToAsset).map(shot => `${batch.planId}:${shot}`)));
          for (let next = 2; next <= MAX_HISTORY_PAGES && (next - 1) * 12 < page.total && targets.size; next++) {
            const seen = new Set(rows.map(item => `${item.planVersionId}:${item.shotId}`));
            if ([...targets].every(target => seen.has(target))) break;
            page = await api.history(id, next, signal);
            if (!check() || signal.aborted) return false;
            rows.push(...page.candidates);
            if (!page.candidates.length) break;
          }
        } else report(`生成结果读取失败：${errorMessage(firstPage.reason)}`);
        if (!check() || signal.aborted) return false;
        const unique = new Map<number, CanvasCandidate>();
        // The current history projection is authoritative when both sources include a candidate.
        rows.forEach(item => unique.set(item.candidateId, { ...item, isDev: item.isDev || unique.get(item.candidateId)?.isDev === true })); candidates.value = [...unique.values()];
        readSucceeded=ready;return ready;
      } catch (cause) { if (check() && !signal.aborted) report(errorMessage(cause)); return false; }
      finally { if (check()) {
        refreshing.value = false;
        if(readSucceeded)readFailures=0;
        else if(++readFailures>=3){pollingPaused.value=true;report("设定图任务状态连续读取失败，自动刷新已暂停，请手动核实原请求。");}
        schedule();
      } }
    })();
    refreshPromise = work;
    try { return await work; } finally { if (refreshPromise === work) refreshPromise = null; }
  }
  function compile(selectedIds: string[]) {
    const all = options.document.value.assets, requested = selectedIds.map(id => all.find(asset => asset.id === id));
    if (requested.some(asset => !asset)) throw Error("部分设定已从当前草稿移除，请重新选择");
    const selected = requested as CreationAsset[], kind = selected[0]!.kind;
    if (selected.some(assetIsLocked)) throw Error("已固定的设定需先解锁，再重新生成图片");
    const dependency = new Map<string, CreationAsset>();
    const selectedSet=new Set(selectedIds);
    const include = (asset: CreationAsset) => {
      if (dependency.has(asset.id)) return;
      if (assetIsLocked(asset)) throw Error("已固定的设定需先解锁，再重新生成图片");
      dependency.set(asset.id,asset);
      if (asset.identityId) {
        const parent=all.find(item=>item.id===asset.identityId);
        if (!parent || parent.identityId || parent.id===asset.id || parent.kind!=="character" || asset.kind!=="character" || isUnnamedAssetDraft(parent)) throw Error(`${asset.name}的主角色关联无效`);
        if (selectedSet.has(parent.id) || !hasAssetImage(parent)) include(parent);
      }
    };
    selected.forEach(include);
    const ordering=new Map(dependency);
    dependency.forEach(asset=>{ if(asset.identityId && !ordering.has(asset.identityId)) ordering.set(asset.identityId,all.find(item=>item.id===asset.identityId)!); });
    const ordered = assetGenerationOrder([...ordering.values()]).filter(asset=>dependency.has(asset.id));
    const items = ordered.map(asset => {
      const issue = assetImageInputIssue(asset);
      if (issue) throw Error(issue);
      const identitySourceKey=asset.identityId && dependency.has(asset.identityId) ? asset.identityId : undefined;
      const referenceAssetIds = resolveAssetReferenceIds(identitySourceKey ? { ...asset,identityId:undefined } : asset, all);
      const prompt = compileAssetDesignPrompt(asset, all, options.document.value.settings.visualStyle);
      if (!prompt.trim() || prompt.length > 4000) throw Error(`${asset.name}的完整提示词需在1至4000字之间，请缩短描述或风格要求`);
      return { assetKey: asset.id, prompt, referenceAssetIds, identitySourceKey,
        aspectRatio: assetDesignAspectRatio(asset) };
    });
    return { kind, items, aspectRatio: items[0]!.aspectRatio };
  }
  function verifyPlan(plan: PlanDetail, id: number, input: ReturnType<typeof compile>) {
    if (plan.plan.projectId !== id || plan.plan.outputKind !== "IMAGE" || plan.plan.status !== "DRAFT" || !Number.isSafeInteger(plan.plan.id) || plan.plan.id <= 0
      || plan.shots.length !== input.items.length || String(plan.plan.aspectRatio) !== input.aspectRatio
      || new Set(plan.shots.map(shot => shot.id)).size !== plan.shots.length
      || plan.shots.some((shot, index) => !Number.isSafeInteger(shot.id) || shot.id <= 0 || shot.shotNo !== index + 1 || shot.planVersionId !== plan.plan.id
        || shot.prompt !== input.items[index]!.prompt || JSON.stringify([...(plan.shotAssets[String(shot.id)] || [])].sort((a,b) => a-b)) !== JSON.stringify([...input.items[index]!.referenceAssetIds].sort((a,b) => a-b))
        || !!plan.studioAssetItems && (plan.studioAssetItems[String(shot.id)]?.assetKey!==input.items[index]!.assetKey
          || plan.studioAssetItems[String(shot.id)]?.aspectRatio!==input.items[index]!.aspectRatio
          || plan.studioAssetItems[String(shot.id)]?.identitySourceShotId!==(input.items[index]!.identitySourceKey
            ? plan.shots[input.items.findIndex(item=>item.assetKey===input.items[index]!.identitySourceKey)]?.id : null))
        || !!input.items[index]!.identitySourceKey && !plan.studioAssetItems))
      throw Error("返回的设定图方案与本次项目、提示词或素材对应不一致，请重新核实");
  }
  async function submitFrozen(batch: Batch, check: () => boolean): Promise<void> {
    const submission = batch.submission;
    if (!submission || !check()) return;
    try {
      await submitStudioPlan(submission, api.confirm);
    } catch (cause) {
      const saved = check() ? batches.value.find(item => item.planId === batch.planId) : undefined;
      // 手动刷新可能先于 POST 响应读到真实任务；投影已确认受理时，不把迟到的断线当作重新生成提示。
      const observed = saved && !saved.submission && ["RUNNING", "FINISHED"].includes(saved.phase);
      if (!observed) {
        if (saved && definiteStudioSubmissionFailure(cause)) { saved.submission = undefined; saved.phase = "DRAFT"; persist(); }
        throw cause;
      }
    }
    if (!check()) return;
    const saved = batches.value.find(item => item.planId === batch.planId);
    if (saved) {
      saved.submission = undefined;
      if (!["RUNNING", "FINISHED"].includes(saved.phase)) saved.phase = "AWAITING";
      persist();
    }
    Promise.resolve().then(() => { if (check()) return options.onChanged?.(); }).catch(cause => { if (check()) report(errorMessage(cause)); });
    void refreshResults();
  }
  async function startBatch(batch: Batch, sameInput: () => boolean, check: () => boolean, signal: AbortSignal): Promise<void> {
    const quote = await api.quote(batch.planId, "IMAGES", signal);
    if (!check() || signal.aborted) return;
    if (!sameInput()) throw Error("设定已变化，请按当前内容重新生成");
    const submission = studioSubmissionFromQuote(quote, batch.planId, "IMAGES");
    const saved = batches.value.find(item => item.planId === batch.planId);
    if (!saved) throw Error("设定图生成记录已变化，请重试");
    saved.submission = submission; saved.phase = "AWAITING";
    if (!persist() || !check() || signal.aborted) return;
    await submitFrozen(saved, check);
  }
  async function retryPendingSubmission(): Promise<void> {
    if (busy.value || storageBlocked.value || !hasPendingSubmission.value || !options.projectId.value || !options.ownerId.value) return;
    const check = current(), id = options.projectId.value;
    busy.value = true; error.value = ""; prepareController?.abort(); prepareController = new AbortController(); const signal = prepareController.signal;
    try {
      const messages = await api.messages(id, signal);
      if (!check() || signal.aborted) return;
      reconcile(messages);
      if(resultRecovery.available.value)throw Error("原设定图有可核实的上游结果，请先核实并找回原设定图。");
      if (storageBlocked.value) throw Error("本机生成记录暂不可保存，请恢复存储后重试");
      const unfinished = unfinishedTask(messages);
      if (unfinished) throw Error(generationGuardText(unfinished));
      const pending = batches.value.find(batch => !!batch.submission);
      if (pending) await submitFrozen(pending, check);
      else void refreshResults();
    } catch (cause) { if (check() && !signal.aborted) report(errorMessage(cause)); }
    finally { if (check()) { busy.value = false; schedule(); } }
  }
  function prepare(assets: CreationAsset[]): Promise<void> {
    const key=Array.isArray(assets) ? assets.map(asset=>`${asset?.kind}:${asset?.id}`).join("|") : "invalid";
    return deduplicateClientOperation(prepareOperations,key,()=>prepareBatch(assets));
  }
  async function prepareBatch(assets: CreationAsset[]): Promise<void> {
    if (busy.value || confirmOpen.value) return;
    const check = current(), id = options.projectId.value;
    if (!options.ownerId.value || !id) { report("请先创建并保存项目，再批量生成设定图"); return; }
    if (!Array.isArray(assets) || !assets.length || assets.length > 300 || assets.some(asset => !asset || typeof asset.id !== "string" || !asset.id || asset.id.length > 100)
      || new Set(assets.map(asset => asset.id)).size !== assets.length) { report("每批请选择1至300个不重复的有效设定"); return; }
    if (storageBlocked.value) { report("请先处理本机生成记录，避免丢失原任务对应关系"); return; }
    busy.value = true; error.value = ""; prepareController?.abort(); prepareController = new AbortController(); const signal = prepareController.signal;
    try {
      const ids = assets.map(asset => asset.id), input = compile(ids), snapshot = JSON.stringify(input), signature = await digest(snapshot);
      if (!check()) return;
      const messages = await api.messages(id, signal);
      if (!check() || signal.aborted) return;
      reconcile(messages);
      if (storageBlocked.value) throw Error("本机生成记录暂不可保存，请恢复存储后重试");
      const unfinished = unfinishedTask(messages);
      if (unfinished) throw Error(generationGuardText(unfinished));
      const pending = batches.value.find(batch => !!batch.submission);
      if (pending) {
        if (pending.signature !== signature) throw Error("原设定图请求仍待核实，请先核实原请求后再生成新设定");
        await submitFrozen(pending, check); return;
      }
      if (batches.value.some(pendingBatch)) throw Error("原设定图批次已确认，任务结果仍待核实，请先刷新或查看原任务，暂不准备重复批次");
      if (JSON.stringify(compile(ids)) !== snapshot) throw Error("读取任务期间设定已变化，请按当前设定重新生成");
      const prior = batches.value.findLast(batch => batch.signature === signature && batch.phase === "DRAFT");
      if (prior) {
        const plan = await api.plan(prior.planId, signal); if (!check() || signal.aborted) return;
        if (plan.plan.status === "DRAFT") { verifyPlan(plan, id, input); if (JSON.stringify(compile(ids)) !== snapshot) throw Error("设定已变化，请重新生成"); planId.value = plan.plan.id; await startBatch(prior, () => JSON.stringify(compile(ids)) === snapshot, check, signal); return; }
      }
      if (!await options.save()) throw Error("当前草稿尚未保存，请解决同步问题后再生成");
      if (!check() || signal.aborted) return;
      if (JSON.stringify(compile(ids)) !== snapshot) throw Error("保存期间设定已变化，请按当前内容重新生成");
      const selectedAssets = input.items.map(item => options.document.value.assets.find(asset => asset.id === item.assetKey)!);
      const counts = (["character","scene","prop"] as const).map(kind => {
        const count = selectedAssets.filter(asset => asset.kind === kind).length;
        return count ? ({character:"角色",scene:"场景",prop:"物品"}[kind] + count) : "";
      }).filter(Boolean).join(" / ");
      const title = ("设定图 · " + counts + " · " + selectedAssets.map(asset => asset.name).join("、")).slice(0,100);
      const plan = await api.prepare(id, { items: input.items, aspectRatio: input.aspectRatio, title, expectedRevision: options.revision.value }, signal);
      if (!check() || signal.aborted) return; verifyPlan(plan, id, input);
      const batch: Batch = { planId: plan.plan.id, kind: input.kind, signature, phase: "DRAFT", createdAt: new Date().toISOString(),
        assetSignatures: Object.fromEntries(input.items.map(item => [item.assetKey, assetWorkflowSignature(options.document.value.assets.find(asset => asset.id === item.assetKey)!)])),
        shotToAsset: Object.fromEntries(plan.shots.map((shot, index) => [String(shot.id), input.items[index]!.assetKey])),shotNos:Object.fromEntries(plan.shots.map(shot=>[String(shot.id),shot.shotNo])) };
      batches.value = [...batches.value.filter(old => old.planId !== batch.planId), batch].slice(-MAX_BATCHES); planId.value = plan.plan.id;
      if (!persist()) return;
      if (JSON.stringify(compile(ids)) !== snapshot) throw Error("准备期间设定已改变，方案已保留，请按当前设定重新生成");
      await startBatch(batch, () => JSON.stringify(compile(ids)) === snapshot, check, signal);
    } catch (cause) { if (check() && !signal.aborted) report(errorMessage(cause)); }
    finally { if (check()) { busy.value = false; schedule(); } }
  }
  function confirmed(): void {
    const batch = batches.value.find(item => item.planId === planId.value); if (!batch || !options.projectId.value) return;
    confirmOpen.value = false;
    if (batch.phase === "DRAFT") {
      batch.phase = "AWAITING"; persist();
      const check = current(); Promise.resolve(options.onChanged?.()).catch(cause => { if (check()) report(errorMessage(cause)); });
    }
    void refreshResults();
  }
  async function adoptResult(asset: CreationAsset): Promise<Asset | null> {
    if (adoptingIds.value.includes(asset.id) || !options.projectId.value || !options.ownerId.value) return null;
    const check = current(), project = options.projectId.value;
    const target = options.document.value.assets.find(item => item.id === asset.id && item.kind === asset.kind);
    const intended = availableResults.value[asset.id];
    if (!target || !intended) { report("该设定尚无可固定的真实生成图片，请先查看生成结果"); return null; }
    if (assetIsLocked(target)) { report("该设定已固定，请先解锁再替换图片"); return null; }
    const reference = { assetId: target.assetId, imageUrl: target.imageUrl };
    const sameTarget = () => {
      const now = options.document.value.assets.find(item => item.id === asset.id && item.kind === asset.kind);
      return !!now && !assetIsLocked(now) && now.assetId === reference.assetId && now.imageUrl === reference.imageUrl;
    };
    adoptingIds.value = [...adoptingIds.value, asset.id]; error.value = "";
    try {
      if (!await refreshResults()) throw Error("请先核实本项目的原任务与候选状态，再固定设定图");
      if (!check()) return null;
      const candidate = availableResults.value[asset.id];
      if (!sameTarget()) throw Error("该设定的参考素材已变化，请按当前设定重新确认");
      if (!candidate || candidate.candidateId !== intended.candidateId || candidate.planVersionId !== intended.planVersionId || candidate.shotId !== intended.shotId
        || candidate.previewUrl !== intended.previewUrl) throw Error("生成结果已变化，请重新查看成品图后确认");
      const expires = Date.parse(candidate.expiresAt);
      if (!Number.isSafeInteger(candidate.candidateId) || candidate.candidateId <= 0 || candidate.isDev !== false || candidate.kind !== "IMAGE"
        || !["AVAILABLE", "SAVED"].includes(candidate.status) || candidate.status !== "SAVED" && (!Number.isFinite(expires) || expires <= Date.now()))
        throw Error("该候选已过期或不可用，不能固定为后续参考，请从作品库或素材库核实");
      const work = await (api.saveCandidate || workbenchApi.saveCandidate)(candidate.candidateId);
      if (!check()) return null;
      if (!sameTarget()) throw Error("设定参考已在操作期间更新，结果已保存，请重新确认使用");
      if (!work || !Number.isSafeInteger(work.id) || work.id <= 0 || work.workType !== "IMAGE" || work.isDev !== false || work.projectId !== project)
        throw Error("保存的作品与当前项目图片不一致，原设定参考未更改");
      candidates.value = candidates.value.map(item => item.candidateId === candidate.candidateId ? { ...item, status: "SAVED" } : item);
      // A previous successful move may have lost its response; reuse that real asset instead of moving twice.
      const moved = work.status === "MOVED" ? { id: work.movedAssetId } : await (api.moveWork || workApi.move)(work.id);
      if (!check()) return null;
      if (!sameTarget()) throw Error("设定参考已在操作期间更新，图片已移入素材库，请重新确认使用");
      if (!moved || typeof moved.id !== "number" || !Number.isSafeInteger(moved.id) || moved.id <= 0) throw Error("素材库未返回有效素材编号，原设定参考未更改");
      const detail = await (api.asset || assetApi.get)(moved.id);
      if (!check()) return null;
      if (!sameTarget()) throw Error("设定参考已在操作期间更新，图片已移入素材库，请重新确认使用");
      if (!detail?.asset || detail.asset.id !== moved.id || detail.asset.assetType !== "IMAGE" || typeof detail.asset.url !== "string" || !detail.asset.url.trim())
        throw Error("素材库未返回可用图片地址，原设定参考未更改");
      Promise.resolve(options.onChanged?.()).catch(cause => { if (check()) report(errorMessage(cause)); });
      return detail.asset;
    } catch (cause) { if (check()) report(errorMessage(cause)); return null; }
    finally { if (check()) adoptingIds.value = adoptingIds.value.filter(id => id !== asset.id); }
  }
  watch([options.ownerId, options.projectId], () => {
    version++; stopTimer(); prepareController?.abort(); resultsController?.abort(); refreshPromise = null;
    planId.value = null; confirmOpen.value = false; busy.value = false; refreshing.value = false; error.value = "";readFailures=0;pollingPaused.value=false;
    batches.value = []; candidates.value = [];taskViews.value=[]; adoptingIds.value = []; storageBlocked.value = false; restore();
    if (batches.value.length || api.assetPlans) void refreshResults();
  }, { immediate: true });
  watch(()=>options.document.value.assets.map(asset=>asset.id).join("|"),async()=>{const check=current();if(refreshPromise)await refreshPromise;if(check()&&api.assetPlans)void refreshResults();});
  onBeforeUnmount(() => { mounted = false; version++; stopTimer(); prepareController?.abort(); resultsController?.abort(); });
  return { planId, confirmOpen, generatingIds, verifyingIds, latestFailures,retryableFailures,retryableFailedIds,resultStatus,generatedImages, availableResults, verifiedResults, finishedWithoutResultIds, adoptingIds, busy, refreshing, error, prepare, confirmed, hasPendingSubmission, retryPendingSubmission, refreshResults, adoptResult,
    recoverable:resultRecovery.available,recovering:resultRecovery.running,recoveryBlocked:resultRecovery.blocked,recoverMissingResults,pollingPaused };
}
