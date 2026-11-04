import { computed, onScopeDispose, ref, watch, type Ref } from "vue";
import { getToken, errorMessage } from "@/api/http";
import { assetImageInputIssue, missingAssetGenerationOrder, assetWorkflowSignature, assetWorkflowSignatureMatches, assetWorkflowGeneratedResultMatches,hasAssetImage, hasFinishedAssetImage, assetIsLocked } from "@/creation/asset-workflow";
import type { CreationAsset } from "@/creation/types";
import type { StudioDocument } from "@/creation/studio-document";
import type { Asset } from "@/types/content";
import type { CanvasCandidate } from "@/types/creative";

interface Generation {
  prepare(assets: CreationAsset[]): Promise<void>;
  refreshResults(): Promise<boolean>;
  retryPendingSubmission(): Promise<void>;
  adoptResult(asset: CreationAsset): Promise<Asset | null>;
  availableResults: Readonly<Ref<Record<string, CanvasCandidate>>>;
  verifiedResults?: Readonly<Ref<Record<string, CanvasCandidate>>>;
  generatingIds: Readonly<Ref<string[]>>;
  finishedWithoutResultIds: Readonly<Ref<string[]>>;
  hasPendingSubmission: Readonly<Ref<boolean>>;
  busy: Readonly<Ref<boolean>>;
  error: Readonly<Ref<string>>;
  verifyingIds?: Readonly<Ref<string[]>>;
  recoverable?: Readonly<Ref<boolean>>;
  recoveryBlocked?: Readonly<Ref<boolean>>;
  latestFailures?: Readonly<Ref<Record<string,{errorCode:string|null;reason:string;taskId:number}>>>;
  recoverMissingResults?(automatic?:boolean):Promise<boolean>;
}
export interface StudioAssetPipelineOptions {
  ownerId: Readonly<Ref<number | null>>;
  projectId: Readonly<Ref<number | null>>;
  document: Ref<StudioDocument>;
  /** External reconciliation waits for the current project's saved document. */
  ready?: Readonly<Ref<boolean>>;
  generation: Generation;
  save(): Promise<boolean>;
  onError?(message: string): void;
  onErrorCleared?(previous:string):void;
  onComplete?(): unknown;
  /** Free result adoption also runs for restored/paused and individually generated batches. */
  autoFill?: boolean;
  autoLock?: boolean;
  pollIntervalMs?: number;
}
interface PipelineItem { id: string; signature: string; state: "QUEUED" | "REQUESTED" | "DONE" }
interface PipelineJournal {
  version: 1; ownerId: number; projectId: number; id: string; sourceScript: string; visualStyle: string;
  state: "RUNNING" | "PAUSED" | "STOPPED" | "COMPLETED"; autoLock: boolean;
  items: PipelineItem[]; waves: string[][]; currentWave?: string[]; message: string;
}

/** Durable missing-setting queue. It never retries an ambiguous submission under a new request key. */
export function useStudioAssetPipeline(options: StudioAssetPipelineOptions) {
  const results = options.generation.verifiedResults ?? options.generation.availableResults;
  const journal = ref<PipelineJournal | null>(null), error = ref(""), storageBlocked = ref(false);
  const running = computed(() => journal.value?.state === "RUNNING");
  const hasPending = computed(() => !!journal.value && journal.value.state !== "COMPLETED");
  const completed = computed(() => journal.value?.items.filter(item => item.state === "DONE").length ?? 0);
  const total = computed(() => journal.value?.items.length ?? 0);
  const status = computed(() => !journal.value ? "" : `${completed.value} / ${total.value} · ${
    journal.value.state === "COMPLETED" ? "设定已完成" : journal.value.state === "STOPPED" ? "已停止后续生成"
      : journal.value.state === "PAUSED" ? "等待处理" : "正在生成设定"}`);
  const storageKey = computed(() => options.ownerId.value && options.projectId.value
    ? `vimix.studio.asset-pipeline.v1:${options.ownerId.value}:${options.projectId.value}` : null);
  let mounted = true, scopeRevision = 0, driving = false,needsSave=false,readFailures=0, timer: ReturnType<typeof setTimeout> | undefined;
  const current = () => {
    const version = scopeRevision, owner = options.ownerId.value, project = options.projectId.value, token = getToken();
    return () => mounted && version === scopeRevision && owner === options.ownerId.value && project === options.projectId.value && token === getToken();
  };
  function report(message: string) { error.value = message; options.onError?.(message); }
  function cancelTimer() { if (timer) clearTimeout(timer); timer = undefined; }
  function persist(): boolean {
    if (!journal.value || !storageKey.value || storageBlocked.value) return false;
    try { localStorage.setItem(storageKey.value, JSON.stringify(journal.value)); return true; }
    catch { storageBlocked.value = true; report("设定生成队列无法保存，请恢复本机存储后核实原任务。"); return false; }
  }
  function pause(message: string) {
    if (journal.value) { journal.value.state = "PAUSED"; journal.value.message = message; persist(); }
    cancelTimer(); report(message);
  }
  function reconcileCompleted(value:PipelineJournal):boolean{
    if(!mounted||journal.value!==value||storageBlocked.value||needsSave||options.ready?.value===false)return false;
    if(options.document.value.script!==value.sourceScript||options.document.value.settings.visualStyle!==value.visualStyle)return false;
    const adopted:PipelineItem[]=[];
    for(const item of value.items){
      const asset=options.document.value.assets.find(asset=>asset.id===item.id);
      if(!asset)return false;
      if(item.state==="DONE"){
        if(!assetWorkflowSignatureMatches(asset,item.signature))return false;
      }else if(assetWorkflowGeneratedResultMatches(asset,item.signature))adopted.push(item);
      else if(!assetWorkflowSignatureMatches(asset,item.signature))return false;
    }
    const previousItems=adopted.map(item=>({item,state:item.state,signature:item.signature}));
    const previousState=value.state,previousWave=value.currentWave,previousMessage=value.message;
    for(const item of adopted){item.state="DONE";item.signature=assetWorkflowSignature(options.document.value.assets.find(asset=>asset.id===item.id)!);}
    const newlyComplete=value.state!=="COMPLETED"&&value.items.every(item=>item.state==="DONE");
    if(newlyComplete){value.state="COMPLETED";value.currentWave=undefined;value.message="";cancelTimer();}
    if((adopted.length||newlyComplete)&&!persist()){
      previousItems.forEach(({item,state,signature})=>{item.state=state;item.signature=signature;});
      value.state=previousState;value.currentWave=previousWave;value.message=previousMessage;return false;
    }
    if(newlyComplete){
      const previous=error.value;error.value="";if(previous)options.onErrorCleared?.(previous);
      Promise.resolve(options.onComplete?.()).catch(cause=>{if(journal.value===value)report(errorMessage(cause));});
    }
    return value.state==="COMPLETED";
  }
  function assertCurrentInputs(value: PipelineJournal) {
    if (options.document.value.script !== value.sourceScript || options.document.value.settings.visualStyle !== value.visualStyle)
      throw Error("剧本或画风已变化，队列已暂停，请核实原任务后重新选择设定。");
    for (const item of value.items) {
      const asset = options.document.value.assets.find(asset => asset.id === item.id);
      if (!asset || !assetWorkflowSignatureMatches(asset,item.signature)) throw Error("队列中的设定已变化，原生成结果已保留，请先核实。");
      const issue = item.state !== "DONE" && assetImageInputIssue(asset);
      if (issue) throw Error(issue);
    }
  }
  function schedule() {
    cancelTimer(); const interval = options.pollIntervalMs ?? 3000;
    if (running.value && interval > 0) timer = setTimeout(async () => {
      const check = current(),saved=journal.value;
      try{
        if(!await options.generation.refreshResults())throw Error(options.generation.error.value||"原设定图状态读取失败");
        if(!check()||journal.value!==saved||!running.value)return;
        readFailures=0;void drive();
      }catch(cause){
        if(!check()||journal.value!==saved||!running.value)return;
        if(++readFailures>=3)pause(`原设定图状态连续读取失败，自动刷新已暂停，请手动核实原请求。${errorMessage(cause)}`);
        else schedule();
      }
    }, interval);
  }
  async function drive(): Promise<void> {
    if (driving || !running.value || storageBlocked.value || options.generation.busy.value) return;
    const value = journal.value!, check = current(); driving = true;
    try {
      if(reconcileCompleted(value))return;
      assertCurrentInputs(value);
      while (check() && journal.value === value && running.value) {
        const remaining=value.items.filter(item=>item.state!=="DONE").map(item=>item.id);
        value.currentWave=remaining.length?remaining:undefined;
        if (value.currentWave?.length) {
          for (const id of value.currentWave) {
            const item = value.items.find(item => item.id === id)!;
            if (item.state === "DONE") continue;
            const asset = options.document.value.assets.find(asset => asset.id === id)!;
            if (!results.value[id]) continue;
            const candidateId=results.value[id]!.candidateId;
            const result = await options.generation.adoptResult(asset);
            if (!check() || journal.value !== value || !running.value) return;
            assertCurrentInputs(value);
            if (!result) throw Error(options.generation.error.value || "设定图未能固定，结果已保留，请重试。");
            if (result.assetType !== "IMAGE" || !Number.isSafeInteger(result.id) || result.id <= 0 || !result.url?.trim())
              throw Error("素材库没有返回可用设定图，原设定已保留。");
            const next: CreationAsset = { ...asset, ...(!asset.imageSource && hasAssetImage(asset) && !asset.mainReferenceAssetId ? {mainReferenceAssetId:asset.assetId,mainReferenceImageUrl:asset.imageUrl} : {}), assetId: result.id, imageUrl: result.url, imageCandidateId:candidateId, imageSource: "GENERATED", ...(value.autoLock ? { identityLocked: true } : {}) };
            needsSave=true;
            options.document.value = { ...options.document.value, assets: options.document.value.assets.map(asset => asset.id === id ? next : asset) };
            item.state = "DONE"; item.signature = assetWorkflowSignature(next);
            if (!persist()) return;
            if (!await options.save()) throw Error("设定图已保留在本机，请先解决项目同步问题。");
            if (!check() || journal.value !== value || !running.value) return;
            needsSave=false;
            assertCurrentInputs(value);
          }
          const waiting = value.currentWave.filter(id => value.items.find(item => item.id === id)!.state !== "DONE");
          if (waiting.length) {
            if (options.generation.hasPendingSubmission.value) throw Error("原设定图提交仍待核实，请使用继续队列核实原请求。");
            // 本批 30 worker 和身份依赖由同一冻结任务执行；不等待整类图片后再提交下一类。
            if (options.generation.generatingIds.value.length) return;
            if(options.generation.recoverable?.value&&options.generation.recoverMissingResults){
              await options.generation.recoverMissingResults(true);
              if(!check()||journal.value!==value||!running.value)return;
              if(waiting.some(id=>!!results.value[id]))continue;
              if(options.generation.recoveryBlocked?.value)throw Error("原设定图结果仍待核实，请继续找回原结果，已完成设定保留。");
            }
            const queued=waiting.filter(id=>value.items.find(item=>item.id===id)!.state==="QUEUED");
            if (queued.length) {
              queued.forEach(id=>{ value.items.find(item=>item.id===id)!.state="REQUESTED"; });
              if (!persist()) return;
              await options.generation.prepare(queued.map(id=>options.document.value.assets.find(asset=>asset.id===id)!));
              if (!check() || journal.value!==value || !running.value) return;
              if (options.generation.error.value) throw Error(options.generation.error.value);
              if (options.generation.hasPendingSubmission.value) throw Error("原设定图提交仍待核实，请使用继续队列核实原请求。");
              if (!queued.some(id=>options.generation.generatingIds.value.includes(id) || results.value[id]))
                throw Error("设定图提交尚未核实，已暂停后续生成。");
              continue;
            }
            if (waiting.some(id => options.generation.finishedWithoutResultIds.value.includes(id)))
              throw Error("部分设定图未生成成功，已完成的设定保留；继续队列仅重试未完成项。");
            return;
          }
          value.currentWave = undefined;
          if (!persist()) return;
        }
        if (value.items.every(item=>item.state==="DONE")) {
          value.state = "COMPLETED"; value.message = "";
          if (!persist()) return;
          cancelTimer(); Promise.resolve(options.onComplete?.()).catch(cause => { if (check()) report(errorMessage(cause)); }); return;
        }
      }
    } catch (cause) { if (check() && journal.value === value) pause(errorMessage(cause)); }
    finally { driving = false; if (check() && running.value) schedule(); }
  }
  async function fillCompleted(): Promise<void> {
    if (!options.autoFill || running.value || driving || options.generation.busy.value) return;
    const check=current();driving=true;
    try {
      if(journal.value)reconcileCompleted(journal.value);
      for (const id of Object.keys(results.value)) {
        const asset=options.document.value.assets.find(asset=>asset.id===id);
        const candidate=results.value[id];
        if (!asset || !candidate || assetImageInputIssue(asset) || assetIsLocked(asset) || hasFinishedAssetImage(asset)&&asset.imageSource!=="GENERATED" || asset.imageCandidateId===candidate.candidateId) continue;
        const signature=assetWorkflowSignature(asset),result=await options.generation.adoptResult(asset);
        if (!check()) return;
        const now=options.document.value.assets.find(asset=>asset.id===id);
        if (!result || !now || signature!==assetWorkflowSignature(now)) continue;
        if(result.assetType!=="IMAGE"||!Number.isSafeInteger(result.id)||result.id<=0||!result.url?.trim())continue;
        const next:CreationAsset={...now,...(!now.imageSource&&hasAssetImage(now)&&!now.mainReferenceAssetId
          ? {mainReferenceAssetId:now.assetId,mainReferenceImageUrl:now.imageUrl} : {}),assetId:result.id,imageUrl:result.url,imageCandidateId:candidate.candidateId,imageSource:"GENERATED",...(options.autoLock ? {identityLocked:true} : {})};
        needsSave=true;
        options.document.value={...options.document.value,assets:options.document.value.assets.map(item=>item.id===id?next:item)};
        const item=journal.value?.items.find(item=>item.id===id&&assetWorkflowSignatureMatches(now,item.signature));
        if(item){item.state="DONE";item.signature=assetWorkflowSignature(next);persist();}
        if(!await options.save())throw Error("设定图已回填到本机，请先完成项目同步。");
        if(!check())return;
        needsSave=false;
      }
      if(journal.value&&journal.value.items.every(item=>item.state==="DONE")){
        reconcileCompleted(journal.value);
      }
    } catch(cause){if(check())report(errorMessage(cause));}
    finally{driving=false;}
  }
  async function start(assets?: CreationAsset[], autoLock = options.autoLock ?? false): Promise<boolean> {
    if (running.value || driving || storageBlocked.value) return false;
    if (hasPending.value) { report("已有设定队列，请先继续或处理原队列。"); return false; }
    if (!options.ownerId.value || !options.projectId.value) { report("请先保存为创作项目，再生成全部设定。"); return false; }
    const check = current(); error.value = "";readFailures=0;
    try {
      const targets = missingAssetGenerationOrder(options.document.value.assets, assets?.map(asset => asset.id));
      journal.value = { version: 1, ownerId: options.ownerId.value, projectId: options.projectId.value, id: crypto.randomUUID(),
        sourceScript: options.document.value.script, visualStyle: options.document.value.settings.visualStyle, state: "RUNNING", autoLock,
        items: targets.map(asset => ({ id: asset.id, signature: assetWorkflowSignature(asset), state: "QUEUED" })),
        waves: targets.length ? [targets.map(asset=>asset.id)] : [], message: "" };
      if (!persist()) return false;
      if (!await options.save()) throw Error("当前设定尚未保存，请先解决同步问题。");
      if (!check()) return false;
      needsSave=false;
      if(!await options.generation.refreshResults())throw Error(options.generation.error.value||"原设定图状态读取失败，请核实原任务。");
      if (!check()) return false;
      await drive(); return running.value || journal.value?.state === "COMPLETED";
    } catch (cause) { if (check()) pause(errorMessage(cause)); return false; }
  }
  /** Add missing settings of any category without restarting the active, frozen batch. */
  async function enqueue(assets: CreationAsset[]): Promise<boolean> {
    if(journal.value)reconcileCompleted(journal.value);
    if (!hasPending.value) return start(assets);
    const value = journal.value;
    if (!value || storageBlocked.value) return false;
    try {
      assertCurrentInputs(value);
      const additions = missingAssetGenerationOrder(options.document.value.assets, assets.map(asset => asset.id))
        .filter(asset => !value.items.some(item => item.id === asset.id));
      if (value.items.length + additions.length > 300) throw Error("设定队列最多300项");
      value.items.push(...additions.map(asset => ({ id: asset.id, signature: assetWorkflowSignature(asset), state: "QUEUED" as const })));
      if (additions.length) value.waves.push(additions.map(asset => asset.id));
      if (!persist()) return false;
      if (!running.value) return resume();
      void drive();
      return true;
    } catch (cause) { report(errorMessage(cause)); return false; }
  }
  const activity = computed(() => (journal.value?.items ?? []).flatMap(item => {
    const asset = options.document.value.assets.find(asset => asset.id === item.id);
    if (!asset) return [];
    const state = item.state === "DONE" ? "DONE" : options.generation.verifyingIds?.value.includes(item.id) ? "VERIFYING" : options.generation.finishedWithoutResultIds.value.includes(item.id) ? "FAILED"
      : results.value[item.id] ? "FILLING" : options.generation.generatingIds.value.includes(item.id) ? "RUNNING"
      : item.state === "QUEUED" ? "QUEUED" : running.value ? "VERIFYING" : "PAUSED";
    const failure=state==="FAILED"?options.generation.latestFailures?.value[item.id]:undefined;
    const detail=failure?.reason??(state==="VERIFYING"?"上游处理结果尚未确认，正在核实原请求；确认前不会重复生成。":undefined);
    return [{ id: asset.id, kind: asset.kind, name: asset.name, description: asset.description, state,...(detail?{detail}:{}) }];
  }));
  async function resume(): Promise<boolean> {
    if (running.value || driving || !hasPending.value || storageBlocked.value) return false;
    const value = journal.value!, check = current(); error.value = "";readFailures=0;
    try {
      if(reconcileCompleted(value))return true;
      assertCurrentInputs(value);
      if (!await options.save()) throw Error("请先解决项目同步问题，再继续队列。");
      if (!check()) return false;
      needsSave=false;
      if (!await options.generation.refreshResults()) throw Error("请先核实原任务状态，再继续设定队列。");
      if (!check()) return false;
      if(options.generation.recoverable?.value&&options.generation.recoverMissingResults){
        await options.generation.recoverMissingResults(false);if(!check())return false;
        if(options.generation.recoveryBlocked?.value)throw Error("原设定图结果仍待核实，请继续找回原结果，已完成设定保留。");
      }
      if (options.generation.hasPendingSubmission.value) {
        await options.generation.retryPendingSubmission();
        if (!check()) return false;
        if (options.generation.hasPendingSubmission.value) throw Error(options.generation.error.value || "原提交仍待核实。");
      }
      const retry = value.currentWave?.filter(id => value.items.find(item => item.id === id)!.state !== "DONE");
      if (retry?.length && !retry.some(id => options.generation.generatingIds.value.includes(id))
        && retry.some(id => !results.value[id])) {
        retry.forEach(id=>{ if (!results.value[id]) value.items.find(item=>item.id===id)!.state="QUEUED"; });
        value.currentWave = undefined;
      }
      value.state = "RUNNING"; value.message = "";
      if (!persist()) return false;
      await drive(); return running.value || journal.value?.state === "COMPLETED";
    } catch (cause) { if (check()) pause(errorMessage(cause)); return false; }
  }
  function stop() { if (!journal.value || journal.value.state === "COMPLETED") return; journal.value.state = "STOPPED"; journal.value.message = ""; persist(); cancelTimer(); }
  function discard(): boolean {
    if (running.value || driving || !storageKey.value) return false;
    try { localStorage.removeItem(storageKey.value); journal.value = null; error.value = ""; cancelTimer(); return true; }
    catch { storageBlocked.value = true; report("队列记录未能更新，请先恢复本机存储。"); return false; }
  }
  function restore() {
    if (!storageKey.value) return;
    try {
      const raw = localStorage.getItem(storageKey.value); if (!raw) return;
      const value = JSON.parse(raw) as PipelineJournal;
      if (!value || typeof value!=="object" || Array.isArray(value) || value.version !== 1 || value.ownerId !== options.ownerId.value || value.projectId !== options.projectId.value
        || typeof value.id !== "string" || !value.id || typeof value.sourceScript !== "string" || typeof value.visualStyle !== "string"
        || typeof value.autoLock !== "boolean" || !["RUNNING", "PAUSED", "STOPPED", "COMPLETED"].includes(value.state)
        || !Array.isArray(value.items) || value.items.length > 300 || new Set(value.items.map(item => item.id)).size !== value.items.length
        || value.items.some(item => !item || typeof item.id !== "string" || typeof item.signature !== "string" || !["QUEUED", "REQUESTED", "DONE"].includes(item.state))
        || !Array.isArray(value.waves) || value.waves.some(wave => !Array.isArray(wave) || !wave.length || wave.length > 300 || wave.some(id => !value.items.some(item => item.id === id)))
        || value.waves.flat().length !== value.items.length || new Set(value.waves.flat()).size !== value.items.length
        || value.currentWave !== undefined && (!Array.isArray(value.currentWave) || value.currentWave.some(id => !value.items.some(item => item.id === id))))
        throw Error("invalid pipeline journal");
      // Older writers saved [] after completion; this is an empty wave, not corrupt work.
      // Normalize only in memory so the original local record remains available.
      if(value.currentWave?.length===0)delete value.currentWave;
      if (value.state === "RUNNING") { value.state = "PAUSED"; value.message = "请继续队列以核实原任务。"; }
      journal.value = value;
    } catch { storageBlocked.value = true; report("本机设定队列无法读取，原记录已保留，请先核实原项目任务。"); }
  }
  watch([options.ownerId, options.projectId], () => {
    scopeRevision++; cancelTimer();readFailures=0;needsSave=false; journal.value = null; error.value = ""; storageBlocked.value = false; restore();
    if(journal.value)reconcileCompleted(journal.value);
  }, { immediate: true, flush: "sync" });
  watch([options.generation.availableResults, options.generation.generatingIds, options.generation.finishedWithoutResultIds, options.generation.busy,
    ()=>options.generation.verifyingIds?.value??[],()=>options.generation.latestFailures?.value??{},()=>options.generation.recoverable?.value??false,()=>options.generation.recoveryBlocked?.value??false],
    () => { queueMicrotask(() => {if(!driving&&journal.value)reconcileCompleted(journal.value); if(running.value)void drive();else if(options.autoFill)void fillCompleted(); }); }, { deep: true });
  watch(options.document, () => { queueMicrotask(() => {if(!driving&&journal.value)reconcileCompleted(journal.value); if(running.value)void drive();else if(options.autoFill)void fillCompleted(); }); }, { deep: true });
  watch(()=>options.ready?.value,()=>{if(!driving&&journal.value)reconcileCompleted(journal.value);});
  onScopeDispose(() => { mounted = false; scopeRevision++; cancelTimer(); });
  return { start, enqueue, activity, resume, stop, discard, running, hasPending, status, completed, total, error, storageBlocked, fillCompleted, inputsCurrent:computed(()=>{if(!journal.value)return true;try{assertCurrentInputs(journal.value);return true;}catch{return false;}}) };
}
