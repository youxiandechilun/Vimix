import { computed, onScopeDispose, ref, watch, type Ref } from "vue";
import { errorMessage, getToken } from "@/api/http";
import type { StudioAiController } from "./use-studio-ai";
import type { StudioDocument } from "@/creation/studio-document";

interface Options {
  ownerId: Readonly<Ref<number | null>>; projectId: Readonly<Ref<number | null>>; document: Readonly<Ref<StudioDocument>>;
  ready: Readonly<Ref<boolean>>; ai: StudioAiController;
  images: { start(): Promise<boolean>; resume(): Promise<boolean>; stop(): void; running: Readonly<Ref<boolean>>; hasPending: Readonly<Ref<boolean>>; error: Readonly<Ref<string>> };
  onReady(): unknown; onError?(message: string): void;
}
interface Journal { version: 1; flow?:"SETUP"|"CALIBRATE"; stage: "IDENTIFY" | "AUDIT" | "DETAIL" | "IMAGES" | "READY"; sourceScript: string;
  taskId: number | null; state: "RUNNING" | "PAUSED"; waitingForStart: boolean }

/** One explicit action authorizes identification, completeness audit and missing-setting images. */
export function useStudioSetupFlow(options: Options) {
  const journal = ref<Journal | null>(null), error = ref(""), storageBlocked = ref(false);
  let mounted = true, revision = 0, driving = false, again = false,intent=0,restoring=false;
  const key = computed(() => options.ownerId.value && options.projectId.value ? `vimix.studio.setup-flow.v1:${options.ownerId.value}:${options.projectId.value}` : null);
  const running = computed(() => journal.value?.state === "RUNNING" && journal.value.stage !== "READY");
  const pending = computed(() => !!journal.value && journal.value.stage !== "READY");
  const status = computed(() => !journal.value ? "" : journal.value.state === "PAUSED" ? "创作流程已暂停" : ({ IDENTIFY: "正在识别角色、场景与物品", AUDIT: "正在校对并补全设定", DETAIL:"正在校准全片分镜", IMAGES: "正在生成设定图", READY: journal.value.flow==="CALIBRATE"?"全片校准已完成":"设定已完成" })[journal.value.stage]);
  const operationFor=(stage:Journal["stage"])=>stage==="IDENTIFY"?"ASSETS":stage==="DETAIL"?"STORYBOARD_DETAIL":"ASSET_AUDIT";
  const operationMatches=(expected:string,actual:string)=>expected===actual||expected==="ASSETS"&&actual==="ORIGINAL_ASSETS"||expected==="ASSET_AUDIT"&&actual==="ORIGINAL_ASSET_COVERAGE";
  const current = () => { const captured = revision,capturedIntent=intent, token = getToken(); return () => mounted && captured === revision && capturedIntent===intent && token === getToken(); };
  function report(message: string) { error.value = message; options.onError?.(message); }
  function persist() { if (!key.value || storageBlocked.value) return false; try { localStorage.setItem(key.value, JSON.stringify(journal.value)); return true; }
    catch { storageBlocked.value = true; report("一键设定进度无法保存，请恢复本机存储后继续。"); return false; } }
  function pause(message: string) { if (journal.value) { journal.value.state = "PAUSED"; persist(); } report(message); }
  async function drive(): Promise<void> {
    if (driving) { again = true; return; }
    if (!journal.value || journal.value.state !== "RUNNING" || journal.value.stage === "READY" || !options.ready.value || storageBlocked.value) return;
    const check = current(); driving = true;
    try {
      const saved = journal.value;
      const active=()=>check()&&journal.value===saved&&saved.state==="RUNNING";
      if (saved.sourceScript !== options.document.value.script) throw Error("剧本已变化，一键设定已暂停，原结果仍保留");
      if (saved.stage === "IMAGES") {
        if (options.images.running.value) return;
        if (saved.waitingForStart) {
          if (!options.images.hasPending.value && !options.images.error.value) { saved.stage = "READY"; persist(); await options.onReady(); }
          else pause(options.images.error.value || "设定图队列已暂停，请继续原队列");
          return;
        }
        saved.waitingForStart = true; if (!persist()) return;
        const success = options.images.hasPending.value ? await options.images.resume() : await options.images.start();
        if (!check()) return;
        if (saved.state !== "RUNNING") return;
        if (!success && !options.images.running.value) pause(options.images.error.value || "设定图队列未完成，请继续原队列");
        else if (!options.images.running.value && !options.images.hasPending.value && !options.images.error.value) { saved.stage = "READY"; persist(); await options.onReady(); }
        return;
      }
      const operation = operationFor(saved.stage);
      if (!saved.taskId) {
        if (!saved.waitingForStart) {
          await options.ai.show(operation); if (!active()) return;
          if (options.ai.activeJob.value || options.ai.uncertain.value) throw Error("请先核实已有AI任务，再继续一键设定");
          saved.waitingForStart = true; if (!persist()) return;
          if (options.ai.canStart.value) await options.ai.start();
          if (!active()) return;
        }
        const job = options.ai.activeJob.value;
        if (!job) { if (options.ai.error.value && !options.ai.uncertain.value) report(options.ai.error.value); return; }
        if (!operationMatches(operation,job.operation) || job.sourceScript !== saved.sourceScript) throw Error("AI任务与一键设定阶段不一致，请核实原任务");
        saved.taskId = job.taskId; saved.waitingForStart = false; if (!persist()) return;
      }
      let job = options.ai.activeJob.value;
      if (job?.taskId !== saved.taskId) { await options.ai.resume(saved.taskId); if (!active()) return; job = options.ai.activeJob.value; }
      if (!job || job.taskId !== saved.taskId || !operationMatches(operation,job.operation)) throw Error("原AI任务暂不可读取，请稍后继续");
      if (["FAILED", "CANCELLED"].includes(job.status)) throw Error(job.errorMessage || "AI阶段未完成，请查看原任务");
      if (job.status !== "SUCCEEDED") return;
      if(!active())return;
      if (!options.ai.appliedTaskIds.value.has(job.taskId) && !await options.ai.applyResult()) throw Error(options.ai.error.value || options.ai.resultError.value || "AI结果尚不可应用");
      if (!active()) return;
      saved.stage = saved.stage === "IDENTIFY" ? job.operation==="ORIGINAL_ASSETS"?"IMAGES":"AUDIT" : saved.stage === "DETAIL" ? "READY" : saved.flow==="CALIBRATE"?job.operation==="ORIGINAL_ASSET_COVERAGE"?"READY":"DETAIL":"IMAGES"; saved.taskId = null; saved.waitingForStart = false;
      if (!persist()) return; options.ai.newRequest(); if (saved.stage === "IMAGES"||saved.stage==="READY") options.ai.close();
      if(saved.stage==="READY")await options.onReady();else again = true;
    } catch (cause) { if (check()) pause(errorMessage(cause)); }
    finally { driving = false; if (again && check()) { again = false; queueMicrotask(() => { void drive(); }); } }
  }
  async function start() {
    if (running.value || storageBlocked.value || !options.ready.value || !key.value || !options.document.value.script.trim()) return;
    if (pending.value) { await resume(); return; }
    journal.value = { version: 1, flow:"SETUP", stage: "IDENTIFY", sourceScript: options.document.value.script, taskId: null, state: "RUNNING", waitingForStart: false };
    error.value = ""; if (persist()) await drive();
  }
  async function startCalibration(){
    if(running.value||pending.value||storageBlocked.value||!options.ready.value||!key.value)return;
    if(options.document.value.script!==options.document.value.analysedScript||options.document.value.storyboardSourceScript!==options.document.value.script||!options.document.value.shots.length){report("请先识别当前剧本并编排分镜");return;}
    journal.value={version:1,flow:"CALIBRATE",stage:"AUDIT",sourceScript:options.document.value.script,taskId:null,state:"RUNNING",waitingForStart:false};
    error.value="";if(persist())await drive();
  }
  async function resume() {
    if (!journal.value || storageBlocked.value || running.value || !options.ready.value||restoring) return;
    const saved=journal.value,check=current();restoring=true;error.value="";
    try{
      if (saved.stage === "IMAGES") saved.waitingForStart = false;
      if(saved.taskId||saved.waitingForStart&&saved.stage!=="IMAGES"){
        await options.ai.show(operationFor(saved.stage));if(!check()||journal.value!==saved)return;
        if(saved.taskId){await options.ai.resume(saved.taskId);if(!check()||journal.value!==saved)return;}
        else if(options.ai.uncertain.value){await options.ai.recover();if(!check()||journal.value!==saved)return;}
        else if(!options.ai.activeJob.value&&options.ai.canStart.value){await options.ai.start();if(!check()||journal.value!==saved)return;}
      }
      if(!check()||journal.value!==saved)return;saved.state="RUNNING";if(persist())await drive();
    }finally{restoring=false;}
  }
  function stop() { intent++;again=false;if (journal.value) { journal.value.state = "PAUSED"; persist(); } options.images.stop(); }
  watch([options.ownerId, options.projectId], () => {
    revision++; journal.value = null; error.value = ""; storageBlocked.value = false; again = false;
    if (!key.value) return;
    try { const raw = localStorage.getItem(key.value); if (!raw) return; const saved = JSON.parse(raw) as Journal;
      if (saved === null) return;
      if (saved.version !== 1 || !["IDENTIFY", "AUDIT", "DETAIL", "IMAGES", "READY"].includes(saved.stage) || typeof saved.sourceScript !== "string"
        || saved.flow!==undefined&&!["SETUP","CALIBRATE"].includes(saved.flow)
        || !["RUNNING", "PAUSED"].includes(saved.state) || typeof saved.waitingForStart !== "boolean"
        || saved.taskId !== null && (!Number.isSafeInteger(saved.taskId) || saved.taskId < 1)) throw Error("invalid setup flow");
      journal.value = { ...saved, state: "PAUSED" };
    } catch { storageBlocked.value = true; report("一键设定记录无法读取，原记录已保留。"); }
  }, { immediate: true, flush: "sync" });
  watch([options.ai.activeJob, options.ai.applying, options.images.running, options.images.hasPending], () => { if (running.value) void drive(); }, { deep: true });
  onScopeDispose(() => { mounted = false; revision++; });
  return { running, pending, status, error, start,startCalibration, resume, stop, storageBlocked };
}
