import { computed, onScopeDispose, ref, watch, type Ref } from "vue";
import { assetApi, workApi, workbenchApi } from "@/api/modules";
import { creativeApi } from "@/api/creative";
import { errorMessage, getToken, http } from "@/api/http";
import { mediaStudioApi, type MediaPlanInput } from "@/components/studio/use-media-studio";
import { canCarryPreviousTail, compileFirstFramePrompt, compileShotPrompt, resolveShotAssets } from "@/creation/algorithms";
import { canUseOriginalTail, videoSettings } from "@/creation/laoma-video-settings";
import { originalProjectionCurrent, originalShot } from "@/creation/original-storyboard-state";
import { studioVideoInput } from "@/creation/studio-video-input";
import { candidateLinkKey, checkedCandidateLinks, studioCandidateLinks, usableStudioCandidate, type StudioCandidateLink, type StudioCandidateLinkResult, type StudioMediaSelection } from "@/creation/studio-candidate-links";
import type { StudioDocument } from "@/creation/studio-document";
import type { CreationShot } from "@/creation/types";
import type { Asset, AssetDetail, MessageView, PlanDetail, Work } from "@/types/content";
import type { CanvasCandidate, CreativeHistory } from "@/types/creative";
import { unfinishedTask, generationGuardText } from "@/utils/generation-guard";
import { definiteStudioSubmissionFailure, readStudioSubmission, studioSubmissionFromQuote, submitStudioPlan, type StudioPlanSubmission } from "@/utils/studio-plan-submission";
import { useStudioResultRecovery } from "./use-studio-result-recovery";
import type { TaskView, TaskResultRecovery } from "@/types/content";

export interface ShotGenerationTransport {
  recoverResults?(taskId:number):Promise<TaskResultRecovery>;
  resolveLinks?(projectId: number, items: StudioCandidateLink[]): Promise<StudioCandidateLinkResult[]>;
  prepareBatch?(projectId: number, input: { title: string; items: MediaPlanInput[]; expectedRevision?: number }): Promise<PlanDetail>;
  stopSubmissions?(projectId: number, taskId: number): Promise<unknown>;
  prepare: typeof mediaStudioApi.prepare; quote: typeof workbenchApi.quote; confirm: typeof workbenchApi.confirm;
  messages(id: number): Promise<MessageView[]>; history(id: number, page: number): Promise<CreativeHistory>;
  saveCandidate(id: number): Promise<Work>; move(id: number): Promise<{ id: number }>; asset(id: number): Promise<AssetDetail>;
  tailFrame?(projectId:number,input:{candidateId:number;aspectRatio:string}):Promise<AssetDetail>;
}
export interface ShotGenerationOptions {
  ownerId: Readonly<Ref<number | null>>; projectId: Readonly<Ref<number | null>>; document: Ref<StudioDocument>;
  ready: Readonly<Ref<boolean>>; maxDurationSeconds: Readonly<Ref<number | undefined>>;
  revision?: Readonly<Ref<number>>;
  save(): Promise<boolean>; onError?(message: string): void; onErrorCleared?(previous: string): void; onChanged?(): unknown;
  transport?: ShotGenerationTransport; pollIntervalMs?: number; maxPolls?: number;
  externalVideos?():Record<string,CanvasCandidate>;
}
type Stage = "image" | "video";
type SemanticVersion = 1 | 2;
interface Run { shotId: string; stage: Stage; signature: string; semanticVersion?: 2; planId: number; backendShotId: number; candidateId?: number; videoInput?: string;
  phase: "PREPARED" | "SUBMITTED" | "DONE" | "FAILED"; createdAt: number; submission?: StudioPlanSubmission; error?: string }
interface Queue { stage: Stage; shotIds: string[]; skipExisting: boolean; index: number; semanticVersion?: 2; videoInput?: string; batched?: boolean; batchPlanId?: number; batchTaskId?: number; signatures?:Record<string,string>; firstFrames?:Record<string,number|null>;previousVideos?:Record<string,number|null> }
const MAX_RUN_RECORDS = 2000; // 300 current shots × two media kinds, plus unresolved and prior revisions.
const active = (status: string) => ["QUEUED", "RUNNING", "CANCEL_REQUESTED", "UNKNOWN"].includes(status);
const hash = async (text: string) => [...new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(text)))].map(byte => byte.toString(16).padStart(2, "0")).join("");
const serialise = (value: unknown, version: SemanticVersion) => version === 1 ? JSON.stringify(value) : JSON.stringify(value, (_key, item: unknown) =>
  item && typeof item === "object" && !Array.isArray(item) ? Object.fromEntries(Object.keys(item).sort().map(key => [key, (item as Record<string, unknown>)[key]])) : item);
const videoInputFor = (value: unknown, version: SemanticVersion) => serialise(videoSettings(value),version);
const signatureKey = (shotId: string, version: SemanticVersion) => `${version}:${shotId}`;
const clean = (shot: CreationShot) => {
  const { title: _title, imageUrl: _image, videoUrl: _video, imageCandidateId: _ic, videoCandidateId: _vc,
    firstFrameAssetId: _frame, firstFrameUrl: _fu, firstFrameSignature: _fs, firstFrameSignatureVersion:_fv, firstFrameSource:_source,firstFrameSourceCandidateId:_sourceCandidate,...input } = shot;
  return input;
};
function semantic(document: StudioDocument, shotId: string, version: SemanticVersion): string {
  const index = document.shots.findIndex(shot => shot.id === shotId); if (index < 0) throw Error("本镜头已移除");
  let first = index; while (first > 0 && document.shots[first]?.transition === "continue") first--;
  return serialise({ script: document.script, source: document.storyboardSourceScript, ratio: document.settings.aspectRatio,
    style: document.settings.visualStyle, chain: document.shots.slice(first, index + 1).map(shot => ({ shot: clean(shot),
      prompt: compileShotPrompt(shot, document.assets, document.settings.visualStyle), refs: resolveShotAssets(shot, document.assets).map(item => item.assetId) })) },version);
}
async function frameCurrent(document: StudioDocument, shot: CreationShot): Promise<boolean> {
  return !!shot.firstFrameAssetId && shot.firstFrameSignature === await hash(semantic(document,shot.id,shot.firstFrameSignatureVersion ?? 1));
}
export function studioUsesPreviousTail(document: StudioDocument, shotId: string): boolean {
  const index = document.shots.findIndex(shot => shot.id === shotId), shot = document.shots[index], previous = document.shots[index - 1];
  if (!shot || !previous) return false;
  const settings = videoSettings(document.settings.video);
  if (!settings.carryTail || settings.referenceMode === "text") return false;
  if (originalProjectionCurrent(document)) {
    const raw = originalShot(document.originalStoryboard, shotId);
    return !!raw && canUseOriginalTail(originalShot(document.originalStoryboard, previous.id), raw);
  }
  return canCarryPreviousTail(previous, { ...shot, transition: "continue" });
}
const usesTail=studioUsesPreviousTail;
const api: ShotGenerationTransport = { resolveLinks:studioCandidateLinks, prepareBatch: (id,input)=>http.post(`/api/v1/projects/${id}/studio/media-plans`,input), stopSubmissions:(id,taskId)=>http.post(`/api/v1/projects/${id}/studio/generations/${taskId}/stop-submissions`,{}), prepare: (...args) => mediaStudioApi.prepare(...args), quote: (...args) => workbenchApi.quote(...args), confirm: (...args) => workbenchApi.confirm(...args),
  recoverResults: taskId=>workbenchApi.recoverTaskResults(taskId),
  messages: id => workbenchApi.studioMessages(id), history: (id, page) => creativeApi.studioHistory(id, "CANDIDATE", page),
  tailFrame:(id,input)=>http.post(`/api/v1/projects/${id}/studio/tail-frame`,input),
  saveCandidate: id => workbenchApi.saveCandidate(id), move: id => workApi.move(id), asset: id => assetApi.get(id) };

/** Durable per-shot execution. A video consumes a controlled first-frame asset, never a preview URL. */
export function useStudioShotGeneration(options: ShotGenerationOptions) {
  const transport = options.transport ?? api;
  const runs = ref<Run[]>([]), queue = ref<Queue | null>(null), candidates = ref<CanvasCandidate[]>([]);
  const running = ref(false), stopped = ref(false), currentShotId = ref(""), status = ref(""), error = ref(""), storageBlocked = ref(false);
  const signatures = ref<Record<string, string>>({});
  const now=ref(Date.now());let expiryTimer:ReturnType<typeof setTimeout>|undefined;
  let disposed = false, revision = 0, signatureVersion = 0;let starting: (() => boolean) | undefined;let signatureInputs=new Map<string,string>();
  let queuePreparation: Promise<void> | undefined, releaseQueuePreparation: (() => void) | undefined;
  const scope = computed(() => `${options.ownerId.value}:${options.projectId.value}`);
  const key = computed(() => options.ownerId.value && options.projectId.value ? `vimix.studio.shot-runs.v1:${scope.value}` : null);
  const pending = computed(() => !!queue.value);
  const failedShotIds = computed(() => {
    const seen=new Set<string>(),failed=new Set<string>();
    for(const run of [...runs.value].reverse()){
      const id=`${run.shotId}:${run.stage}`;
      if(seen.has(id)||run.signature!==runSignature(run))continue;
      seen.add(id);
      if(hasDeliveredVideo(run.shotId)||run.stage==="image"&&images.value[run.shotId])continue;
      if(run.phase==="FAILED"||run.error)failed.add(run.shotId);
    }
    return options.document.value.shots.filter(shot=>failed.has(shot.id)).map(shot=>shot.id);
  });
  const current = () => { const version = revision, captured = scope.value, token = getToken();
    return () => !disposed && options.ready.value && version === revision && captured === scope.value && token === getToken(); };
  function report(message: string) { error.value = message; options.onError?.(message); }
  function persist() {
    if (!key.value || storageBlocked.value) return false;
    try { localStorage.setItem(key.value, JSON.stringify({ version: 1, runs: runs.value, queue: queue.value })); return true; }
    catch { storageBlocked.value = true; report("无法保存本镜生成记录，请先恢复本机存储。"); return false; }
  }
  function restore() {
    if (!key.value) return;
    try { const raw = localStorage.getItem(key.value); if (!raw) return; const saved = JSON.parse(raw);
      if (saved.version !== 1 || !Array.isArray(saved.runs) || saved.runs.length > MAX_RUN_RECORDS || saved.runs.some((run: Run) => !run || !["image", "video"].includes(run.stage)
        || typeof run.shotId !== "string" || !(run.stage === "image" ? /^[0-9a-f]{64}$/ : /^[0-9a-f]{64}:(?:0|[1-9]\d*)$/).test(run.signature) || !Number.isSafeInteger(run.planId) || run.planId < 1
        || run.semanticVersion !== undefined && run.semanticVersion !== 2
        || run.candidateId !== undefined && (!Number.isSafeInteger(run.candidateId)||run.candidateId<1)
        || !Number.isSafeInteger(run.backendShotId) || run.backendShotId < 1 || !["PREPARED", "SUBMITTED", "DONE", "FAILED"].includes(run.phase)
        || run.submission && (!readStudioSubmission(run.submission) || run.submission.planId !== run.planId))) throw Error("invalid run journal");
      if (saved.queue !== null && (!saved.queue || !["image", "video"].includes(saved.queue.stage) || !Array.isArray(saved.queue.shotIds)
        || saved.queue.semanticVersion !== undefined && saved.queue.semanticVersion !== 2
        || saved.queue.shotIds.length > 300 || saved.queue.shotIds.some((id: unknown) => typeof id !== "string")
        || !Number.isInteger(saved.queue.index) || saved.queue.index < 0 || saved.queue.index > saved.queue.shotIds.length)) throw Error("invalid queue");
      if(saved.queue?.signatures&&saved.queue.shotIds.some((id:string)=>!/^[0-9a-f]{64}$/.test(saved.queue.signatures[id])
        ||saved.queue.firstFrames?.[id]!==null&&(!Number.isSafeInteger(saved.queue.firstFrames?.[id])||saved.queue.firstFrames[id]<1)))throw Error("invalid queue inputs");
      runs.value = saved.runs; queue.value = saved.queue; if (queue.value) status.value = "队列已暂停，可继续原队列";
    } catch { storageBlocked.value = true; report("本镜生成记录无法读取，原记录已保留，请先核实任务。"); }
  }
  async function updateSignatures() {
    const version = ++signatureVersion, check = current(), document = JSON.parse(JSON.stringify(options.document.value)) as StudioDocument;
    const versions = new Set<SemanticVersion>([2]);for(const run of runs.value)versions.add(run.semanticVersion??1);if(queue.value)versions.add(queue.value.semanticVersion??1);
    const inputs=new Map<string,string>();for(const version of versions)for(const shot of document.shots)try{inputs.set(signatureKey(shot.id,version),semantic(document,shot.id,version));}catch{/* Invalid bindings hide old results. */}
    const retained=Object.fromEntries([...inputs].filter(([id,input])=>signatureInputs.get(id)===input&&signatures.value[id]).map(([id])=>[id,signatures.value[id]!]));
    signatures.value=retained;
    const values = await Promise.all([...inputs].map(async([id,input])=>{try{return[id,retained[id]??await hash(input)] as const;}catch{return null;}}));
    if (check() && version === signatureVersion){signatureInputs=inputs;signatures.value = Object.fromEntries(values.filter(item => item !== null));}
  }
  function runSignature(run: Run) {
    const version=run.semanticVersion??1;
    if (run.stage === "video" && run.videoInput !== undefined && run.videoInput !== videoInputFor(options.document.value.settings.video,version)) return "";
    const base = signatures.value[signatureKey(run.shotId,version)]; if (!base) return "";
    return run.stage === "image" ? base : `${base}:${videoSettings(options.document.value.settings.video).referenceMode === "text" ? 0 : options.document.value.shots.find(shot => shot.id === run.shotId)?.firstFrameAssetId ?? 0}`;
  }
  const images = computed(() => projection("image")), videos = computed(() => projection("video"));
  function hasDeliveredVideo(shotId:string):boolean {
    return !!options.document.value.shots.find(shot=>shot.id===shotId)?.videoAssetId
      ||[videos.value[shotId],options.externalVideos?.()[shotId]].some(item=>!!item&&item.kind==="VIDEO"&&usableStudioCandidate(item));
  }
  const recoveryTasks=ref<TaskView[]>([]);
  const recoveryTaskIds=computed(()=>{
    const plans=new Set(runs.value.filter(run=>run.stage==="video"&&run.signature===runSignature(run)&&!hasDeliveredVideo(run.shotId)).map(run=>run.planId));
    return new Set(recoveryTasks.value.filter(task=>task.planVersionId!==null&&plans.has(task.planVersionId)).map(task=>task.id));
  });
  const resultRecovery=useStudioResultRecovery({ownerId:options.ownerId,projectId:options.projectId,ready:options.ready,
    tasks:recoveryTasks,eligibleTaskIds:recoveryTaskIds,refresh:refreshResults,onError:report,
    ...(transport.recoverResults?{transport:{recover:transport.recoverResults}}:{})});
  function appendRuns(additions: Run[]) {
    const all=[...runs.value,...additions],live=new Set(options.document.value.shots.map(shot=>shot.id)),required=new Set<Run>(),latest=new Set<string>();
    const shown=new Set([...Object.values(images.value),...Object.values(videos.value)].map(candidate=>`${candidate.planVersionId}:${candidate.shotId}:${candidate.kind}`));
    for(const run of all)if(run.submission||run.phase==="PREPARED"||run.phase==="SUBMITTED"
      ||shown.has(`${run.planId}:${run.backendShotId}:${run.stage.toUpperCase()}`))required.add(run);
    for(const run of [...all].reverse())if(live.has(run.shotId)&&run.phase==="DONE"){
      const id=`${run.shotId}:${run.stage}`;if(!latest.has(id)){latest.add(id);required.add(run);}
      const currentId=`current:${id}`;if(run.signature===runSignature(run)&&!latest.has(currentId)){latest.add(currentId);required.add(run);}
    }
    if(required.size>MAX_RUN_RECORDS)throw Error("原生成记录仍待核实或正在使用，无法安全增加新记录；未提交新请求");
    const retained=all.filter(run=>required.has(run)||live.has(run.shotId));
    const optional=retained.filter(run=>!required.has(run)),budget=MAX_RUN_RECORDS-required.size;
    const keep=new Set([...required,...(budget>0?optional.slice(-budget):[])]);
    runs.value=all.filter(run=>keep.has(run));
  }
  function projection(stage: Stage): Record<string, CanvasCandidate> {
    const output: Record<string, CanvasCandidate> = {};
    for (const run of [...runs.value].reverse()) {
      if (run.stage !== stage || run.signature !== runSignature(run) || output[run.shotId]) continue;
      const candidate = candidates.value.filter(item => item.planVersionId === run.planId && item.shotId === run.backendShotId
        && item.kind === stage.toUpperCase() && !item.isDev && ["AVAILABLE", "SAVED"].includes(item.status) && item.previewUrl
        && (item.status === "SAVED" || Date.parse(item.expiresAt) > now.value)).sort((a, b) => b.candidateId - a.candidateId)[0];
      if (candidate) output[run.shotId] = candidate;
    }
    return output;
  }
  async function refreshResults(): Promise<MessageView[]> {
    if (!options.projectId.value || !options.ready.value) return [];
    const check = current(), id = options.projectId.value;
    await updateSignatures();if(!check())return [];
    const [messages, history] = await Promise.all([transport.messages(id), transport.history(id, 1)]);
    if (!check()) return [];
    if(queue.value?.batchPlanId){const task=messages.flatMap(message=>[message.task,message.chatTask]).find(task=>task?.planVersionId===queue.value?.batchPlanId);if(task&&!queue.value.batchTaskId){queue.value.batchTaskId=task.id;persist();}}
    const rows = [...history.candidates];
    const targets = new Set(runs.value.map(run => `${run.planId}:${run.backendShotId}`));
    for (let page = 2; !transport.resolveLinks && page <= 100 && (page - 1) * (history.pageSize || 12) < history.total; page++) {
      const seen = new Set(rows.map(item => `${item.planVersionId}:${item.shotId}`)); if ([...targets].every(target => seen.has(target))) break;
      const next = await transport.history(id, page); if (!check()) return []; rows.push(...next.candidates); if (!next.candidates.length) break;
    }
    for (const message of messages) for (const task of [message.task, message.chatTask]) if (task) for (const item of task.candidates) rows.push({ candidateId: item.id,
      kind: item.kind, title: item.title, status: item.status, taskStatus: task.status, planVersionId: item.planVersionId, shotId: item.shotId,
      shotNo: item.shotNo, previewUrl: item.url, thumbnailUrl: item.kind === "IMAGE" ? item.url : null, textContent: null, generatedAt: message.createdAt,
      expiresAt: item.expiresAt, selectedForCompose: item.selectedForCompose, selectedForVideo: item.selectedForVideo, canRestore: item.canRestore,
      restoreUnavailableReason: item.restoreUnavailableReason, isDev: item.isDev || task.isDev });
    observeCandidateIds(rows);
    if(transport.resolveLinks){
      const requested=new Map<string,StudioCandidateLink>();
      // Failed business steps can later receive a recovered original result.
      // Resolve their exact bindings too; page one alone only contains 12 rows.
      for(const run of [...runs.value].reverse())if(run.signature===runSignature(run)){
        const link:StudioCandidateLink={planVersionId:run.planId,shotId:run.backendShotId,kind:run.stage==="image"?"IMAGE":"VIDEO",...(run.candidateId?{candidateId:run.candidateId}:{})};
        const key=candidateLinkKey(link);if(!requested.has(key))requested.set(key,link);
      }
      const items=[...requested.values()];
      for(let start=0;start<items.length;start+=600){const chunk=items.slice(start,start+600),resolved=checkedCandidateLinks(chunk,await transport.resolveLinks(id,chunk));if(!check())return [];
        for(const item of resolved)if(item.candidate)rows.push(item.candidate);
      }
    }
    candidates.value = [...new Map(rows.map(item => [item.candidateId, item])).values()];now.value=Date.now();scheduleExpiry();
    observeCandidateIds(candidates.value);
    for(const run of runs.value){const matching=messages.flatMap(message=>[message.task,message.chatTask]).filter(task=>task?.planVersionId===run.planId);
      const available=candidates.value.some(item=>item.planVersionId===run.planId&&item.shotId===run.backendShotId&&item.kind===run.stage.toUpperCase()&&usableStudioCandidate(item));
      // A candidate proves delivery, but an ambiguous confirmation must still
      // be acknowledged through execute() with its original receipt intact.
      if(available&&!run.submission){run.phase="DONE";run.error=undefined;continue;}
      if(!matching.length||run.phase==="DONE"||run.phase==="FAILED")continue;
      if(matching.some(task=>task&&active(task.status))){run.phase="SUBMITTED";run.submission=undefined;}
      else {run.submission=undefined;const available=candidates.value.some(item=>item.planVersionId===run.planId&&item.shotId===run.backendShotId&&item.kind===run.stage.toUpperCase()&&!item.isDev&&["AVAILABLE","SAVED"].includes(item.status)&&item.previewUrl&&(item.status==="SAVED"||Date.parse(item.expiresAt)>Date.now()));run.phase=available?"DONE":"FAILED";}
    }
    recoveryTasks.value=messages.flatMap(message=>[message.task,message.chatTask]).filter((task):task is TaskView=>!!task);
    if(options.document.value.shots.length&&options.document.value.shots.every(shot=>hasDeliveredVideo(shot.id))){
      const previous=error.value;error.value="";
      if(previous)options.onErrorCleared?.(previous);
      if(!running.value){
        if(queue.value?.stage==="video")queue.value=null;
        status.value="全部镜头视频已交付";
      }
    }
    if(runs.value.length)persist();return messages;
  }
  function observeCandidateIds(rows:CanvasCandidate[]){
    for(const run of runs.value){
      const actual=rows.filter(candidate=>candidate.planVersionId===run.planId&&candidate.shotId===run.backendShotId&&candidate.kind===run.stage.toUpperCase()&&usableStudioCandidate(candidate)).sort((a,b)=>b.candidateId-a.candidateId)[0];
      if(actual)run.candidateId=actual.candidateId;
    }
  }
  async function resolveBackupMedia():Promise<StudioMediaSelection[]>{
    if(storageBlocked.value)throw Error("媒体关联记录无法读取，未保存不完整的项目备份");
    const check=current(),projectId=options.projectId.value,live=new Set(options.document.value.shots.map(shot=>shot.id)),selected=new Map<string,Run>();
    // LC.co/$y preserve delivered media for review after authoring changes. A
    // backup association is therefore independent of the current generation hash.
    for(const run of [...runs.value].reverse())if(live.has(run.shotId)&&(run.phase==="DONE"||run.candidateId)){
      const key=`${run.shotId}:${run.stage}`;if(!selected.has(key))selected.set(key,run);
    }
    let rows:CanvasCandidate[]=[];
    if(transport.resolveLinks&&projectId){
      const links=new Map<string,StudioCandidateLink>();for(const run of selected.values()){
        const item:StudioCandidateLink={planVersionId:run.planId,shotId:run.backendShotId,kind:run.stage==="image"?"IMAGE":"VIDEO",...(run.candidateId?{candidateId:run.candidateId}:{})};links.set(candidateLinkKey(item),item);
      }
      const items=[...links.values()];for(let start=0;start<items.length;start+=600){const chunk=items.slice(start,start+600),result=checkedCandidateLinks(chunk,await transport.resolveLinks(projectId,chunk));if(!check())throw Error("项目已变化，未保存不完整的项目备份");
        for(const item of result){if(item.unavailableReason||!usableStudioCandidate(item.candidate))throw Error("已交付镜头的生成结果无法核实或已不可用，未保存不完整的项目备份");rows.push(item.candidate);}
      }
    }else{await refreshResults();rows=candidates.value;}
    if(!check()||storageBlocked.value)throw Error("项目或媒体关联已变化，未保存不完整的项目备份");
    const output=new Map<string,StudioMediaSelection>();
    for(const run of selected.values()){
      const actual=rows.filter(item=>item.planVersionId===run.planId&&item.shotId===run.backendShotId&&item.kind===run.stage.toUpperCase()&&(!run.candidateId||item.candidateId===run.candidateId)&&usableStudioCandidate(item)).sort((a,b)=>b.candidateId-a.candidateId)[0];
      if(!actual)throw Error("已交付镜头的生成结果无法核实或已不可用，未保存不完整的项目备份");
      run.candidateId=actual.candidateId;const selection=output.get(run.shotId)??{shotId:run.shotId};
      if(run.stage==="image")selection.imageCandidateId=actual.candidateId;else selection.videoCandidateId=actual.candidateId;output.set(run.shotId,selection);
    }
    if(runs.value.length&&!persist())throw Error("媒体关联记录保存失败，未保存不完整的项目备份");
    return options.document.value.shots.map(shot=>output.get(shot.id)??{shotId:shot.id});
  }
  function scheduleExpiry(){if(expiryTimer)clearTimeout(expiryTimer);expiryTimer=undefined;
    const next=candidates.value.filter(item=>item.status==="AVAILABLE").map(item=>Date.parse(item.expiresAt)).filter(value=>Number.isFinite(value)&&value>now.value).sort((a,b)=>a-b)[0];
    if(next!==undefined)expiryTimer=setTimeout(()=>{now.value=Date.now();scheduleExpiry();},Math.max(1,Math.min(2147483647,next-Date.now()+1)));
  }
  async function bindFirstFrame(shotId: string, asset: Asset, expected?: string,metadata?:{source:"MANUAL"|"GENERATED"|"PREVIOUS_TAIL";candidateId?:number},expectedVersion:SemanticVersion=2): Promise<boolean> {
    const check = current(), source = semantic(options.document.value, shotId,2), signature = await hash(source);
    const expectedSignature=expectedVersion===2?signature:await hash(semantic(options.document.value,shotId,expectedVersion));
    if (!check() || expected && expected !== expectedSignature || !Number.isSafeInteger(asset.id) || asset.id < 1 || asset.assetType !== "IMAGE" || !asset.url) return false;
    const verified = await transport.asset(asset.id); if (!check() || semantic(options.document.value, shotId,2) !== source || verified.asset.id !== asset.id || verified.asset.assetType !== "IMAGE" || !verified.asset.url) return false;
    options.document.value.shots = options.document.value.shots.map(shot => shot.id === shotId ? { ...shot, firstFrameAssetId: asset.id,
      firstFrameUrl: verified.asset.url!, firstFrameSignature: signature, firstFrameSignatureVersion:2, imageUrl: verified.asset.url!, videoUrl: undefined, videoCandidateId: undefined } : shot);
    options.document.value.shots=options.document.value.shots.map(shot=>shot.id===shotId?{...shot,firstFrameSource:metadata?.source??"MANUAL",firstFrameSourceCandidateId:metadata?.candidateId}:shot);
    if (!await options.save()) throw Error("首帧已留在本机，保存成功后再生成视频"); return check();
  }
  async function verifyFirstFrames():Promise<boolean>{
    const check=current();
    for(const shot of options.document.value.shots) if(shot.firstFrameAssetId){
      if(!await frameCurrent(options.document.value,shot))throw Error(`镜头 ${shot.order} 的首帧与当前内容不同，请重新生成或选择`);
      if(!check())return false;
    }
    return check();
  }
  async function adoptFrame(run: Run, candidate: CanvasCandidate, check: () => boolean) {
    if (run.signature !== await hash(semantic(options.document.value, run.shotId,run.semanticVersion??1))) throw Error("镜头已变化，已生成首帧保留在结果中");
    if(!check())return false;
    status.value = "正在固定本镜首帧";
    const work = await transport.saveCandidate(candidate.candidateId); if (!check()) return false;
    if (!work || work.isDev || work.workType !== "IMAGE" || work.projectId !== options.projectId.value) throw Error("首帧作品与当前项目不一致");
    const moved = work.status === "MOVED" ? { id: work.movedAssetId! } : await transport.move(work.id); if (!check()) return false;
    const asset = await transport.asset(moved.id); if (!check()) return false;
    if (!await bindFirstFrame(run.shotId, asset.asset, run.signature,{source:"GENERATED"},run.semanticVersion??1)) throw Error("首帧已保存，当前镜头已变化，请重新选择首帧");
    if(queue.value?.firstFrames){queue.value.firstFrames[run.shotId]=asset.asset.id;if(!persist())return false;}
    candidates.value = candidates.value.map(item => item.candidateId === candidate.candidateId ? { ...item, status: "SAVED" } : item); return true;
  }
  function acknowledge(run: Run) {
    for(const item of runs.value)if(item===run || queue.value?.batchPlanId===run.planId && item.planId===run.planId && item.stage==="video") {
      if(item.phase!=="DONE"&&item.phase!=="FAILED")item.phase="SUBMITTED";
      item.submission=undefined;item.error=undefined;
    }
  }
  async function prepareVideoBatch(check:()=>boolean) {
    const item=queue.value;if(!item?.batched||item.batchPlanId||!transport.prepareBatch)return;
    const version=item.semanticVersion??1;
    const document=JSON.parse(JSON.stringify(options.document.value)) as StudioDocument;
    if(item.videoInput!==videoInputFor(document.settings.video,version))throw Error("视频模式已变化，尚未提交");
    const selected=item.shotIds.map(id=>{const shot=document.shots.find(shot=>shot.id===id);if(!shot)throw Error("镜头已移除");return shot;});
    const signatures=await Promise.all(selected.map(shot=>hash(semantic(document,shot.id,version))));
    for(let index=0;index<selected.length;index++) {
      const shot=selected[index]!;
      if(signatures[index]!==item.signatures?.[shot.id])throw Error("批量镜头内容已变化，尚未提交");
      if(shot.durationSeconds>(options.maxDurationSeconds.value??30))throw Error(`镜头 ${shot.order} 时长超过当前模型上限`);
      const mode=videoSettings(document.settings.video).referenceMode;
      if(mode!=="text"&&shot.firstFrameAssetId&&!await frameCurrent(document,shot))throw Error(`镜头 ${shot.order} 首帧已过期，尚未提交`);
    }
    if(!check()||stopped.value)return;
    if(!await options.save())throw Error("请先保存当前分镜");
    if(!check()||stopped.value||queue.value!==item)return;
    if(serialise(document,version)!==serialise(options.document.value,version))throw Error("保存期间分镜已变化，尚未准备或提交旧内容");
    const messages=await refreshResults();if(!check()||stopped.value||queue.value!==item)return;
    const activeTask=unfinishedTask(messages);if(activeTask)throw Error(generationGuardText(activeTask));
    if(serialise(document,version)!==serialise(options.document.value,version))throw Error("分镜已变化，尚未提交旧内容");
    const inputs=selected.map(shot=>({...studioVideoInput(document,shot),...(options.revision?{studioShotId:shot.id}:{})}));
    const plan=await transport.prepareBatch(options.projectId.value!,{title:"分镜批量视频",items:inputs,...(options.revision?{expectedRevision:options.revision.value}:{})});
    if(!check()||queue.value!==item)return;
    if(plan.plan.projectId!==options.projectId.value||plan.shots.length!==inputs.length)throw Error("批量方案与当前镜头不一致，尚未提交");
    for(let index=0;index<selected.length;index++) {
      const shot=selected[index]!,saved=plan.shots[index]!,input=inputs[index]!;
      if(item.videoInput!==videoInputFor(options.document.value.settings.video,version)||signatures[index]!==await hash(semantic(options.document.value,shot.id,version))
        ||saved.prompt!==input.prompt||saved.durationMs!==input.durationSeconds*1000
        ||JSON.stringify(plan.shotAssets[String(saved.id)]??[])!==JSON.stringify(input.referenceAssetIds)
        ||(plan.firstFrameAssets?.[String(saved.id)]??null)!==input.firstFrameAssetId)throw Error("批量方案输入已变化，尚未提交");
    }
    appendRuns(selected.map((shot,index):Run=>({shotId:shot.id,stage:"video",signature:`${signatures[index]}:${inputs[index]!.firstFrameAssetId??0}`,semanticVersion:item.semanticVersion,
      planId:plan.plan.id,backendShotId:plan.shots[index]!.id,phase:"PREPARED",createdAt:Date.now(),videoInput:item.videoInput})));
    item.batchPlanId=plan.plan.id;if(!persist())throw Error("无法保存批量生成记录，尚未提交");
  }
  async function execute(shotId: string, stage: Stage, skipExisting: boolean, check: () => boolean): Promise<boolean> {
    const version=queue.value?.semanticVersion??1;
    let shot = options.document.value.shots.find(item => item.id === shotId); if (!shot) throw Error("镜头已移除");
    if(stage==="video"&&skipExisting&&hasDeliveredVideo(shotId))return true;
    if (options.document.value.script !== options.document.value.storyboardSourceScript || options.document.value.script !== options.document.value.analysedScript) throw Error("请先按当前剧本重新编排分镜");
    if (stage === "video" && shot.durationSeconds > (options.maxDurationSeconds.value ?? 30)) throw Error("镜头时长超过当前视频模型上限");
    let base = await hash(semantic(options.document.value, shotId,version)); if (!check()) return false;
    const settings = videoSettings(options.document.value.settings.video);
    if(stage==="video"&&usesTail(options.document.value, shotId)){
      const previous=previousVideo(shotId);if(!previous)throw Error("请先生成上一镜的视频，再承接其实际末帧");
      if(!await frameCurrent(options.document.value,shot)||shot.firstFrameSource!=="PREVIOUS_TAIL"||shot.firstFrameSourceCandidateId!==previous.candidateId){
        if(!transport.tailFrame)throw Error("当前服务尚未接通实际尾帧，请使用整套连续生成");
        if(stopped.value)return false;status.value="正在提取上一镜实际末帧";
        const frame=await transport.tailFrame(options.projectId.value!,{candidateId:previous.candidateId,aspectRatio:options.document.value.settings.aspectRatio});
        if(!check()||stopped.value)return false;
        if(previousVideo(shotId)?.candidateId!==previous.candidateId||base!==await hash(semantic(options.document.value,shotId,version)))throw Error("前镜视频或当前镜头已变化，请重新核实");
        if(!await bindFirstFrame(shotId,frame.asset,base,{source:"PREVIOUS_TAIL",candidateId:previous.candidateId},version))return false;
        if(!check())return false;if(queue.value?.firstFrames){queue.value.firstFrames[shotId]=frame.asset.id;if(!persist())return false;}
        shot=options.document.value.shots.find(item=>item.id===shotId)!;
      }
    }
    if (stage === "image" && skipExisting && await frameCurrent(options.document.value,shot)) return true;
    if (stage === "video" && settings.referenceMode === "first" && !await frameCurrent(options.document.value,shot))
      throw Error("首帧图生视频需要先上传、选择或生成当前镜头的首帧图");
    if (stage === "video" && settings.referenceMode !== "text" && shot.firstFrameAssetId && !await frameCurrent(options.document.value,shot))
      throw Error("首帧与当前镜头不一致，请重新选择；未创建图片任务");
    const frameId = () => settings.referenceMode === "text" ? 0 : options.document.value.shots.find(item => item.id === shotId)?.firstFrameAssetId ?? 0;
    const signature = stage === "image" ? base : `${base}:${frameId()}`;
    const videoInput = videoInputFor(settings,version);
    let run = [...runs.value].reverse().find(item => item.shotId === shotId && item.stage === stage && (item.semanticVersion??1)===version && item.signature === signature && (item.phase !== "FAILED" || item.planId===queue.value?.batchPlanId)
      && (stage !== "video" || item.videoInput === undefined || item.videoInput === videoInput));
    if (run?.phase === "DONE" && (skipExisting || run.planId===queue.value?.batchPlanId) && stage === "video" && videos.value[shotId]) return true;
    const messages = await refreshResults(); if (!check()) return false;
    if(stage==="video"&&!hasDeliveredVideo(shotId)&&resultRecovery.available.value){
      status.value="正在核实并找回原镜头视频，不重新生成";
      await resultRecovery.attemptAutomatic();if(!check()||stopped.value)return false;
      if(hasDeliveredVideo(shotId)){if(run){run.phase="DONE";run.error=undefined;persist();}return true;}
      if(resultRecovery.blocked.value)throw Error(resultRecovery.status.value||"原镜头结果仍待核实，请稍后找回原结果");
    }
    if(run?.submission&&candidates.value.some(item=>item.planVersionId===run!.planId&&item.shotId===run!.backendShotId&&item.kind===stage.toUpperCase()&&usableStudioCandidate(item))){acknowledge(run);if(!persist())return false;}
    if(run?.phase==="DONE" && run.planId===queue.value?.batchPlanId && stage==="video" && videos.value[shotId])return true;
    if(run?.planId===queue.value?.batchPlanId && run?.phase==="FAILED")throw Error(run.error||"本镜批量任务已失败，请核实原任务后重试失败镜头");
    if (run?.phase === "DONE" && stage === "image" && skipExisting) {
      const existing=candidates.value.find(item=>item.planVersionId===run!.planId&&item.shotId===run!.backendShotId&&item.kind==="IMAGE"&&!item.isDev&&["AVAILABLE","SAVED"].includes(item.status)&&item.previewUrl&&(item.status==="SAVED"||Date.parse(item.expiresAt)>Date.now()));
      if(existing)return adoptFrame(run,existing,check);
    }
    const pendingTask = unfinishedTask(messages); if (pendingTask && pendingTask.planVersionId !== run?.planId) throw Error(generationGuardText(pendingTask));
    if (!run || run.phase === "DONE") {
      if (!await options.save()) throw Error("请先保存当前分镜"); if (!check() || base !== await hash(semantic(options.document.value, shotId,version))) throw Error("分镜已变化，请重新生成");
      const input: MediaPlanInput = stage === "video" ? {...studioVideoInput(options.document.value,shot),...(options.revision?{studioShotId:shot.id,expectedRevision:options.revision.value}:{})} : {
        kind: "IMAGE", title: shot.title.slice(0,100), count:1,
        prompt: compileFirstFramePrompt(shot,options.document.value.assets,options.document.value.settings.visualStyle),
        referenceAssetIds:resolveShotAssets(shot,options.document.value.assets).map(item=>item.assetId),firstFrameAssetId:null,
        aspectRatio:options.document.value.settings.aspectRatio,durationSeconds:1 };
      if(input.prompt.length>20000)throw Error("本镜提示词超过20000字符，请精简或拆分镜头");
      const plan = await transport.prepare(options.projectId.value!, input); if (!check()) return false;
      const saved = plan.shots[0];
      if (plan.plan.projectId !== options.projectId.value || plan.plan.outputKind !== input.kind || plan.shots.length !== 1 || !saved || saved.prompt !== input.prompt
        || plan.plan.aspectRatio !== input.aspectRatio || saved.planVersionId !== plan.plan.id
        || (stage === "video" && (plan.firstFrameAssets?.[String(saved.id)] ?? null) !== input.firstFrameAssetId)
        || JSON.stringify(plan.shotAssets[String(saved.id)] ?? []) !== JSON.stringify(input.referenceAssetIds)) throw Error("返回方案与本镜输入不一致");
      run = { shotId, stage, signature, semanticVersion:queue.value?.semanticVersion, planId: plan.plan.id, backendShotId: saved.id, phase: "PREPARED", createdAt: Date.now() };
      if (stage === "video") run.videoInput = videoInput;
      appendRuns([run]); run = runs.value.at(-1)!; if (!persist()) return false;
    }
    if (run.phase === "PREPARED" || run.submission) {
      if (stage === "video" && run.videoInput !== undefined && run.videoInput !== videoInputFor(options.document.value.settings.video,version)) throw Error("视频参数已变化，请先核实原请求");
      if(stopped.value)return false;
      if (!run.submission) {
        const quote = await transport.quote(run.planId, stage === "image" ? "IMAGES" : "DIRECT_VIDEO"); if (!check()) return false;
        if (base !== await hash(semantic(options.document.value, shotId,version)) || stage === "video" && signature !== `${base}:${frameId()}`) throw Error("分镜或首帧已变化，请重新生成");
        if(stage==="video"&&usesTail(options.document.value,shotId)&&previousVideo(shotId)?.candidateId!==shot.firstFrameSourceCandidateId)throw Error("上一镜视频已变化，请按当前实际末帧重新生成");
        if(!check()||stopped.value)return false;
        run.submission = studioSubmissionFromQuote(quote, run.planId, stage === "image" ? "IMAGES" : "DIRECT_VIDEO");
        if (!persist()) return false;
      }
      if(base!==await hash(semantic(options.document.value,shotId,version))||stage==="video"&&(signature!==`${base}:${frameId()}`
        ||usesTail(options.document.value,shotId)&&previousVideo(shotId)?.candidateId!==shot.firstFrameSourceCandidateId))throw Error("镜头、首帧或上一镜视频已变化，原提交参数已保留，请先核实原请求");
      if(!check()||stopped.value)return false;
      try { await submitStudioPlan(run.submission, transport.confirm); }
      catch (cause) { if(!check())return false;if (definiteStudioSubmissionFailure(cause)) { run.phase = "FAILED"; run.submission = undefined; } run.error = errorMessage(cause); persist(); throw cause; }
      if (!check()) return false; acknowledge(run); if (!persist()) return false;
    }
    status.value = stage === "image" ? "正在生成本镜首帧" : "正在生成本镜视频";
    for (let count = 0; count < (options.maxPolls ?? 600); count++) {
      const rows = await refreshResults(); if (!check()) return false;
      const tasks = rows.flatMap(message => [message.task, message.chatTask]).filter(task => task?.planVersionId === run!.planId);
      // An ambiguous submission may already be running; observe it before any replay.
      if (tasks.length && run.submission) { acknowledge(run); persist(); }
      const candidate = candidates.value.filter(item => item.planVersionId === run!.planId && item.shotId === run!.backendShotId && item.kind === stage.toUpperCase()
        && !item.isDev && ["AVAILABLE", "SAVED"].includes(item.status) && item.previewUrl && (item.status === "SAVED" || Date.parse(item.expiresAt) > Date.now())).sort((a,b) => b.candidateId-a.candidateId)[0];
      if (candidate) {
        if (base !== await hash(semantic(options.document.value, shotId,version))) throw Error("分镜已变化，原生成结果仍保留");
        if (stage === "image" && !await adoptFrame(run, candidate, check)) return false;
        if (!check()) return false; run.phase = "DONE"; run.error = undefined;
        if(stage==="video"&&queue.value?.previousVideos){const position=options.document.value.shots.findIndex(item=>item.id===shotId),next=options.document.value.shots[position+1];if(next&&usesTail(options.document.value,next.id))queue.value.previousVideos[next.id]=candidate.candidateId;}
        persist(); void Promise.resolve(options.onChanged?.()).catch(() => {}); return true;
      }
      if (tasks.length && tasks.every(task => task && !active(task.status))) {
        if(stage==="video"&&resultRecovery.available.value){
          status.value="正在核实并找回原镜头视频，不重新生成";
          await resultRecovery.attemptAutomatic();if(!check()||stopped.value)return false;
          if(hasDeliveredVideo(shotId)){run.phase="DONE";run.error=undefined;persist();return true;}
          if(resultRecovery.blocked.value)throw Error(resultRecovery.status.value||"原镜头结果仍待核实，请稍后找回原结果");
        }
        run.phase = "FAILED"; run.error = tasks.find(task => task?.errorMessage)?.errorMessage ?? "本镜任务未返回可用结果"; persist(); throw Error(run.error);
      }
      await new Promise(resolve => setTimeout(resolve, options.pollIntervalMs ?? 3000)); if (!check()) return false;
    }
    throw Error("本镜结果仍待核实，继续原队列可查询原任务");
  }
  function previousVideo(shotId:string):CanvasCandidate|undefined{
    const position=options.document.value.shots.findIndex(shot=>shot.id===shotId),previous=options.document.value.shots[position-1];if(!previous)return;
    return [videos.value[previous.id],options.externalVideos?.()[previous.id]].filter((candidate):candidate is CanvasCandidate=>!!candidate&&!candidate.isDev&&candidate.kind==="VIDEO"&&["AVAILABLE","SAVED"].includes(candidate.status)&&!!candidate.previewUrl&&(candidate.status==="SAVED"||Date.parse(candidate.expiresAt)>Date.now())).sort((a,b)=>b.candidateId-a.candidateId)[0];
  }
  async function resumeQueue(): Promise<boolean> {
    if (running.value || resultRecovery.running.value || storageBlocked.value || !queue.value || !options.ready.value) return false;
    const check = current(); running.value = true; stopped.value = false; error.value = "";
    try {
      await prepareVideoBatch(check);if(!check()||stopped.value)return false;
      while (queue.value && queue.value.index < queue.value.shotIds.length && !stopped.value) {
        const item = queue.value; currentShotId.value = item.shotIds[item.index]!;
        const version=item.semanticVersion??1;
        if (item.stage === "video" && item.videoInput !== undefined && item.videoInput !== videoInputFor(options.document.value.settings.video,version)) throw Error("视频模式已变化，原队列已保留，请先核实原任务");
        if(!item.signatures||!item.firstFrames)throw Error("原队列缺少输入快照，请先核实原任务，再清除后续队列");
        const frozen=item.signatures[currentShotId.value],frame=item.firstFrames[currentShotId.value];
        if(frozen!==await hash(semantic(options.document.value,currentShotId.value,version))||frame!==(options.document.value.shots.find(shot=>shot.id===currentShotId.value)?.firstFrameAssetId??null)){
          await refreshResults();if(!check())return false;throw Error("原队列的镜头或首帧已变化，已核实原任务；请清除后续队列后按新内容生成");
        }
        if(!check()||stopped.value)return false;
        if(item.stage==="video"&&usesTail(options.document.value,currentShotId.value)
          &&(item.previousVideos?.[currentShotId.value]??null)!==(previousVideo(currentShotId.value)?.candidateId??null))throw Error("前镜视频已变化，请清除后续队列后按当前结果生成");
        if (!await execute(currentShotId.value, item.stage, item.skipExisting, check)) return false;
        if (!check()) return false; item.index++; if (!persist()) return false;
      }
      if (!check()) return false;
      if (queue.value && queue.value.index >= queue.value.shotIds.length) { queue.value = null; persist(); status.value = "生成完成"; return true; }
      status.value = "已停止后续队列"; return false;
    } catch (cause) { if (check()) { report(errorMessage(cause)); status.value = "队列已暂停"; } return false; }
    finally { if (check()) { running.value = false; currentShotId.value = ""; } }
  }
  async function resume(): Promise<boolean> {
    if (starting?.()) return false;
    return resumeQueue();
  }
  async function start(input: { stage: Stage; shotIds: string[]; skipExisting: boolean; retryFailed?: boolean }): Promise<boolean> {
    if (starting?.() || running.value || resultRecovery.running.value || storageBlocked.value || !options.projectId.value || !options.ownerId.value || !options.ready.value) return false;
    const check = current(); starting = check; stopped.value = false;
    const preparing = new Promise<void>(resolve => { releaseQueuePreparation = resolve; }); queuePreparation = preparing;
    const prepared = () => { if (queuePreparation === preparing) { releaseQueuePreparation?.(); releaseQueuePreparation = undefined; queuePreparation = undefined; } };
    try {
    const selected=new Set(input.shotIds);let ids=options.document.value.shots.filter(shot=>selected.has(shot.id)).map(shot=>shot.id); if (!ids.length || ids.length > 300 || ids.length!==selected.size) { report("请选择有效镜头"); return false; }
    const source=JSON.parse(JSON.stringify(options.document.value)) as StudioDocument;
    let recovering = false;
    if (queue.value) {
      const original = queue.value;
      status.value = "正在核实原生成任务"; error.value = "";
      const messages = await refreshResults();
      if (!check() || stopped.value || queue.value !== original || storageBlocked.value) return false;
      if(input.stage==="video"&&resultRecovery.available.value){
        await resultRecovery.recover();if(!check()||stopped.value||queue.value!==original)return false;
        if(resultRecovery.blocked.value){report(resultRecovery.status.value);status.value="原镜头结果仍待核实";return false;}
      }
      const remaining = original.shotIds.slice(original.index), sameSelection = remaining.every(id => selected.has(id)) && ids.every(id => original.shotIds.includes(id));
      const version = original.semanticVersion ?? 1;
      let sameInputs = remaining.length > 0 && original.stage === input.stage && sameSelection && !!original.signatures && !!original.firstFrames
        && (original.stage !== "video" || original.videoInput === undefined || original.videoInput === videoInputFor(source.settings.video, version));
      for (const id of remaining) {
        if (!sameInputs) break;
        const shot = source.shots.find(shot => shot.id === id);
        sameInputs = !!shot && original.signatures?.[id] === await hash(semantic(source, id, version))
          && original.firstFrames?.[id] === (shot.firstFrameAssetId ?? null)
          && (original.stage !== "video" || !usesTail(source, id) || (original.previousVideos?.[id] ?? null) === (previousVideo(id)?.candidateId ?? null));
      }
      if (!check() || stopped.value || running.value || queue.value !== original) return false;
      const queueRuns = runs.value.filter(run => original.batchPlanId ? run.planId === original.batchPlanId
        : run.stage === original.stage && remaining.includes(run.shotId) && run.signature === `${original.signatures?.[run.shotId]}${run.stage === "video" ? `:${original.firstFrames?.[run.shotId] ?? 0}` : ""}`);
      // A second click is a continuation of the frozen request, including ambiguous confirmations.
      // It cannot replay that request with current inputs or start an unrelated media kind.
      if (sameInputs && !queueRuns.some(run => run.phase === "FAILED")) return await resumeQueue();
      const pendingTask = unfinishedTask(messages);
      if (pendingTask) { report(generationGuardText(pendingTask)); status.value = "原任务仍在核实"; return false; }
      if (runs.value.some(run => run.submission || run.phase === "SUBMITTED")) {
        report("原生成请求仍待核实，已保留原请求，暂不重复生成"); status.value = "原任务仍在核实"; return false;
      }
      // Nothing paid is uncertain or running. Replace only the local, unsubmitted remainder;
      // original receipts and delivered media remain in runs/history for recovery and backup.
      queue.value = null;
      if (!persist()) return false;
      recovering = true;
    }
    if(input.stage==="video"&&!recovering&&runs.value.length&&!queue.value){
      await refreshResults();if(!check()||stopped.value)return false;
      if(resultRecovery.available.value){await resultRecovery.recover();if(!check()||stopped.value)return false;
        if(resultRecovery.blocked.value){report(resultRecovery.status.value);status.value="原镜头结果仍待核实";return false;}}
    }
    const signatures=Object.fromEntries(await Promise.all(ids.map(async id=>[id,await hash(semantic(source,id,2))] as const)));
    if(!check()||stopped.value||running.value||queue.value)return false;
    if(ids.some(id=>semantic(source,id,2)!==semantic(options.document.value,id,2))){report("镜头已变化，请重新选择生成范围");return false;}
    if(runs.value.some(run=>run.submission||run.phase==="SUBMITTED")){await refreshResults();if(!check())return false;if(runs.value.some(run=>run.submission||run.phase==="SUBMITTED")){report("请先核实原本镜生成任务");return false;}}
    if(input.stage==="video"&&(input.skipExisting||recovering))ids=ids.filter(id=>!hasDeliveredVideo(id));
    if(!ids.length){status.value="所选镜头已有结果";return true;}
    if (input.stage === "video" && videoSettings(source.settings.video).sendOrder === "reverse" && !videoSettings(source.settings.video).carryTail) ids.reverse();
    queue.value = { stage: input.stage, shotIds: ids, skipExisting: input.skipExisting || recovering, index: 0,signatures,semanticVersion:2,
      ...(input.stage === "video" ? { videoInput: videoInputFor(source.settings.video,2) } : {}),
      ...(input.stage === "video" && transport.prepareBatch && !videoSettings(source.settings.video).carryTail ? {batched:true} : {}),
      firstFrames:Object.fromEntries(ids.map(id=>[id,source.shots.find(shot=>shot.id===id)?.firstFrameAssetId??null])),
      previousVideos:Object.fromEntries(ids.map(id=>[id,previousVideo(id)?.candidateId??null])) }; if (!persist()) return false; prepared(); return await resumeQueue();
    } catch (cause) { if (check()) { report(errorMessage(cause)); status.value = "队列已暂停"; } return false; }
    finally { prepared(); if (starting === check) starting = undefined; }
  }
  // A per-shot click extends only local future work. It must never replace the
  // accepted batch or its frozen quote, nor replay an uncertain confirmation.
  let enqueueChain: Promise<boolean> = Promise.resolve(true);
  function enqueue(input: { stage: Stage; shotIds: string[]; skipExisting?: boolean }): Promise<boolean> {
    const check = current();
    const operation = enqueueChain.then(async () => {
      if (!check() || storageBlocked.value || stopped.value && running.value) return false;
      const source = JSON.parse(JSON.stringify(options.document.value)) as StudioDocument;
      const selected = new Set(input.shotIds);
      if (!selected.size || selected.size > 300 || [...selected].some(id => !source.shots.some(shot => shot.id === id))) {
        report("请选择有效镜头"); return false;
      }
      // Continuous generation needs the real previous tail. Queue missing
      // predecessors automatically, instead of asking the user to discover it.
      if (input.stage === "video") {
        for (const id of [...selected]) {
          let position = source.shots.findIndex(shot => shot.id === id);
          while (position > 0 && usesTail(source, source.shots[position]!.id)
            && !previousVideo(source.shots[position]!.id)) selected.add(source.shots[--position]!.id);
        }
      }
      const ids = source.shots.filter(shot => selected.has(shot.id)).map(shot => shot.id);
      // Rapid clicks wait for the first durable queue admission, not for media
      // delivery. An explicit signal avoids polling or dropping the next click.
      if (!queue.value && starting?.() && queuePreparation) await queuePreparation;
      if (!check()) return false;
      const original = queue.value;
      if (!original) {
        if (starting?.() || running.value) { report("正在准备当前队列，请稍后加入镜头"); return false; }
        // Do not await generation here: later clicks must be able to append.
        void start({ stage: input.stage, shotIds: ids, skipExisting: input.skipExisting ?? false });
        return true;
      }
      if (original.stage !== input.stage) { report("当前队列正在生成另一类媒体，请完成后再加入"); return false; }
      const version = original.semanticVersion ?? 1;
      if (!original.signatures || !original.firstFrames || input.stage === "video"
        && original.videoInput !== undefined && original.videoInput !== videoInputFor(source.settings.video, version)) {
        report("当前生成参数与原队列不同，请先核实原任务"); return false;
      }
      const added = ids.filter(id => !original.shotIds.includes(id));
      if (!added.length) {
        if(!running.value&&!starting?.()){
          void start({stage:original.stage,shotIds:original.shotIds.slice(original.index),skipExisting:true,retryFailed:true});
        }else status.value = "所选镜头已在队列中";
        return true;
      }
      if (original.shotIds.length + added.length > 300) { report("队列最多包含300个镜头"); return false; }
      const frozen = Object.fromEntries(await Promise.all(added.map(async id => [id, await hash(semantic(source, id, version))] as const)));
      if (!check()) return false;
      if (queue.value !== original) {
        // The previous batch finished while these inputs were being hashed.
        if (!queue.value && !running.value) { void start({ stage: input.stage, shotIds: added, skipExisting: input.skipExisting ?? false }); return true; }
        report("队列已变化，请重新加入镜头"); return false;
      }
      if (added.some(id => semantic(source, id, version) !== semantic(options.document.value, id, version))) {
        report("镜头已变化，请重新加入队列"); return false;
      }
      Object.assign(original.signatures, frozen);
      Object.assign(original.firstFrames, Object.fromEntries(added.map(id => [id, source.shots.find(shot => shot.id === id)?.firstFrameAssetId ?? null])));
      original.previousVideos ??= {};
      Object.assign(original.previousVideos, Object.fromEntries(added.map(id => [id, previousVideo(id)?.candidateId ?? null])));
      original.shotIds.push(...added);
      if (!persist()) return false;
      status.value = `已加入 ${added.length} 个镜头，等待当前批次后生成`;
      return true;
    });
    enqueueChain = operation.catch(() => false);
    return operation;
  }
  async function stop() {
    stopped.value=true;
    const item=queue.value,check=current();
    if(item?.batched&&item.batchPlanId) {
      try {
        await refreshResults();if(!check()||queue.value!==item)return;
        if(item.batchTaskId){if(!transport.stopSubmissions)throw Error("当前服务无法停止未提交镜头，请查看原任务");
          await transport.stopSubmissions(options.projectId.value!,item.batchTaskId);if(!check())return;status.value="已停止未提交镜头，已受理任务继续";
        }else if(runs.value.some(run=>run.planId===item.batchPlanId&&run.submission))throw Error("提交结果尚未确认，请先核实原请求，再停止后续镜头");
      }catch(cause){if(check())report(errorMessage(cause));return;}
    }
    if(!check()||queue.value!==item)return;
    if(!running.value){queue.value=null;persist();status.value="后续队列已清除，原任务保留";}
    else if(!item?.batchTaskId)status.value="停止后续队列，当前任务继续";
  }
  async function retryFailed() {
    if (queue.value) return start({ stage: queue.value.stage, shotIds: queue.value.shotIds.slice(queue.value.index), skipExisting: true, retryFailed: true });
    const ids = failedShotIds.value; const stage = [...runs.value].reverse().find(run => ids.includes(run.shotId))?.stage ?? "image";
    return start({ stage, shotIds: ids, skipExisting: true, retryFailed: true });
  }
  async function recoverResults():Promise<boolean>{
    if(running.value||starting?.()||storageBlocked.value)return false;
    const check=current();await refreshResults();if(!check())return false;
    const complete=await resultRecovery.recover();if(!check())return false;
    status.value=resultRecovery.status.value;
    if(queue.value?.stage==="video"&&queue.value.shotIds.every(hasDeliveredVideo)){queue.value=null;persist();}
    return complete;
  }
  watch(() => options.document.value, () => { void updateSignatures(); }, { deep: true, flush: "sync" });
  watch([options.ownerId, options.projectId], () => { revision++;releaseQueuePreparation?.();releaseQueuePreparation=undefined;queuePreparation=undefined;if(expiryTimer)clearTimeout(expiryTimer); runs.value = []; candidates.value = [];recoveryTasks.value=[]; queue.value = null; signatures.value = {};signatureInputs=new Map(); running.value = false; stopped.value = true; storageBlocked.value = false; error.value = ""; restore(); void updateSignatures(); }, { immediate: true, flush: "sync" });
  watch(options.ready, ready => { if (ready) { void updateSignatures(); if (runs.value.length) void refreshResults().catch(cause => report(errorMessage(cause))); }
    else { revision++; signatureVersion++; signatures.value={}; running.value=false; stopped.value=true; } },{flush:"sync"});
  onScopeDispose(() => { disposed = true; revision++;releaseQueuePreparation?.();releaseQueuePreparation=undefined;queuePreparation=undefined;if(expiryTimer)clearTimeout(expiryTimer); });
  return { running, currentShotId, status:computed(()=>resultRecovery.running.value?resultRecovery.status.value:status.value), error, pending, storageBlocked, failedShotIds,
    recoverable:resultRecovery.available,recovering:resultRecovery.running,recoverResults,
    queueStage:computed(()=>queue.value?.stage), queuedShotIds:computed(()=>queue.value?.shotIds.slice(queue.value.index) ?? []), generatedImages: images, generatedVideos: videos, start, enqueue, resume, stop, retryFailed, refreshResults, resolveBackupMedia, bindFirstFrame,verifyFirstFrames };
}
