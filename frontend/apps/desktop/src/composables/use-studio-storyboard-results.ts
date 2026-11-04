import { computed, onScopeDispose, ref, watch, type Ref } from "vue";
import { creativeApi } from "@/api/creative";
import { workbenchApi } from "@/api/modules";
import { errorMessage, getToken } from "@/api/http";
import { compileShotPrompt, resolveShotAssets } from "@/creation/algorithms";
import type { StudioDocument } from "@/creation/studio-document";
import type { CreationShot } from "@/creation/types";
import type { MessageView, PlanDetail, TaskView } from "@/types/content";
import type { CanvasCandidate, CreativeHistory } from "@/types/creative";
import { checkedCandidateLinks, studioCandidateLinks, usableStudioCandidate, type StudioCandidateLink, type StudioCandidateLinkResult, type StudioMediaSelection } from "@/creation/studio-candidate-links";

export interface StudioStoryboardResultsTransport {
  resolveLinks?(projectId: number, items: StudioCandidateLink[], signal: AbortSignal): Promise<StudioCandidateLinkResult[]>;
  messages(projectId: number, signal: AbortSignal): Promise<MessageView[]>;
  history(projectId: number, page: number, signal: AbortSignal): Promise<CreativeHistory>;
}
export interface StudioStoryboardResultsOptions {
  ownerId: Readonly<Ref<number | null>>;
  projectId: Readonly<Ref<number | null>>;
  document: Readonly<Ref<StudioDocument>>;
  ready?: Readonly<Ref<boolean>>;
  onError?(message: string): void;
  transport?: StudioStoryboardResultsTransport;
  pollIntervalMs?: number;
}
interface ShotBinding { backendShotId: number; localShotId: string; signature: string; imageCandidateId?: number; videoCandidateId?: number }
interface BoardRecord {
  planId: number; createdAt: number; phase: "WAITING" | "RUNNING" | "FINISHED";
  terminalAt?: number; bindings: ShotBinding[];
}
interface ResultJournal { version: 1; ownerId: number; projectId: number; records: BoardRecord[] }
const MAX_RECORDS = 50, MAX_HISTORY_PAGES = 100, WAITING_GRACE_MS = 60_000, DELIVERY_GRACE_MS = 20_000;
const active = (status: string) => ["QUEUED", "RUNNING", "CANCEL_REQUESTED", "UNKNOWN"].includes(status);
const digest = async (value: string) => [...new Uint8Array(await crypto.subtle.digest("SHA-256", new TextEncoder().encode(value)))]
  .map(byte => byte.toString(16).padStart(2, "0")).join("");
const transport: StudioStoryboardResultsTransport = {
  resolveLinks:studioCandidateLinks,
  messages: (id, signal) => workbenchApi.studioMessages(id, signal),
  history: (id, page, signal) => creativeApi.studioHistory(id, "CANDIDATE", page, signal),
};

function stable(value: unknown): unknown {
  if (Array.isArray(value)) return value.map(stable);
  if (value && typeof value === "object") return Object.fromEntries(Object.entries(value).sort(([a], [b]) => a.localeCompare(b))
    .map(([key, item]) => [key, stable(item)]));
  return value;
}
function shotInput(document: StudioDocument, shot: CreationShot, index: number) {
  const { imageUrl: _image, videoUrl: _video, imageAssetId: _imageAsset, videoAssetId: _videoAsset, imageCandidateId: _imageCandidate,
    videoCandidateId: _videoCandidate, title: _title, firstFrameAssetId:_frame,firstFrameUrl:_frameUrl,firstFrameSignature:_frameSignature,firstFrameSignatureVersion:_fv,
    firstFrameSource:_frameSource,firstFrameSourceCandidateId:_fromCandidate,firstFrameDecision:_decision,...authored } = shot;
  return { position: index, shot: {...authored,...(shot.firstFrameSource!=="PREVIOUS_TAIL"&&shot.firstFrameAssetId?{firstFrameAssetId:shot.firstFrameAssetId}:{})}, prompt: compileShotPrompt(shot, document.assets, document.settings.visualStyle),
    inputAssetIds: resolveShotAssets(shot, document.assets).map(binding => binding.assetId) };
}
function semantic(document: StudioDocument, shot: CreationShot, index: number): string {
  let first = index;
  // A continued shot consumes its predecessor's actual tail, so its inputs include
  // the whole chain back through the nearest rebuilt frame.
  while (first > 0 && document.shots[first]?.transition === "continue") first--;
  return JSON.stringify(stable({ script: document.script, sourceScript: document.storyboardSourceScript ?? null,
    visualStyle: document.settings.visualStyle, aspectRatio: document.settings.aspectRatio,
    inputs: document.shots.slice(first, index).map((previous, offset) => shotInput(document, previous, first + offset))
      .concat([shotInput(document, shot, index)]) }));
}
function validRecord(record: BoardRecord): boolean {
  return !!record && Number.isSafeInteger(record.planId) && record.planId > 0 && Number.isFinite(record.createdAt)
    && ["WAITING", "RUNNING", "FINISHED"].includes(record.phase)
    && (record.terminalAt === undefined || Number.isFinite(record.terminalAt))
    && Array.isArray(record.bindings) && record.bindings.length > 0 && record.bindings.length <= 120
    && new Set(record.bindings.map(binding => binding.backendShotId)).size === record.bindings.length
    && new Set(record.bindings.map(binding => binding.localShotId)).size === record.bindings.length
    && record.bindings.every(binding => binding && Number.isSafeInteger(binding.backendShotId) && binding.backendShotId > 0
      && typeof binding.localShotId === "string" && binding.localShotId.length > 0 && binding.localShotId.length <= 100
      && [binding.imageCandidateId,binding.videoCandidateId].every(id=>id===undefined||Number.isSafeInteger(id)&&id>0)
      && typeof binding.signature === "string" && /^[0-9a-f]{64}$/.test(binding.signature));
}

/** Read-only result projection: registering a plan never submits generation or saves a work/asset. */
export function useStudioStoryboardResults(options: StudioStoryboardResultsOptions) {
  const api = options.transport ?? transport;
  const records = ref<BoardRecord[]>([]), candidates = ref<CanvasCandidate[]>([]), signatures = ref<Record<string, string>>({});
  const loading = ref(false), registering = ref(false), error = ref(""), storageBlocked = ref(false), now = ref(Date.now());
  let mounted = true, revision = 0, signatureRevision = 0;
  let signatureInputs = new Map<string, string>();
  let controller: AbortController | null = null, pollingTimer: ReturnType<typeof setTimeout> | undefined;
  let expiryTimer: ReturnType<typeof setTimeout> | undefined, refreshPromise: Promise<boolean> | null = null;
  const storageKey = computed(() => options.ownerId.value && options.projectId.value
    ? `vimix.studio.storyboard-results.v1:${options.ownerId.value}:${options.projectId.value}` : null);
  const current = () => {
    const version = revision, owner = options.ownerId.value, project = options.projectId.value, token = getToken();
    return () => mounted && version === revision && owner === options.ownerId.value && project === options.projectId.value && token === getToken();
  };
  function report(message: string) { error.value = message; options.onError?.(message); }
  function stopPolling() { if (pollingTimer) clearTimeout(pollingTimer); pollingTimer = undefined; }
  function stopExpiry() { if (expiryTimer) clearTimeout(expiryTimer); expiryTimer = undefined; }
  function persist(): boolean {
    if (!storageKey.value || storageBlocked.value) return false;
    try {
      localStorage.setItem(storageKey.value, JSON.stringify({ version: 1, ownerId: options.ownerId.value!,
        projectId: options.projectId.value!, records: records.value } satisfies ResultJournal));
      return true;
    } catch { storageBlocked.value = true; report("分镜生成记录保存失败，请恢复本机存储后重试。"); return false; }
  }
  function restore() {
    if (!storageKey.value) return;
    try {
      const raw = localStorage.getItem(storageKey.value); if (!raw) return;
      const saved = JSON.parse(raw) as ResultJournal;
      if (saved.version !== 1 || saved.ownerId !== options.ownerId.value || saved.projectId !== options.projectId.value
        || !Array.isArray(saved.records) || saved.records.length > MAX_RECORDS || !saved.records.every(validRecord)
        || new Set(saved.records.map(record => record.planId)).size !== saved.records.length) throw Error("invalid result journal");
      records.value = saved.records;
    } catch { storageBlocked.value = true; report("分镜生成记录无法读取，原记录已保留，请先核实原项目任务。"); }
  }
  async function calculateSignatures() {
    const version = ++signatureRevision, check = current();
    if (options.ready?.value === false) { signatures.value = {}; return; }
    const source = JSON.parse(JSON.stringify(options.document.value)) as StudioDocument;
    const inputs = new Map<string, string>();
    for (const [index, shot] of source.shots.entries()) {
      try { inputs.set(shot.id, semantic(source, shot, index)); }
      catch { /* Invalid current bindings must never display another version's results. */ }
    }
    const retained = Object.fromEntries([...inputs].flatMap(([id, input]) => signatureInputs.get(id) === input && signatures.value[id]
      ? [[id, signatures.value[id]]] : []));
    signatures.value = retained;
    const values = await Promise.all([...inputs].map(async ([id, input]) => {
      try { return [id, retained[id] ?? await digest(input)] as const; } catch { return null; }
    }));
    if (check() && version === signatureRevision) { signatureInputs = inputs; signatures.value = Object.fromEntries(values.filter(value => value !== null)); }
  }
  const applicable = computed(() => {
    const output = new Map<string, { record: BoardRecord; binding: ShotBinding }>();
    if (options.ready?.value === false) return output;
    for (const record of [...records.value].sort((a, b) => b.createdAt - a.createdAt || b.planId - a.planId))
      for (const binding of record.bindings)
        if (!output.has(binding.localShotId) && signatures.value[binding.localShotId] === binding.signature)
          output.set(binding.localShotId, { record, binding });
    return output;
  });
  const visible = computed(() => {
    const images: Record<string, CanvasCandidate> = Object.create(null), videos: Record<string, CanvasCandidate> = Object.create(null);
    const bindings = new Map([...applicable.value].map(([local, value]) => [`${value.record.planId}:${value.binding.backendShotId}`, local]));
    for (const candidate of [...candidates.value].sort((a, b) => b.candidateId - a.candidateId)) {
      const local = bindings.get(`${candidate.planVersionId}:${candidate.shotId}`);
      if (!local || candidate.isDev || !["AVAILABLE", "SAVED"].includes(candidate.status)
        || typeof candidate.previewUrl !== "string" || !candidate.previewUrl.trim()
        || candidate.status !== "SAVED" && (!Number.isFinite(Date.parse(candidate.expiresAt)) || Date.parse(candidate.expiresAt) <= now.value)) continue;
      const target = candidate.kind === "IMAGE" ? images : candidate.kind === "VIDEO" ? videos : null;
      if (target && !target[local]) target[local] = candidate;
    }
    return { images, videos };
  });
  const generatedImages = computed(() => visible.value.images), generatedVideos = computed(() => visible.value.videos);
  function scheduleExpiry() {
    stopExpiry();
    const next = candidates.value.filter(candidate => candidate.status === "AVAILABLE")
      .map(candidate => Date.parse(candidate.expiresAt)).filter(value => Number.isFinite(value) && value > now.value).sort((a, b) => a - b)[0];
    if (next !== undefined) expiryTimer = setTimeout(() => { now.value = Date.now(); scheduleExpiry(); }, Math.max(1, Math.min(2_147_483_647, next - Date.now() + 1)));
  }
  function shouldPoll(record: BoardRecord): boolean {
    if (record.phase === "RUNNING") return true;
    if (record.phase === "WAITING") return now.value - record.createdAt < WAITING_GRACE_MS;
    return record.terminalAt !== undefined && now.value - record.terminalAt < DELIVERY_GRACE_MS;
  }
  function schedule() {
    stopPolling();
    const interval = options.pollIntervalMs ?? 3000;
    if (interval > 0 && options.ready?.value !== false && records.value.some(shouldPoll))
      pollingTimer = setTimeout(() => { void refreshResults(); }, interval);
  }
  function projectMessages(messages: MessageView[]): CanvasCandidate[] {
    const tasks = new Map<number, { task: TaskView; createdAt: string }>();
    for (const message of messages) for (const task of [message.task, message.chatTask])
      if (task) tasks.set(task.id, { task, createdAt: message.createdAt });
    records.value = records.value.map(record => {
      const matching = [...tasks.values()].filter(({ task }) => task.planVersionId === record.planId);
      if (!matching.length) return record;
      return matching.some(({ task }) => active(task.status)) ? { ...record, phase: "RUNNING", terminalAt: undefined }
        : { ...record, phase: "FINISHED", terminalAt: record.terminalAt ?? now.value };
    });
    if (records.value.length) persist();
    return [...tasks.values()].flatMap(({ task, createdAt }) => (task.candidates ?? []).map(candidate => ({
      candidateId: candidate.id, kind: candidate.kind, title: candidate.title, status: candidate.status,
      taskStatus: task.status, planVersionId: candidate.planVersionId, shotId: candidate.shotId, shotNo: candidate.shotNo,
      previewUrl: candidate.url, thumbnailUrl: candidate.kind === "IMAGE" ? candidate.url : null, textContent: null,
      generatedAt: createdAt, expiresAt: candidate.expiresAt, selectedForCompose: candidate.selectedForCompose,
      selectedForVideo: candidate.selectedForVideo, canRestore: candidate.canRestore,
      restoreUnavailableReason: candidate.restoreUnavailableReason, isDev: candidate.isDev || task.isDev,
    } satisfies CanvasCandidate)));
  }
  async function refreshResults(): Promise<boolean> {
    if (!options.ownerId.value || !options.projectId.value || !records.value.length || options.ready?.value === false) return false;
    if (refreshPromise) return refreshPromise;
    const check = current(), project = options.projectId.value;
    controller?.abort(); controller = new AbortController(); const signal = controller.signal;
    loading.value = true; now.value = Date.now(); error.value = storageBlocked.value ? error.value : "";
    const work = (async () => {
      let success = false;
      try {
        await calculateSignatures();if(!check()||signal.aborted)return false;
        const [messages, history] = await Promise.allSettled([api.messages(project, signal), api.history(project, 1, signal)]);
        if (!check() || signal.aborted) return false;
        let rows: CanvasCandidate[] = [];
        if (messages.status === "fulfilled") { rows = projectMessages(messages.value); success = true; }
        else report(`分镜任务状态读取失败：${errorMessage(messages.reason)}`);
        if (history.status === "fulfilled") {
          let page = history.value; rows.push(...page.candidates); success = true;
          const pageSize = Number.isSafeInteger(page.pageSize) && page.pageSize > 0 ? page.pageSize : 12;
          const targets = new Set([...applicable.value.values()].map(({ record, binding }) => `${record.planId}:${binding.backendShotId}`));
          const observed = new Map<string, Set<string>>();
          const collect = (items: CanvasCandidate[]) => items.forEach(item => {
            const key = `${item.planVersionId}:${item.shotId}`;
            const kinds = observed.get(key) ?? new Set<string>(); kinds.add(item.kind); observed.set(key, kinds);
          });
          collect(rows);
          const complete = () => [...targets].every(target => observed.get(target)?.has("VIDEO") && observed.get(target)?.has("IMAGE"));
          for (let next = 2; !api.resolveLinks && next <= MAX_HISTORY_PAGES && (next - 1) * pageSize < page.total && targets.size && !complete(); next++) {
            page = await api.history(project, next, signal);
            if (!check() || signal.aborted) return false;
            rows.push(...page.candidates); collect(page.candidates);
            if (!page.candidates.length) break;
          }
        } else report(`分镜生成结果读取失败：${errorMessage(history.reason)}`);
        if (!check() || signal.aborted) return false;
        observeCandidateIds(rows);
        if(api.resolveLinks){
          const items:StudioCandidateLink[]=[];
          for(const {record,binding} of applicable.value.values())for(const kind of ["IMAGE","VIDEO"] as const){const candidateId=kind==="IMAGE"?binding.imageCandidateId:binding.videoCandidateId;
            items.push({planVersionId:record.planId,shotId:binding.backendShotId,kind,...(candidateId?{candidateId}:{})});}
          for(let start=0;start<items.length;start+=600){const chunk=items.slice(start,start+600),resolved=checkedCandidateLinks(chunk,await api.resolveLinks(project,chunk,signal));
            if(!check()||signal.aborted)return false;
            for(const item of resolved)if(item.candidate)rows.push(item.candidate);
          }
          success=true;
        }
        if (!success) return false;
        const merged = new Map<number, CanvasCandidate>();
        for (const item of rows) merged.set(item.candidateId, { ...item, isDev: item.isDev || merged.get(item.candidateId)?.isDev === true });
        candidates.value = [...merged.values()];observeCandidateIds(candidates.value);if(records.value.length&&!persist())return false;scheduleExpiry();
        return success;
      } catch (cause) { if (check() && !signal.aborted) report(errorMessage(cause)); return false; }
      finally { if (check()) { loading.value = false; now.value = Date.now(); schedule(); } }
    })();
    refreshPromise = work;
    try { return await work; } finally { if (refreshPromise === work) refreshPromise = null; }
  }
  function observeCandidateIds(rows:CanvasCandidate[]){
    for(const record of records.value)for(const binding of record.bindings)for(const kind of ["IMAGE","VIDEO"] as const){
      const candidate=rows.filter(item=>item.planVersionId===record.planId&&item.shotId===binding.backendShotId&&item.kind===kind&&usableStudioCandidate(item)).sort((a,b)=>b.candidateId-a.candidateId)[0];
      if(candidate){if(kind==="IMAGE")binding.imageCandidateId=candidate.candidateId;else binding.videoCandidateId=candidate.candidateId;}
    }
  }
  async function resolveBackupMedia():Promise<StudioMediaSelection[]>{
    if(storageBlocked.value)throw Error("媒体关联记录无法读取，未保存不完整的项目备份");
    if(!records.value.length)return [];
    const check=current(),projectId=options.projectId.value,live=new Set(options.document.value.shots.map(shot=>shot.id));
    type Backup={record:BoardRecord;binding:ShotBinding;kind:"IMAGE"|"VIDEO";candidateId?:number};
    const chosen=new Map<string,Backup>(),ordered=[...records.value].sort((a,b)=>b.createdAt-a.createdAt||b.planId-a.planId);
    // Prefer the last actual observed file per live shot/kind. Editing the native
    // shot invalidates generation projection, but original co keeps these files.
    for(const knownOnly of [true,false])for(const record of ordered)for(const binding of record.bindings)if(live.has(binding.localShotId))for(const kind of ["IMAGE","VIDEO"] as const){
      const candidateId=kind==="IMAGE"?binding.imageCandidateId:binding.videoCandidateId,key=`${binding.localShotId}:${kind}`;
      if(!chosen.has(key)&&(!knownOnly||candidateId))chosen.set(key,{record,binding,kind,candidateId});
    }
    let rows:CanvasCandidate[]=[];
    if(api.resolveLinks&&projectId){
      const items=[...chosen.values()].map(item=>({planVersionId:item.record.planId,shotId:item.binding.backendShotId,kind:item.kind,...(item.candidateId?{candidateId:item.candidateId}:{})}));
      const signal=new AbortController().signal;
      for(let start=0;start<items.length;start+=600){const chunk=items.slice(start,start+600),result=checkedCandidateLinks(chunk,await api.resolveLinks(projectId,chunk,signal));if(!check())throw Error("项目已变化，未保存不完整的项目备份");
        for(const item of result){if(item.candidate)rows.push(item.candidate);}
      }
    }else if(!await refreshResults())throw Error("分镜媒体无法核实，未保存不完整的项目备份");else rows=candidates.value;
    if(!check()||storageBlocked.value)throw Error("项目或媒体关联已变化，未保存不完整的项目备份");
    const output=new Map<string,StudioMediaSelection>();
    for(const item of chosen.values()){
      const matching=rows.filter(candidate=>candidate.planVersionId===item.record.planId&&candidate.shotId===item.binding.backendShotId&&candidate.kind===item.kind&&(!item.candidateId||candidate.candidateId===item.candidateId));
      const actual=matching.filter(candidate=>usableStudioCandidate(candidate)).sort((a,b)=>b.candidateId-a.candidateId)[0];
      if(!actual){if(item.candidateId||matching.some(candidate=>candidate.status!=="PENDING"))throw Error("已交付分镜的生成结果无法核实或已不可用，未保存不完整的项目备份");continue;}
      const selection=output.get(item.binding.localShotId)??{shotId:item.binding.localShotId};
      if(item.kind==="IMAGE"){selection.imageCandidateId=actual.candidateId;item.binding.imageCandidateId=actual.candidateId;}else{selection.videoCandidateId=actual.candidateId;item.binding.videoCandidateId=actual.candidateId;}output.set(item.binding.localShotId,selection);
    }
    if(!persist())throw Error("分镜媒体关联保存失败，未保存不完整的项目备份");
    return options.document.value.shots.map(shot=>output.get(shot.id)??{shotId:shot.id});
  }
  async function register(plan: PlanDetail, sourceDocument: StudioDocument = options.document.value): Promise<boolean> {
    if (registering.value || storageBlocked.value || options.ready?.value === false || !options.ownerId.value || !options.projectId.value) return false;
    const check = current(), source = JSON.parse(JSON.stringify(sourceDocument)) as StudioDocument;
    registering.value = true; error.value = "";
    try {
      if (plan.plan.projectId !== options.projectId.value || plan.plan.outputKind !== "VIDEO" || plan.plan.aspectRatio !== source.settings.aspectRatio
        || !Number.isSafeInteger(plan.plan.id) || plan.plan.id <= 0
        || plan.plan.scriptText !== source.script || !source.shots.length || source.shots.length > 120 || plan.shots.length !== source.shots.length
        || new Set(source.shots.map(shot => shot.id)).size !== source.shots.length || new Set(plan.shots.map(shot => shot.id)).size !== plan.shots.length)
        throw Error("分镜生成方案与当前项目或原文不一致。");
      const bindings = await Promise.all(source.shots.map(async (shot, index) => {
        const saved = plan.shots[index]!;
        if (!Number.isSafeInteger(saved.id) || saved.id <= 0 || saved.shotNo !== index + 1 || saved.planVersionId !== plan.plan.id
          || saved.durationMs !== Math.round(shot.durationSeconds * 1000)
          || saved.prompt !== compileShotPrompt(shot, source.assets, source.settings.visualStyle)
          || (plan.firstFrameAssets?.[String(saved.id)]??null)!==(shot.firstFrameSource==="PREVIOUS_TAIL"?null:shot.firstFrameAssetId??null)
          || JSON.stringify(plan.shotAssets[String(saved.id)] ?? []) !== JSON.stringify(resolveShotAssets(shot, source.assets).map(binding => binding.assetId)))
          throw Error("分镜生成方案与当前镜头或参考素材不一致。");
        return { backendShotId: saved.id, localShotId: shot.id, signature: await digest(semantic(source, shot, index)) };
      }));
      if (!check()) return false;
      const unchanged = options.document.value.shots.length === source.shots.length && source.shots.every((shot, index) => {
        const currentShot = options.document.value.shots[index];
        return currentShot?.id === shot.id && semantic(options.document.value, currentShot, index) === semantic(source, shot, index);
      });
      if (!unchanged) throw Error("分镜内容已变化，请按当前内容重新生成。");
      const previous = records.value.find(record => record.planId === plan.plan.id);
      if (previous && JSON.stringify(previous.bindings.map(({backendShotId,localShotId,signature})=>({backendShotId,localShotId,signature}))) !== JSON.stringify(bindings)) throw Error("原分镜生成记录已绑定其他内容，请核实原请求。");
      if (!previous) {
        const retained = [...records.value];
        if (retained.length >= MAX_RECORDS) {
          const oldest = retained.findIndex(record => !shouldPoll(record));
          if (oldest < 0) throw Error("待核实的分镜生成记录过多，请先处理原任务。");
          retained.splice(oldest, 1);
        }
        records.value = [...retained, { planId: plan.plan.id, createdAt: Date.now(), phase: "WAITING", bindings }];
      }
      if (!persist()) return false;
      await calculateSignatures();
      if (!check()) return false;
      void refreshResults(); schedule(); return true;
    } catch (cause) { if (check()) report(errorMessage(cause)); return false; }
    finally { if (check()) registering.value = false; }
  }
  watch(() => options.document.value, () => { void calculateSignatures(); }, { deep: true, flush: "sync" });
  watch(() => options.ready?.value, value => {
    if (value === false) {
      revision++; signatureRevision++; controller?.abort(); controller = null; refreshPromise = null;
      signatures.value = {}; loading.value = false; registering.value = false; stopPolling();
    }
    else { void calculateSignatures(); void refreshResults(); }
  });
  watch([options.ownerId, options.projectId], () => {
    revision++; signatureRevision++; controller?.abort(); controller = null; stopPolling(); stopExpiry(); refreshPromise = null;
    records.value = []; candidates.value = []; signatures.value = {}; signatureInputs = new Map(); error.value = ""; storageBlocked.value = false;
    loading.value = false; registering.value = false; now.value = Date.now();
    restore(); void calculateSignatures(); void refreshResults();
  }, { immediate: true, flush: "sync" });
  onScopeDispose(() => { mounted = false; revision++; signatureRevision++; controller?.abort(); stopPolling(); stopExpiry(); });
  return { register, refreshResults, resolveBackupMedia, generatedImages, generatedVideos, loading, registering, error, storageBlocked,
    registeredPlanIds: computed(() => records.value.map(record => record.planId)) };
}
