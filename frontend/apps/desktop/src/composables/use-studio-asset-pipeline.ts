import { computed, onScopeDispose, ref, watch, type Ref } from "vue";
import { getToken, errorMessage } from "@/api/http";
import { missingAssetGenerationOrder, assetWorkflowSignature, hasAssetImage } from "@/creation/asset-workflow";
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
}
export interface StudioAssetPipelineOptions {
  ownerId: Readonly<Ref<number | null>>;
  projectId: Readonly<Ref<number | null>>;
  document: Ref<StudioDocument>;
  generation: Generation;
  save(): Promise<boolean>;
  onError?(message: string): void;
  onComplete?(): unknown;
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
  let mounted = true, scopeRevision = 0, driving = false, timer: ReturnType<typeof setTimeout> | undefined;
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
  function assertCurrentInputs(value: PipelineJournal) {
    if (options.document.value.script !== value.sourceScript || options.document.value.settings.visualStyle !== value.visualStyle)
      throw Error("剧本或画风已变化，队列已暂停，请核实原任务后重新选择设定。");
    for (const item of value.items) {
      const asset = options.document.value.assets.find(asset => asset.id === item.id);
      if (!asset || assetWorkflowSignature(asset) !== item.signature) throw Error("队列中的设定已变化，原生成结果已保留，请先核实。");
    }
  }
  function schedule() {
    cancelTimer(); const interval = options.pollIntervalMs ?? 3000;
    if (running.value && interval > 0) timer = setTimeout(async () => {
      const check = current();
      await options.generation.refreshResults();
      if (check()) void drive();
    }, interval);
  }
  async function drive(): Promise<void> {
    if (driving || !running.value || storageBlocked.value || options.generation.busy.value) return;
    const value = journal.value!, check = current(); driving = true;
    try {
      assertCurrentInputs(value);
      while (check() && journal.value === value && running.value) {
        value.currentWave=value.items.filter(item=>item.state!=="DONE").map(item=>item.id);
        if (value.currentWave.length) {
          for (const id of value.currentWave) {
            const item = value.items.find(item => item.id === id)!;
            if (item.state === "DONE") continue;
            const asset = options.document.value.assets.find(asset => asset.id === id)!;
            if (!results.value[id]) continue;
            const result = await options.generation.adoptResult(asset);
            if (!check() || journal.value !== value || !running.value) return;
            assertCurrentInputs(value);
            if (!result) throw Error(options.generation.error.value || "设定图未能固定，结果已保留，请重试。");
            if (result.assetType !== "IMAGE" || !Number.isSafeInteger(result.id) || result.id <= 0 || !result.url?.trim())
              throw Error("素材库没有返回可用设定图，原设定已保留。");
            const next: CreationAsset = { ...asset, assetId: result.id, imageUrl: result.url, imageSource: "GENERATED", ...(value.autoLock ? { identityLocked: true } : {}) };
            options.document.value = { ...options.document.value, assets: options.document.value.assets.map(asset => asset.id === id ? next : asset) };
            item.state = "DONE"; item.signature = assetWorkflowSignature(next);
            if (!persist()) return;
            if (!await options.save()) throw Error("设定图已保留在本机，请先解决项目同步问题。");
            if (!check() || journal.value !== value || !running.value) return;
            assertCurrentInputs(value);
          }
          const waiting = value.currentWave.filter(id => value.items.find(item => item.id === id)!.state !== "DONE");
          if (waiting.length) {
            if (options.generation.hasPendingSubmission.value) throw Error("原设定图提交仍待核实，请使用继续队列核实原请求。");
            // 本批 30 worker 和身份依赖由同一冻结任务执行；不等待整类图片后再提交下一类。
            if (waiting.some(id=>options.generation.generatingIds.value.includes(id))) return;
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
  async function start(assets?: CreationAsset[], autoLock = false): Promise<boolean> {
    if (running.value || driving || storageBlocked.value) return false;
    if (hasPending.value) { report("已有设定队列，请先继续或处理原队列。"); return false; }
    if (!options.ownerId.value || !options.projectId.value) { report("请先保存为创作项目，再生成全部设定。"); return false; }
    const check = current(); error.value = "";
    try {
      const targets = missingAssetGenerationOrder(options.document.value.assets, assets?.map(asset => asset.id));
      journal.value = { version: 1, ownerId: options.ownerId.value, projectId: options.projectId.value, id: crypto.randomUUID(),
        sourceScript: options.document.value.script, visualStyle: options.document.value.settings.visualStyle, state: "RUNNING", autoLock,
        items: targets.map(asset => ({ id: asset.id, signature: assetWorkflowSignature(asset), state: "QUEUED" })),
        waves: targets.length ? [targets.map(asset=>asset.id)] : [], message: "" };
      if (!persist()) return false;
      if (!await options.save()) throw Error("当前设定尚未保存，请先解决同步问题。");
      if (!check()) return false;
      await options.generation.refreshResults();
      if (!check()) return false;
      await drive(); return running.value || journal.value?.state === "COMPLETED";
    } catch (cause) { if (check()) pause(errorMessage(cause)); return false; }
  }
  async function resume(): Promise<boolean> {
    if (running.value || driving || !hasPending.value || storageBlocked.value) return false;
    const value = journal.value!, check = current(); error.value = "";
    try {
      assertCurrentInputs(value);
      if (!await options.save()) throw Error("请先解决项目同步问题，再继续队列。");
      if (!check()) return false;
      if (!await options.generation.refreshResults()) throw Error("请先核实原任务状态，再继续设定队列。");
      if (!check()) return false;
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
      if (value.version !== 1 || value.ownerId !== options.ownerId.value || value.projectId !== options.projectId.value
        || typeof value.id !== "string" || !value.id || typeof value.sourceScript !== "string" || typeof value.visualStyle !== "string"
        || typeof value.autoLock !== "boolean" || !["RUNNING", "PAUSED", "STOPPED", "COMPLETED"].includes(value.state)
        || !Array.isArray(value.items) || value.items.length > 300 || new Set(value.items.map(item => item.id)).size !== value.items.length
        || value.items.some(item => !item || typeof item.id !== "string" || typeof item.signature !== "string" || !["QUEUED", "REQUESTED", "DONE"].includes(item.state))
        || !Array.isArray(value.waves) || value.waves.some(wave => !Array.isArray(wave) || !wave.length || wave.length > 300 || wave.some(id => !value.items.some(item => item.id === id)))
        || value.waves.flat().length !== value.items.length || new Set(value.waves.flat()).size !== value.items.length
        || value.currentWave !== undefined && (!Array.isArray(value.currentWave) || !value.currentWave.length || value.currentWave.some(id => !value.items.some(item => item.id === id))))
        throw Error("invalid pipeline journal");
      if (value.state === "RUNNING") { value.state = "PAUSED"; value.message = "请继续队列以核实原任务。"; }
      journal.value = value;
    } catch { storageBlocked.value = true; report("本机设定队列无法读取，原记录已保留，请先核实原项目任务。"); }
  }
  watch([options.ownerId, options.projectId], () => {
    scopeRevision++; cancelTimer(); journal.value = null; error.value = ""; storageBlocked.value = false; restore();
  }, { immediate: true, flush: "sync" });
  watch([options.generation.availableResults, options.generation.generatingIds, options.generation.finishedWithoutResultIds, options.generation.busy],
    () => { if (running.value) queueMicrotask(() => { void drive(); }); }, { deep: true });
  watch(options.document, () => { if (running.value) queueMicrotask(() => { void drive(); }); }, { deep: true });
  onScopeDispose(() => { mounted = false; scopeRevision++; cancelTimer(); });
  return { start, resume, stop, discard, running, hasPending, status, completed, total, error, storageBlocked };
}
