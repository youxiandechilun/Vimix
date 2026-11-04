import { computed, onScopeDispose, ref, watch, type Ref } from "vue";
import { errorMessage, getToken } from "@/api/http";
import type { StudioAiController } from "./use-studio-ai";
import { isUnnamedAssetDraft, missingAssetImages } from "@/creation/asset-workflow";
import type { StudioDocument } from "@/creation/studio-document";
import { resolvedFailedStudioStoryboard, studioAiAuthoringKey, type StudioAiJob } from "@/creation/studio-ai-result";
import { assertStudioTargetDuration } from "@/creation/studio-target-duration";
import { studioVideoPromptIsCurrent } from "@/creation/studio-video-prompt-source";

interface Options {
  ownerId: Readonly<Ref<number | null>>; projectId: Readonly<Ref<number | null>>; document: Readonly<Ref<StudioDocument>>;
  ready: Readonly<Ref<boolean>>; ai: StudioAiController;
  /** Only a synchronized document can reconcile a different session's applied task. */
  restorationReady?: Readonly<Ref<boolean>>;
  images: { start(): Promise<boolean>; resume(): Promise<boolean>; stop(): void; running: Readonly<Ref<boolean>>; hasPending: Readonly<Ref<boolean>>; error: Readonly<Ref<string>> };
  onReady(): unknown; onError?(message: string): void; onErrorCleared?(previous:string):void;
}
interface Journal { version: 1; flow?:"SETUP"|"CALIBRATE"|"STORYBOARD"|"SCRIPT"|"RECOMMEND"; stage: "RECOMMEND" | "SCRIPT" | "IDENTIFY" | "AUDIT" | "DETAIL" | "BOARD" | "PROMPTS" | "IMAGES" | "READY"; sourceScript: string;
  taskId: number | null; state: "RUNNING" | "PAUSED"; waitingForStart: boolean; imagesThen?: "BOARD" | "READY"; supersededTaskId?:number; videoPromptStage?:true }

/** One explicit action authorizes identification, completeness audit and missing-setting images. */
export function useStudioSetupFlow(options: Options) {
  const journal = ref<Journal | null>(null), error = ref(""), storageBlocked = ref(false);
  let mounted = true, revision = 0, driving = false, again = false,intent=0,restoring=false,restoreOnLoad=false,continueOnLoad=false,readOnlyRecovery=false;
  const key = computed(() => options.ownerId.value && options.projectId.value ? `vimix.studio.setup-flow.v1:${options.ownerId.value}:${options.projectId.value}` : null);
  const running = computed(() => journal.value?.state === "RUNNING" && journal.value.stage !== "READY");
  const pending = computed(() => !!journal.value && journal.value.stage !== "READY");
  const currentStoryboard=computed(()=>!!options.document.value.shots.length
    &&options.document.value.storyboardSourceScript===options.document.value.script);
  const validStoryboardTiming=computed(()=>{
    if(!currentStoryboard.value)return false;
    try{assertStudioTargetDuration(options.document.value);return true;}catch{return false;}
  });
  const missingImages=computed(()=>missingAssetImages(options.document.value.assets).length>0);
  const imagesComplete=computed(()=>options.ready.value&&options.document.value.assets.some(asset=>!isUnnamedAssetDraft(asset))
    &&!missingImages.value&&!options.images.hasPending.value&&!options.images.running.value);
  const awaitingStoryboard=computed(()=>journal.value?.state==="PAUSED"&&journal.value.stage==="IMAGES"&&journal.value.flow==="STORYBOARD"
    &&journal.value.sourceScript===options.document.value.script&&imagesComplete.value&&!validStoryboardTiming.value);
  const awaitingPrompts=computed(()=>journal.value?.state==="PAUSED"&&journal.value.stage==="PROMPTS"&&journal.value.flow==="STORYBOARD"
    &&journal.value.taskId===null&&!journal.value.waitingForStart&&journal.value.sourceScript===options.document.value.script
    &&validStoryboardTiming.value&&promptTargets().length>0);
  const resumeLabel=computed(()=>awaitingStoryboard.value?"继续生成分镜":awaitingPrompts.value?"继续生成视频提示词":"继续原制作");
  const status = computed(() => !journal.value ? "" : awaitingStoryboard.value?"设定已完成，待生成分镜":awaitingPrompts.value?"分镜已完成，待生成视频提示词":journal.value.state === "PAUSED" && journal.value.stage !== "READY" ? "创作流程已暂停" : journal.value.waitingForStart && !journal.value.taskId && journal.value.stage!=="IMAGES" && !options.ai.activeJob.value && !options.ai.loading?.value && !options.ai.canStart.value ? "等待选择文字模型" : ({ RECOMMEND:"正在推荐人物与场景", SCRIPT:"正在创作剧本", IDENTIFY: "正在识别角色、场景与物品", AUDIT: "正在校对并补全设定", DETAIL:"正在校准全片分镜", BOARD:"正在生成分镜", PROMPTS:"正在根据分镜生成视频提示词", IMAGES: "正在生成设定图", READY: journal.value.flow==="RECOMMEND"?"推荐设定已生成，可继续调整":journal.value.flow==="SCRIPT"?"剧本已生成":journal.value.flow==="CALIBRATE"?"全片校准已完成":journal.value.flow==="STORYBOARD"?journal.value.videoPromptStage?"分镜与视频提示词已完成":"分镜已完成":"设定已完成" })[journal.value.stage]);
  const operationFor=(stage:Journal["stage"])=>stage==="RECOMMEND"?"SCRIPT_RECOMMEND":stage==="SCRIPT"?"SCRIPT_CREATE":stage==="IDENTIFY"?"ASSETS":stage==="BOARD"?"STORYBOARD":stage==="PROMPTS"?"VIDEO_PROMPT":stage==="DETAIL"?"STORYBOARD_DETAIL":"ASSET_AUDIT";
  const promptTargets=()=>options.document.value.shots.filter(shot=>!shot.promptOverride&&!studioVideoPromptIsCurrent(options.document.value,shot)).map(shot=>shot.id);
  const afterBoard=(saved:Journal):Journal["stage"]=>saved.videoPromptStage&&promptTargets().length?"PROMPTS":"READY";
  const stageTarget=(stage:Journal["stage"])=>stage==="PROMPTS"?promptTargets():undefined;
  const operationMatches=(expected:string,actual:string)=>expected===actual||expected==="STORYBOARD"&&actual==="ORIGINAL_STORYBOARD"||expected==="ASSETS"&&actual==="ORIGINAL_ASSETS"||expected==="ASSET_AUDIT"&&actual==="ORIGINAL_ASSET_COVERAGE";
  const current = () => { const captured = revision,capturedIntent=intent, token = getToken(); return () => mounted && captured === revision && capturedIntent===intent && token === getToken(); };
  function report(message: string) { error.value = message; options.onError?.(message); }
  function clearError(){const previous=error.value;error.value="";if(previous)options.onErrorCleared?.(previous);}
  function persist() { if (!key.value || storageBlocked.value) return false; try { localStorage.setItem(key.value, JSON.stringify(journal.value)); return true; }
    catch { storageBlocked.value = true; report("一键设定进度无法保存，请恢复本机存储后继续。"); return false; } }
  function pause(message: string) { if (journal.value) { journal.value.state = "PAUSED"; persist(); } report(message); }
  function pauseRejectedStart(saved: Journal) {
    const { ai } = options, message = ai.error.value;
    if (!message || saved.taskId || ai.activeJob.value || ai.uncertain.value || ai.receiptBlocked.value) return false;
    saved.waitingForStart = false;
    pause(message);
    return true;
  }
  async function imagesFinished(saved: Journal) {
    if (missingImages.value) {
      pause("仍有设定缺少可用成品图，请核实原设定图任务后继续"); return;
    }
    saved.stage = saved.flow==="STORYBOARD" ? validStoryboardTiming.value ? afterBoard(saved) : "BOARD" : "READY";
    saved.taskId = null; saved.waitingForStart = false;
    if (!persist()) return;
    if (saved.stage === "READY") await options.onReady();
    else again = true;
  }
  async function drive(): Promise<void> {
    if (driving) { again = true; return; }
    if (!journal.value || journal.value.state !== "RUNNING" || journal.value.stage === "READY" || !options.ready.value || storageBlocked.value) return;
    const check = current(); driving = true;
    try {
      const saved = journal.value;
      const active=()=>check()&&journal.value===saved&&saved.state==="RUNNING";
      if (saved.sourceScript !== options.document.value.script) throw Error("剧本已变化，一键设定已暂停，原结果仍保留");
      if(readOnlyRecovery&&!saved.taskId){pause("上一阶段已完成，可继续原制作");return;}
      if(saved.stage==="PROMPTS"&&!saved.taskId&&!saved.waitingForStart&&!promptTargets().length){saved.stage="READY";if(persist())await options.onReady();return;}
      if (saved.stage === "IMAGES") {
        if (options.images.running.value) return;
        // A restored flow may still await images already saved by its original
        // queue. Continue the next stage without replacing that queue with 0/0.
        if(imagesComplete.value){await imagesFinished(saved);return;}
        if (saved.waitingForStart) {
          if (!options.images.hasPending.value && !options.images.error.value) await imagesFinished(saved);
          else pause(options.images.error.value || "设定图队列已暂停，请继续原队列");
          return;
        }
        saved.waitingForStart = true; if (!persist()) return;
        const success = options.images.hasPending.value ? await options.images.resume() : await options.images.start();
        if (!check()) return;
        if (saved.state !== "RUNNING") return;
        if (!success && !options.images.running.value) pause(options.images.error.value || "设定图队列未完成，请继续原队列");
        else if (!options.images.running.value && !options.images.hasPending.value && !options.images.error.value) await imagesFinished(saved);
        return;
      }
      const operation = operationFor(saved.stage);
      if (!saved.taskId) {
        if (!saved.waitingForStart) {
          await options.ai.show(operation, stageTarget(saved.stage), { background: true }); if (!active()) return;
          const existing=options.ai.activeJob.value;
          if(existing){
            if(!operationMatches(operation,existing.operation)||existing.sourceScript!==saved.sourceScript)
              throw Error("请先核实已有AI任务，再继续一键设定");
          }else{
            if(options.ai.uncertain.value)throw Error("请先核实已有AI任务，再继续一键设定");
            saved.waitingForStart = true; if (!persist()) return;
            if (options.ai.canStart.value) {
              await options.ai.start();
              if (!active() || pauseRejectedStart(saved)) return;
            }
          }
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
      if(options.ai.preparingResult?.value||options.ai.applying.value)return;
      if(!active())return;
      if (!options.ai.appliedTaskIds.value.has(job.taskId) && !await options.ai.applyResult()) throw Error(options.ai.error.value || options.ai.resultError.value || "AI结果尚不可应用");
      if (!active()) return;
      saved.stage = saved.stage === "IDENTIFY" ? job.operation==="ORIGINAL_ASSETS"?"IMAGES":"AUDIT" : saved.stage==="DETAIL"||saved.stage==="BOARD"?afterBoard(saved) : (saved.stage === "RECOMMEND" || saved.stage === "SCRIPT" || saved.stage==="PROMPTS") ? "READY" : saved.flow==="CALIBRATE"?job.operation==="ORIGINAL_ASSET_COVERAGE"?afterBoard(saved):"DETAIL":"IMAGES"; saved.taskId = null; saved.waitingForStart = false;
      if (!persist()) return; if(!readOnlyRecovery)options.ai.newRequest(); if (saved.stage === "IMAGES"||saved.stage==="READY") options.ai.close();
      if(saved.stage==="READY")await options.onReady();else again = true;
    } catch (cause) { if (check()) pause(errorMessage(cause)); }
    finally { if(check()){driving = false; if (again) { again = false; queueMicrotask(() => { void drive(); }); }} }
  }
  async function start() {
    if (running.value || storageBlocked.value || !options.ready.value || !key.value || !options.document.value.script.trim()) return;
    readOnlyRecovery=false;restoreOnLoad=false;
    if (pending.value) { await resume(); return; }
    journal.value = { version: 1, flow:"SETUP", stage: "IDENTIFY", sourceScript: options.document.value.script, taskId: null, state: "RUNNING", waitingForStart: false };
    error.value = ""; if (persist()) await drive();
  }
  async function clearTerminalAttempt(flow:NonNullable<Journal["flow"]>):Promise<boolean>{
    // Another explicit user action can replace a proven terminal attempt;
    // automatic recovery and uncertain requests retain the original identity.
    const saved=journal.value,check=current();
    if(pending.value&&saved&&saved.flow===flow&&saved.taskId&&options.ai.activeJob.value?.taskId!==saved.taskId){
      await options.ai.resume(saved.taskId);
      if(!check()||journal.value!==saved)return false;
    }
    const prior=options.ai.activeJob.value;
    const failedTask = prior && saved?.taskId === prior.taskId && ["FAILED", "CANCELLED"].includes(prior.status);
    const staleUnsubmitted = saved?.state === "PAUSED" && !saved.taskId && !saved.waitingForStart
      && saved.sourceScript !== options.document.value.script && !options.ai.locked.value && !options.ai.receiptBlocked.value;
    if (pending.value && saved?.flow === flow && (failedTask || staleUnsubmitted)
      && !options.ai.uncertain.value && !options.ai.applying.value) {
      journal.value=null;options.ai.newRequest();return persist();
    }
    return true;
  }
  async function startWriting(stage:"SCRIPT"|"RECOMMEND"){
    if(running.value||storageBlocked.value||!options.ready.value||!key.value)return;
    readOnlyRecovery=false;restoreOnLoad=false;
    if(!options.document.value.scriptBrief?.idea.trim()){report("请先填写故事想法");return;}
    if(!await clearTerminalAttempt(stage))return;
    if(pending.value){if(journal.value?.flow!==stage){report("请先完成或停止原制作流程");return;}await resume();return;}
    journal.value={version:1,flow:stage,stage,sourceScript:options.document.value.script,taskId:null,state:"RUNNING",waitingForStart:false};
    error.value="";if(persist())await drive();
  }
  const startScript=()=>startWriting("SCRIPT"),recommendScript=()=>startWriting("RECOMMEND");
  async function startStoryboard(request: { generateMissingImages?: boolean; regenerate?: boolean; planOnly?: boolean } = {}){
    if(running.value||storageBlocked.value||!options.ready.value||!key.value)return;
    readOnlyRecovery=false;restoreOnLoad=false;
    if(options.document.value.script!==options.document.value.analysedScript||!options.document.value.beats.length){report("请先完成剧本输入并进入角色与场景");return;}
    const check=current();
    // Every call here is an explicit generation action, including the cast
    // footer's Next button. Recovery itself still uses resume() and keeps the
    // original request until the server confirms a terminal failure.
    if(!await clearTerminalAttempt("STORYBOARD")||!check())return;
    const saved=journal.value;
    if(saved?.flow==="STORYBOARD"&&saved.stage==="PROMPTS"&&saved.state==="PAUSED"&&!saved.taskId&&!saved.waitingForStart
      &&(request.regenerate||!validStoryboardTiming.value)&&!options.ai.uncertain.value&&!options.ai.locked.value&&!options.ai.receiptBlocked.value){
      journal.value=null;if(!persist())return;
    }
    const missing = !request.planOnly && missingImages.value;
    if (pending.value && journal.value?.flow === "SETUP" && journal.value.stage === "IMAGES"
      && request.generateMissingImages && journal.value.sourceScript === options.document.value.script) {
      journal.value.flow = "STORYBOARD";
      journal.value.videoPromptStage = true;
      journal.value.imagesThen = validStoryboardTiming.value ? "READY" : "BOARD";
      if (!persist()) return;
    }
    if(pending.value&&journal.value?.flow==="SETUP"&&journal.value.stage==="IMAGES"&&!options.images.hasPending.value&&!options.images.running.value){
      journal.value.stage="READY";persist();
    }
    if(pending.value){
      if(journal.value?.flow!=="STORYBOARD"){report("请先完成或停止原设定流程，再进入分镜");return;}
      await resume();return;
    }
    if(missing&&!request.generateMissingImages){report("请先一键生成制作，完成角色、场景与物品的设定图");return;}
    journal.value={version:1,flow:"STORYBOARD",videoPromptStage:true,stage:missing?"IMAGES":validStoryboardTiming.value&&!request.regenerate?(promptTargets().length?"PROMPTS":"READY"):"BOARD",sourceScript:options.document.value.script,taskId:null,state:"RUNNING",waitingForStart:false,
      ...(missing?{imagesThen:validStoryboardTiming.value?"READY" as const:"BOARD" as const}:{})};
    if(journal.value.stage==="READY"){error.value="";if(persist())await options.onReady();return;}
    error.value="";if(persist())await drive();
  }
  function discard(){
    if(running.value||storageBlocked.value||options.ai.uncertain.value||["RUNNING","UNKNOWN"].includes(options.ai.activeJob.value?.status??""))return false;
    if(options.images.hasPending.value)return false;
    if(key.value)localStorage.removeItem(key.value);journal.value=null;error.value="";options.ai.newRequest();return true;
  }
  async function startCalibration(){
    if(running.value||pending.value||storageBlocked.value||!options.ready.value||!key.value)return;
    readOnlyRecovery=false;restoreOnLoad=false;
    if(options.document.value.script!==options.document.value.analysedScript||options.document.value.storyboardSourceScript!==options.document.value.script||!options.document.value.shots.length){report("请先识别当前剧本并编排分镜");return;}
    journal.value={version:1,flow:"CALIBRATE",videoPromptStage:true,stage:"AUDIT",sourceScript:options.document.value.script,taskId:null,state:"RUNNING",waitingForStart:false};
    error.value="";if(persist())await drive();
  }
  async function resume() {
    if (!journal.value || storageBlocked.value || running.value || !options.ready.value||restoring) return;
    const saved=journal.value,check=current();restoring=true;restoreOnLoad=false;readOnlyRecovery=false;error.value="";
    try{
      if(saved.flow==="STORYBOARD"&&saved.stage==="PROMPTS"&&saved.taskId===null&&!saved.waitingForStart
        &&saved.supersededTaskId!==undefined&&saved.sourceScript===options.document.value.script){
        if(!validStoryboardTiming.value){report("当前分镜时长或原文已变化，请重新编排后继续");return;}
        if(!promptTargets().length){saved.stage="READY";if(persist())await options.onReady();return;}
      }
      if(saved.taskId&&typeof options.ai.inspectJob==="function"){
        const previous=await options.ai.inspectJob(saved.taskId);if(!check()||journal.value!==saved)return;
        if(previous&&await reconcileAppliedTask(saved,previous,check))return;
      }
      if (saved.stage === "IMAGES") saved.waitingForStart = false;
      if(saved.taskId||saved.waitingForStart&&saved.stage!=="IMAGES"){
        await options.ai.show(operationFor(saved.stage), stageTarget(saved.stage), { background: true });if(!check()||journal.value!==saved)return;
        if(saved.taskId){await options.ai.resume(saved.taskId);if(!check()||journal.value!==saved)return;}
        else if(options.ai.uncertain.value){await options.ai.recover();if(!check()||journal.value!==saved)return;}
        else if (!options.ai.activeJob.value && options.ai.canStart.value) {
          await options.ai.start();
          if (!check() || journal.value !== saved || pauseRejectedStart(saved)) return;
        }
      }
      if(!check()||journal.value!==saved)return;saved.state="RUNNING";if(persist())await drive();
    }finally{if(check())restoring=false;}
  }
  /** Reattach a previously submitted background task; navigation never authorizes a new stage. */
  async function restorePending(){
    if(!restoreOnLoad||restoring||!journal.value||storageBlocked.value||!options.ready.value||options.restorationReady?.value===false)return;
    const saved=journal.value,check=current();restoreOnLoad=false;restoring=true;readOnlyRecovery=true;
    try{
      if(saved.sourceScript!==options.document.value.script)throw Error("剧本已变化，一键设定已暂停，原结果仍保留");
      if(saved.taskId&&typeof options.ai.inspectJob==="function"){
        const previous=await options.ai.inspectJob(saved.taskId);if(!check()||journal.value!==saved)return;
        if(previous&&await reconcileAppliedTask(saved,previous,check))return;
      }
      await options.ai.show(operationFor(saved.stage),undefined,{background:true,readOnly:true});
      if(!check()||journal.value!==saved)return;
      if(saved.taskId){await options.ai.resume(saved.taskId);if(!check()||journal.value!==saved)return;}
      const job=options.ai.activeJob.value;
      if(!job){if(options.ai.error.value)report(options.ai.error.value);return;}
      if(saved.taskId&&job.taskId!==saved.taskId||!operationMatches(operationFor(saved.stage),job.operation)||job.sourceScript!==saved.sourceScript)
        throw Error("原AI任务与当前流程不一致，原结果保留");
      if(await reconcileAppliedTask(saved,job,check))return;
      if(!check()||journal.value!==saved)return;
      if(!continueOnLoad){
        if(["FAILED","CANCELLED"].includes(job.status))report(job.errorMessage||"AI阶段未完成，请查看原任务");
        return;
      }
      saved.taskId=job.taskId;saved.waitingForStart=false;saved.state="RUNNING";
      if(persist())await drive();
    }catch(cause){if(check()&&journal.value===saved)pause(errorMessage(cause));}
    finally{if(check())restoring=false;}
  }
  async function reconcileAppliedTask(saved:Journal,previous:NonNullable<StudioAiController["activeJob"]["value"]>,check:()=>boolean):Promise<boolean>{
    const synchronized=()=>options.restorationReady?.value!==false;
    if(!["SUCCEEDED","FAILED","CANCELLED"].includes(previous.status)||!synchronized())return false;
    if(reconcileResolvedBoard(saved,previous))return true;
    const snapshot=JSON.stringify(options.document.value),authoredSnapshot=studioAiAuthoringKey(options.document.value),expected=operationFor(saved.stage);
    const applied=[...(options.document.value.calibrationRecords??[])].filter(record=>Number.isSafeInteger(record.taskId)
      &&record.taskId>previous.taskId&&record.sourceScript===saved.sourceScript&&operationMatches(expected,record.operation))
      .sort((left,right)=>right.taskId-left.taskId);
    for(const record of applied){
      if(saved.stage==="BOARD"&&typeof options.ai.inspectAppliedStoryboard==="function"){
        const proof=await options.ai.inspectAppliedStoryboard(record.taskId);if(!check()||journal.value!==saved)return false;
        if(authoredSnapshot!==studioAiAuthoringKey(options.document.value)||!synchronized()){
          pause("核实期间草稿已变化，旧制作记录保留，请按当前内容继续。");return true;
        }
        if(proof?.matches&&proof.job.taskId===record.taskId&&proof.job.projectId===options.projectId.value&&proof.job.status==="SUCCEEDED"
          &&proof.job.sourceScript===saved.sourceScript&&operationMatches(expected,proof.job.operation)&&record.operation===proof.job.operation){
          const nextStage=afterBoard(saved);
          saved.supersededTaskId=previous.taskId;saved.taskId=nextStage==="PROMPTS"?null:proof.job.taskId;saved.stage=nextStage;saved.waitingForStart=false;saved.state=nextStage==="PROMPTS"?"PAUSED":"RUNNING";clearError();
          if(!persist())return true;
          if(nextStage==="PROMPTS"&&!readOnlyRecovery){saved.state="RUNNING";if(persist())await drive();}
          return true;
        }
        continue;
      }
      await options.ai.resume(record.taskId);
      if(!check()||journal.value!==saved)return false;
      if(snapshot!==JSON.stringify(options.document.value)||!synchronized())break;
      const job=options.ai.activeJob.value;
      if(job?.taskId===record.taskId&&job.projectId===options.projectId.value&&job.status==="SUCCEEDED"
        &&job.sourceScript===saved.sourceScript&&operationMatches(expected,job.operation)&&record.operation===job.operation
        &&options.ai.appliedTaskIds.value.has(job.taskId)){
        saved.taskId=job.taskId;saved.waitingForStart=false;saved.state="RUNNING";error.value="";
        if(persist())await drive();return true;
      }
    }
    if(applied.length&&check()&&journal.value===saved)await options.ai.resume(previous.taskId);
    return false;
  }
  function reconcileResolvedBoard(saved:Journal,job:StudioAiJob):boolean{
    if(saved.flow!=="STORYBOARD"||saved.stage!=="BOARD"||saved.taskId!==job.taskId||saved.sourceScript!==job.sourceScript
      ||job.projectId!==options.projectId.value||!options.ready.value||options.restorationReady?.value===false
      ||!resolvedFailedStudioStoryboard(job,options.document.value)||!key.value)return false;
    const nextStage=afterBoard(saved);
    const next:Journal={...saved,stage:nextStage,state:"PAUSED",taskId:null,waitingForStart:false,supersededTaskId:job.taskId};
    try { localStorage.setItem(key.value,JSON.stringify(next)); }
    catch { report("已修复的分镜保留，本机制作进度未能更新。可在分镜页生成视频提示词。");return true; }
    journal.value=next;clearError();return true;
  }
  function reconcileUnsubmittedBoard():void {
    const saved=journal.value,job=options.ai.currentAppliedStoryboard?.value;
    if(!saved||saved.flow!=="STORYBOARD"||saved.stage!=="BOARD"||saved.state!=="PAUSED"||saved.taskId!==null||saved.waitingForStart||restoring||driving
      ||!options.ready.value||options.restorationReady?.value===false||saved.sourceScript!==options.document.value.script
      ||!imagesComplete.value||options.ai.applying.value||options.ai.starting.value||options.ai.launching?.value||options.ai.locked?.value||options.ai.uncertain.value||options.ai.receiptBlocked?.value
      ||!job||job.projectId!==options.projectId.value||job.status!=="SUCCEEDED"||job.sourceScript!==saved.sourceScript
      ||!operationMatches("STORYBOARD",job.operation)||!options.document.value.calibrationRecords?.some(record=>record.taskId===job.taskId&&record.operation===job.operation&&record.sourceScript===saved.sourceScript)
      ||options.ai.recentJobs?.value.some(item=>item.projectId===options.projectId.value&&!["SUCCEEDED","FAILED","CANCELLED"].includes(item.status)))return;
    const selected=options.ai.activeJob.value,oldTask=selected&&selected.projectId===job.projectId&&selected.sourceScript===job.sourceScript
      &&selected.taskId<job.taskId&&operationMatches("STORYBOARD",selected.operation)&&["FAILED","CANCELLED"].includes(selected.status)?selected.taskId:undefined;
    const nextStage=afterBoard(saved);
    const next:Journal={...saved,stage:nextStage,state:nextStage==="PROMPTS"?"PAUSED":"RUNNING",taskId:nextStage==="PROMPTS"?null:job.taskId,waitingForStart:false,...(oldTask?{supersededTaskId:oldTask}:{})};
    try{
      if(!key.value)return;
      const archiveKey=`${key.value}:superseded-board:${job.taskId}`;
      if(localStorage.getItem(archiveKey)===null)localStorage.setItem(archiveKey,JSON.stringify(saved));
      localStorage.setItem(key.value,JSON.stringify(next));journal.value=next;clearError();
    }catch{report("已完成的分镜保留，本机旧流程记录未能更新，请恢复存储后再核实。");}
  }
  function stop() { intent++;again=false;driving=false;restoring=false;restoreOnLoad=false;if (journal.value&&journal.value.stage!=="READY") { journal.value.state = "PAUSED"; persist(); } options.images.stop(); }
  watch([options.ownerId, options.projectId], () => {
    revision++; journal.value = null; error.value = ""; storageBlocked.value = false; again = false;driving=false;restoring=false;restoreOnLoad=false;continueOnLoad=false;readOnlyRecovery=false;
    if (!key.value) return;
    try { const raw = localStorage.getItem(key.value); if (!raw) return; const saved = JSON.parse(raw) as Journal;
      if (saved === null) return;
      if (saved.version !== 1 || !["RECOMMEND", "SCRIPT", "IDENTIFY", "AUDIT", "DETAIL", "BOARD", "PROMPTS", "IMAGES", "READY"].includes(saved.stage) || typeof saved.sourceScript !== "string"
        || saved.videoPromptStage!==undefined&&saved.videoPromptStage!==true
        || saved.supersededTaskId!==undefined&&(!Number.isSafeInteger(saved.supersededTaskId)||saved.supersededTaskId<1)
        || saved.flow!==undefined&&!["SETUP","CALIBRATE","STORYBOARD","SCRIPT","RECOMMEND"].includes(saved.flow)
        || saved.imagesThen!==undefined&&(!["BOARD","READY"].includes(saved.imagesThen)||saved.flow!=="STORYBOARD")
        || !["RUNNING", "PAUSED"].includes(saved.state) || typeof saved.waitingForStart !== "boolean"
        || saved.taskId !== null && (!Number.isSafeInteger(saved.taskId) || saved.taskId < 1)) throw Error("invalid setup flow");
      journal.value = { ...saved, state: saved.stage==="READY"?"RUNNING":"PAUSED" };
      restoreOnLoad=saved.stage!=="READY"&&saved.stage!=="IMAGES"&&(!!saved.taskId||saved.waitingForStart);
      continueOnLoad=saved.state==="RUNNING";
    } catch { storageBlocked.value = true; report("一键设定记录无法读取，原记录已保留。"); }
  }, { immediate: true, flush: "sync" });
  // Capture acceptance before an awaiting start()/poll caller can leave this project.
  watch(options.ai.activeJob,job=>{
    const saved=journal.value;
    if(saved?.state==="RUNNING"&&saved.waitingForStart&&!saved.taskId&&job&&job.projectId===options.projectId.value
      &&job.sourceScript===saved.sourceScript&&operationMatches(operationFor(saved.stage),job.operation)){
      saved.taskId=job.taskId;saved.waitingForStart=false;persist();
    }
  },{flush:"sync"});
  watch([options.ai.activeJob, options.ai.applying, options.images.running, options.images.hasPending,
    ()=>options.ai.preparingResult?.value??false,()=>options.ai.canApply?.value??true,options.ai.resultError], () => { if (running.value) void drive(); }, { deep: true });
  watch(() => options.ai.launching?.value || options.ai.starting.value, (submitting, wasSubmitting) => {
    // The user can also start the waiting stage from the inline AI settings.
    const saved = journal.value;
    if (wasSubmitting && !submitting && !driving && !restoring && saved?.state === "RUNNING"
      && saved.waitingForStart && saved.stage !== "IMAGES") pauseRejectedStart(saved);
  });
  watch([()=>options.ai.currentAppliedStoryboard?.value??null,options.ready,()=>options.restorationReady?.value,
    options.images.running,options.images.hasPending,options.ai.applying,options.ai.starting,()=>options.ai.launching?.value,()=>options.ai.locked?.value,options.ai.uncertain],reconcileUnsubmittedBoard,{immediate:true});
  watch([options.ai.activeJob,options.ai.applying,()=>options.restorationReady?.value],()=>{
    const saved=journal.value,job=options.ai.activeJob.value;
    if(saved?.state==="PAUSED"&&job&&!driving&&!restoring&&!options.ai.applying.value)reconcileResolvedBoard(saved,job);
  });
  onScopeDispose(() => { mounted = false; revision++; });
  return { running, pending, status,resumeLabel, awaitingPrompts, error, start,startScript,recommendScript,startCalibration,startStoryboard, resume,restorePending, stop, discard, destination:computed(() => ["SCRIPT","RECOMMEND"].includes(journal.value?.flow??"") ? "write" as const : journal.value?.flow === "CALIBRATE" || journal.value?.flow === "STORYBOARD" ? "storyboard" as const : "cast" as const), storageBlocked };
}
