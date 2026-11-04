<script setup lang="ts">
import { studioTaskSubject, studioTaskStatus } from "@/creation/studio-task-display";
import { computed, onBeforeUnmount, ref, watch } from "vue";
import VIcon from "@/components/common/VIcon.vue";
import TaskRecoveryAction from "@/components/common/TaskRecoveryAction.vue";
import { EFFORT_LABELS } from "@/composables/useShortfall";
import type { StudioAiController } from "@/composables/use-studio-ai";
import { originalCalibrationRecord } from "@/creation/native-storyboard-export";
import type { FrozenOriginalCalibrationRequest } from "@/creation/studio-original-calibration";
import { interruptedTask, interruptionTitle } from "@/utils/task-interruption";
import StudioTaskFailure from "./StudioTaskFailure.vue";
import StudioTaskHistory from "./StudioTaskHistory.vue";
const props = defineProps<{ controller: StudioAiController; timingEditable?:boolean; resolvedStoryboard?:boolean; continuePrompts?:boolean }>();
const emit=defineEmits<{editTiming:[];resumePrompts:[]}>();
const ai = props.controller;
const interrupted = computed(() => interruptedTask(ai.activeJob.value));
const failedJob=computed(()=>!!ai.activeJob.value&&["FAILED","CANCELLED"].includes(ai.activeJob.value.status));
const recoveredTimingBalance=computed(()=>{
  const diagnostics=ai.recoveredResult?.value?.diagnostics;
  return Array.isArray(diagnostics)?diagnostics.find(item=>item?.code==="STORYBOARD_DURATION_BALANCED")?.message:undefined;
});
type ContinuationState="idle"|"paused"|"waiting"|"quoting"|"building"|"submitting"|"submitted"|"stopped"|"blocked";
const continuation=ai as StudioAiController & {
  continuationState?:Readonly<{value:ContinuationState}>;continuationMessage?:Readonly<{value:string}>;
  canResumeContinuation?:Readonly<{value:boolean}>;canStopContinuation?:Readonly<{value:boolean}>;
  resumeContinuation?:()=>Promise<void>;stopContinuation?:()=>void;
};
const continuationState=computed(()=>continuation.continuationState?.value??"idle");
const canResumeContinuation=computed(()=>!!continuation.canResumeContinuation?.value&&typeof continuation.resumeContinuation==="function");
const canStopContinuation=computed(()=>!!continuation.canStopContinuation?.value&&typeof continuation.stopContinuation==="function");
const originalCorrection=computed(()=>["ORIGINAL_STORYBOARD_REORDER","ORIGINAL_STORYBOARD_CALIBRATION"].includes(ai.operation.value));
const continuationBusy=computed(()=>originalCorrection.value&&["waiting","quoting","building","submitting"].includes(continuationState.value));
const showContinuation=computed(()=>originalCorrection.value&&(continuationState.value!=="idle"||canResumeContinuation.value||canStopContinuation.value));
const continuationText=computed(()=>continuation.continuationMessage?.value||({idle:"",paused:"后续修正已暂停",waiting:"等待首轮用量结清",quoting:"正在修正剩余镜头",building:"正在修正剩余镜头",submitting:"正在修正剩余镜头",submitted:"正在修正剩余镜头",stopped:"后续修正已停止",blocked:"后续修正暂不可继续"} satisfies Record<ContinuationState,string>)[continuationState.value]);
const labels: Record<string,string> = { SCRIPT_RECOMMEND:"AI推荐剧本设定", SCRIPT_CREATE:"AI创作剧本", ASSETS:"AI识别角色、场景与物品", ASSET_DESCRIPTION:"AI优化描述", ORIGINAL_ASSET_DESCRIPTION:"优化描述", ASSET_AUDIT:"AI校对并补全设定", ORIGINAL_ASSETS:"识别角色、场景与物品", ORIGINAL_ASSET_COVERAGE:"核对素材完整性", ORIGINAL_STORYBOARD:"推理分镜", ORIGINAL_STORYBOARD_REORDER:"重排问题镜头", ORIGINAL_STORYBOARD_CALIBRATION:"校准全片素材与场景", STORYBOARD:"AI编排分镜", STORYBOARD_SPLIT:"AI结构拆镜", STORYBOARD_DETAIL:"AI逐镜细化", STORYBOARD_REFINE:"AI优化所选分镜", STORYBOARD_REGENERATE:"AI重新编排", VIDEO_PROMPT:"生成视频提示词" };
const title = computed(() => ai.operation.value==="ORIGINAL_STORYBOARD_CALIBRATION"?"校准全片素材与场景":ai.operation.value==="ORIGINAL_ASSET_COVERAGE"?"核对素材完整性":ai.operation.value==="ORIGINAL_ASSETS"?"识别角色、场景与物品":ai.operation.value.startsWith("ORIGINAL_STORYBOARD") ? ai.operation.value.endsWith("REORDER") ? "重排问题镜头" : "推理分镜" : labels[ai.operation.value] || "AI创作");
const assetResult = computed(() => ["ASSETS","ORIGINAL_ASSETS","ASSET_AUDIT","ORIGINAL_ASSET_COVERAGE"].includes(ai.operation.value));
const recommendationResult=computed(()=>ai.operation.value==="SCRIPT_RECOMMEND");
const screenplayResult=computed(()=>ai.operation.value==="SCRIPT_CREATE");
const descriptionResult=computed(()=>["ASSET_DESCRIPTION","ORIGINAL_ASSET_DESCRIPTION"].includes(ai.operation.value));
const videoPromptResult=computed(()=>ai.operation.value==="VIDEO_PROMPT");
const videoPromptPreview=computed(()=>videoPromptResult.value&&ai.activeJob.value?.status==="SUCCEEDED"?(ai.activeJob.value.result?.shots||[]).map(shot=>({id:shot.id,videoPrompt:shot.videoPrompt,target:ai.activeJob.value?.targetShots?.find(target=>target.id===shot.id)})):[]);
const originalDescription=computed(()=>ai.operation.value==="ORIGINAL_ASSET_DESCRIPTION");
const descriptionPreview=computed(()=>ai.descriptionPreview?.value??ai.application.value?.assetDescription?.description??"");
const descriptionPreviewAvailable=computed(()=>ai.descriptionPreviewAvailable?.value??!!ai.application.value?.assetDescription);
const descriptionEditable=computed(()=>typeof ai.setDescriptionPreview==="function");
function editDescriptionPreview(event:Event){ai.setDescriptionPreview?.((event.target as HTMLTextAreaElement).value);}
const canDiscardDescription=computed(()=>originalDescription.value&&ai.activeJob.value?.status==="SUCCEEDED"&&descriptionPreviewAvailable.value&&!ai.appliedTaskIds.value.has(ai.activeJob.value.taskId));
async function startTask(){await ai.start();if(ai.activeJob.value&&["RUNNING","UNKNOWN","CANCEL_REQUESTED"].includes(ai.activeJob.value.status))ai.open.value=false;}
function closeResult(){if(canDiscardDescription.value&&typeof ai.discardDescriptionPreview==="function")ai.discardDescriptionPreview();else ai.close();}
const closeLabel=computed(()=>canDiscardDescription.value?"保留原描述":ai.activeJob.value?"收起详情":"收起设置");
const startLabel = computed(() => recommendationResult.value ? "推荐剧本设定" : screenplayResult.value ? "创作剧本" : ["ASSETS","ORIGINAL_ASSETS"].includes(ai.operation.value) ? "开始识别"
  : ai.operation.value === "ASSET_AUDIT" ? "开始补全" : ai.operation.value === "ORIGINAL_ASSET_COVERAGE" ? "核对素材完整性"
  : videoPromptResult.value ? "生成视频提示词" : descriptionResult.value ? "优化描述" :ai.operation.value==="ORIGINAL_STORYBOARD_CALIBRATION"?"开始校准":"生成分镜");
const calibrationResult=computed(()=>ai.application.value?.calibration);
const exportingCalibration=ref(false),calibrationExportError=ref("");
async function exportCalibration(){
  const job=ai.activeJob.value;
  if(exportingCalibration.value||job?.operation!=="ORIGINAL_STORYBOARD_CALIBRATION"||!job.originalRequest||!job.result?.originalResponse)return;
  exportingCalibration.value=true;calibrationExportError.value="";
  try{
    const record=await originalCalibrationRecord(job.originalRequest as FrozenOriginalCalibrationRequest,job.result.originalResponse,job.projectId);
    if(ai.activeJob.value?.taskId!==job.taskId)return;
    const url=URL.createObjectURL(new Blob([JSON.stringify(record.payload,null,2)],{type:"application/json;charset=utf-8"}));
    const link=document.createElement("a");link.href=url;link.download=record.filename;link.click();setTimeout(()=>URL.revokeObjectURL(url),1000);
  }catch(cause){if(ai.activeJob.value?.taskId===job.taskId)calibrationExportError.value=cause instanceof Error?cause.message:"校准记录导出失败";}
  finally{exportingCalibration.value=false;}
}
const shotResult = computed(() => ai.operation.value.startsWith("STORYBOARD") || ai.operation.value.startsWith("ORIGINAL_STORYBOARD"));
const jobStatus=computed(()=>{
  const job=ai.activeJob.value;if(!job)return "";
  return showContinuation.value&&job.status==="SUCCEEDED"&&!ai.application.value&&!ai.appliedTaskIds.value.has(job.taskId)?continuationText.value:studioTaskStatus(job,ai.appliedTaskIds.value.has(job.taskId));
});
const now = ref(Date.now());
let elapsedTimer: ReturnType<typeof setInterval> | undefined;
watch(() => [ai.open.value, ai.activeJob.value?.status] as const, ([open, status]) => {
  if (elapsedTimer) clearInterval(elapsedTimer);
  elapsedTimer = undefined;
  if (open && status && ["RUNNING", "UNKNOWN", "CANCEL_REQUESTED"].includes(status)) {
    now.value = Date.now();
    elapsedTimer = setInterval(() => { now.value = Date.now(); }, 1000);
  }
}, { immediate: true });
onBeforeUnmount(() => { if (elapsedTimer) clearInterval(elapsedTimer); });
const elapsed = computed(() => {
  const created = Date.parse(ai.activeJob.value?.createdAt || "");
  if (!Number.isFinite(created)) return "";
  const seconds = Math.max(0, Math.floor((now.value - created) / 1000));
  return seconds >= 60 ? `${Math.floor(seconds / 60)} 分 ${seconds % 60} 秒` : `${seconds} 秒`;
});
</script>

<template>
  <section v-if="ai.open.value" class="studio-ai-panel" :class="{'compact-result':failedJob&&!ai.recoveredPreviewOpen?.value}" role="region" aria-label="创作任务设置与结果">
    <template v-if="failedJob">
      <StudioTaskFailure :controller="ai" :can-retry="ai.canRetryFailed?.value" :closable="true" :timing-editable="timingEditable" :resolved-storyboard="resolvedStoryboard" :continue-prompts="continuePrompts" @retry="ai.retryFailed()" @edit-timing="emit('editTiming')" @resume-prompts="emit('resumePrompts')" />
      <div v-if="ai.recoveredPreviewOpen?.value" class="recovered-preview panel-content" aria-label="原结果候选预览">
        <div class="recovered-heading"><strong>原结果候选 · {{ ai.recoveredResult.value?.shots?.length || 0 }} 镜</strong><span>原任务未完成记录保留</span></div>
        <p v-if="ai.recoveredResultError.value" class="error" role="alert">{{ ai.recoveredResultError.value }}</p>
        <p v-else class="status-note">已通过原文与素材校验；应用会替换当前分镜。</p>
        <p v-if="recoveredTimingBalance" class="status-note">{{ recoveredTimingBalance }}</p>
        <div class="result-shots"><article v-for="(shot,index) in ai.recoveredResult.value?.shots || []" :key="index"><span>{{ String(index+1).padStart(2,'0') }}</span><div><strong>{{ shot.title }}</strong><p>{{ shot.visual }}</p><small>{{ shot.durationSeconds }} 秒 · {{ shot.scene }}</small></div></article></div>
        <div class="recovered-actions"><button class="btn primary sm" :disabled="!ai.canApplyRecovered.value" @click="ai.applyRecoveredResult()">{{ ai.applying.value ? '正在应用…' : '应用找回结果' }}</button><button class="link-btn" @click="ai.recoveredPreviewOpen.value=false">返回任务摘要</button></div>
      </div>
    </template>
    <template v-else>
    <header class="panel-heading"><h2>{{ title }}</h2><button type="button" class="btn ghost sm" aria-label="收起任务详情" @click="ai.close"><VIcon name="chevron-up" :size="15" />收起详情</button></header>
    <div class="panel-content">
    <p v-if="ai.loading.value" class="status-note" role="status">正在加载…</p>
    <p v-if="ai.connectionMessage?.value" class="status-note" role="status">{{ ai.connectionMessage.value }}</p>
    <div v-if="!ai.activeJob.value" class="request-form"><strong v-if="ai.descriptionTarget.value">{{ ai.descriptionTarget.value.name }}</strong>
      <div class="model-row"><label class="field"><span>文字模型</span><select class="input" :value="ai.modelId.value || ''" :disabled="ai.loading.value || ai.locked.value" aria-label="AI创作文字模型" @change="ai.selectModel(Number(($event.target as HTMLSelectElement).value) || null)"><option value="">请选择可用文字模型</option><option v-for="model in ai.models.value" :key="model.id" :value="model.id">{{ model.displayName }}</option></select></label><label v-if="ai.selectedModel.value?.reasoningEfforts.length" class="field"><span>思考强度</span><select class="input" :value="ai.reasoningEffort.value || ''" :disabled="ai.locked.value" aria-label="AI创作思考强度" @change="ai.selectEffort(($event.target as HTMLSelectElement).value || null)"><option value="">模型默认</option><option v-for="effort in ai.selectedModel.value.reasoningEfforts" :key="effort" :value="effort">{{ EFFORT_LABELS[effort] || effort }}</option></select></label></div>
      <p v-if="!ai.loading.value && !ai.models.value.length" class="status-note">暂无可用文字模型。</p>
      <label class="field budget-field"><span>积分上限 <small>1—500</small></span><div><input type="number" class="input" :value="ai.maxPoints.value" min="1" max="500" step="1" :disabled="ai.locked.value" aria-label="AI创作授权上限" @input="ai.setMaxPoints(Number(($event.target as HTMLInputElement).value))" /><span>积分</span></div></label>
      <p v-if="!ai.validBudget.value" class="error" role="alert">授权上限应为 1—500 的整数。</p>
    </div>
    <div v-if="ai.uncertain.value" class="uncertain-note" role="status"><VIcon name="info" :size="18" /><div><strong>本次提交结果待核实</strong><button class="btn sm" :disabled="ai.starting.value" @click="ai.recover">{{ ai.starting.value ? '正在核实…' : '核实原请求' }}</button></div></div>
    <section v-if="ai.activeJob.value" class="job-panel"><div class="job-heading"><div><h3>{{ studioTaskSubject(ai.activeJob.value) }}</h3><span class="current-job-status">{{ jobStatus }}</span></div><button class="btn ghost sm" :disabled="ai.polling.value" @click="ai.resume(ai.activeJob.value.taskId)"><VIcon name="refresh" :size="14" />刷新任务</button></div>
      <p v-if="['RUNNING','UNKNOWN','CANCEL_REQUESTED'].includes(ai.activeJob.value.status)" class="status-note" role="status"><template v-if="elapsed">已等待 {{ elapsed }}。 </template>{{ ai.activeJob.value.progressText || (ai.activeJob.value.status === 'UNKNOWN' ? '正在核实结果' : ai.activeJob.value.status === 'CANCEL_REQUESTED' ? '正在取消' : (labels[ai.activeJob.value.operation] || '正在处理')+' · '+studioTaskSubject(ai.activeJob.value)) }}</p>
      <template v-if="ai.activeJob.value.status==='SUCCEEDED'"><p v-if="ai.appliedTaskIds.value.has(ai.activeJob.value.taskId)" class="applied-note"><VIcon name="check-circle" :size="16" />已应用</p><template v-else-if="ai.application.value"><div class="result-summary"><strong>结果已就绪，等待应用</strong><span v-if="assetResult">新增 {{ ai.application.value.addedAssets }} 个设定，补充 {{ ai.application.value.updatedAssets }} 个已有设定。</span><span v-else-if="shotResult">共 {{ ai.application.value.shots?.length || 0 }} 镜，原文覆盖校验通过。</span><span v-else-if="videoPromptResult">已生成 {{ ai.application.value.videoPrompts?.length || 0 }} 镜视频提示词。</span><span v-else-if="recommendationResult">角色、场景、物品和对白建议已生成，可修改后再创作剧本。</span><span v-else-if="screenplayResult">完整剧本已生成，可在剧本草稿中编辑。</span><span v-else>{{ ai.application.value.assetDescription?.name }}</span><p v-if="shotResult">应用将替换当前分镜。</p></div><div v-if="assetResult" class="result-assets"><article v-for="asset in ai.application.value.assets" :key="asset.id"><span>{{ asset.kind==='character' ? '角色' : asset.kind==='scene' ? '场景' : '物品' }}</span><div><strong>{{ asset.name }}</strong><p>{{ asset.description || '暂无描述' }}</p></div></article></div><div v-else-if="shotResult" class="result-shots"><article v-for="shot in ai.application.value.shots" :key="shot.id"><span>{{ String(shot.order).padStart(2,'0') }}</span><div><strong>{{ shot.title }}</strong><p>{{ shot.visual }}</p><small>{{ shot.durationSeconds }} 秒 · {{ shot.sourceBeatIds.length }} 段原文</small></div></article></div><div v-if="recommendationResult && ai.application.value.scriptRecommendation" class="recommendation-preview"><p><strong>建议规模</strong>{{ ai.application.value.scriptRecommendation.characterCount }} 个角色 · {{ ai.application.value.scriptRecommendation.sceneCount }} 个场景 · {{ ai.application.value.scriptRecommendation.durationSeconds }} 秒</p><p><strong>人物与关系</strong>{{ ai.application.value.scriptRecommendation.characters || '未指定' }}</p><p><strong>场景与切换</strong>{{ ai.application.value.scriptRecommendation.scenes || '未指定' }}</p><p><strong>重要物品</strong>{{ ai.application.value.scriptRecommendation.props || '未指定' }}</p><p><strong>对白要求</strong>{{ ai.application.value.scriptRecommendation.dialogueStyle || '未指定' }}</p></div><textarea v-if="screenplayResult" class="input screenplay-preview" readonly rows="9" :value="ai.application.value.screenplay" aria-label="AI生成的剧本" /><ul v-if="ai.application.value.warnings.length" class="warnings"><li v-for="warning in ai.application.value.warnings" :key="warning">{{ warning }}</li></ul></template><p v-if="ai.resultError.value" class="error" role="alert">{{ ai.resultError.value }}</p><details v-if="!descriptionResult&&!ai.sourceMatches.value" class="source-script"><summary>查看任务使用的原文</summary><textarea class="input" readonly rows="7" :value="ai.activeJob.value.sourceScript" aria-label="AI任务原文快照" /></details></template>
      <div v-if="descriptionResult&&ai.activeJob.value.status==='SUCCEEDED'&&descriptionPreviewAvailable&&!ai.appliedTaskIds.value.has(ai.activeJob.value.taskId)" class="description-result"><textarea class="input description-preview" rows="9" maxlength="2000" :value="descriptionPreview" :readonly="!descriptionEditable || !ai.sourceMatches.value" :disabled="ai.applying.value" :aria-label="originalDescription?'优化后的素材描述':'优化后的描述'" @input="editDescriptionPreview" /><p v-if="!descriptionPreview.trim()||descriptionPreview.length>2000" class="error" role="alert">描述不能为空或超过2000字符。</p></div>
      <section v-if="videoPromptPreview.length" class="video-prompt-results" aria-label="AI生成的视频提示词"><article v-for="(shot,index) in videoPromptPreview" :key="shot.id"><strong>{{ String(shot.target?.order??index+1).padStart(2,'0') }} · {{ shot.target?.title || '视频提示词' }}</strong><textarea class="input video-prompt-preview" readonly rows="7" :value="shot.videoPrompt" :aria-label="'第'+(shot.target?.order??index+1)+'镜视频提示词正文'" /></article></section>
      <TaskRecoveryAction v-if="!ai.uncertain.value" :task-id="ai.activeJob.value.taskId" :status="ai.activeJob.value.status" :disabled="ai.starting.value || ai.polling.value" @refreshed="ai.resume(ai.activeJob.value.taskId)" />
      <button v-if="ai.canRetryFailed?.value" type="button" class="btn sm" @click="ai.retryFailed()">按当前草稿重试</button>
      <button v-if="['SUCCEEDED','FAILED','CANCELLED'].includes(ai.activeJob.value.status)" class="btn ghost sm" :disabled="ai.applying.value || ai.receiptBlocked.value || continuationBusy" @click="ai.newRequest">新建请求</button>
    </section>
    <section v-if="calibrationResult&&!ai.appliedTaskIds.value.has(ai.activeJob.value?.taskId||0)" class="calibration-preview" aria-label="原全片校准结果"><p>已校准 {{ calibrationResult.changes.length }} 镜<span v-if="calibrationResult.unresolved.length">，{{ calibrationResult.unresolved.length }} 项仍需人工核对</span>。</p><ul v-if="calibrationResult.changes.length"><li v-for="change in calibrationResult.changes" :key="change.shot">第 {{ change.shot }} 镜：{{ change.reason }}<blockquote v-for="quote in change.sourceQuotes" :key="quote">{{ quote }}</blockquote></li></ul><div v-if="calibrationResult.reviews.length" class="calibration-reviews"><table><thead><tr><th>镜头</th><th>核对结果</th><th>依据</th></tr></thead><tbody><tr v-for="review in calibrationResult.reviews" :key="review.id"><td>{{ review.shot }}</td><td>{{ review.status==='unresolved'?'需人工核对':review.status==='corrected'?'已修正':'已核对' }}</td><td>{{ review.reason }}</td></tr></tbody></table></div></section>
    <section v-if="showContinuation" class="continuation-panel" aria-label="后续镜头修正"><p class="status-note" role="status" aria-live="polite"><VIcon v-if="continuationBusy" name="refresh" :size="14" class="continuation-spinner" aria-hidden="true" />{{ continuationText }}</p><div class="continuation-actions"><button v-if="canResumeContinuation" class="btn sm" @click="continuation.resumeContinuation?.()">继续修正</button><button v-if="canStopContinuation" class="btn ghost sm" @click="continuation.stopContinuation?.()">停止后续修正</button></div></section>
    <details v-if="interrupted && ai.activeJob.value && ai.error.value" class="source-script"><summary>{{ interruptionTitle(ai.activeJob.value) }} · 查看原因</summary><p>{{ ai.error.value }}</p></details>
    <p v-else-if="ai.error.value" class="error" role="alert">{{ ai.error.value }}</p>
    <StudioTaskHistory :controller="ai" />
    <button v-if="ai.activeJob.value?.operation==='ORIGINAL_STORYBOARD_CALIBRATION'&&ai.activeJob.value.originalRequest&&ai.activeJob.value.result?.originalResponse" class="btn ghost sm" :disabled="exportingCalibration" @click="exportCalibration">导出全片校准记录</button><p v-if="calibrationExportError" class="error" role="alert">{{ calibrationExportError }}</p>
    </div><div class="panel-actions"><button v-if="canDiscardDescription" class="btn" :disabled="ai.launching.value || ai.starting.value || ai.applying.value" @click="closeResult">{{ closeLabel }}</button><button v-if="ai.activeJob.value?.status==='SUCCEEDED'" class="btn primary" :disabled="!ai.canApply.value" @click="ai.applyResult">{{ ai.applying.value ? '正在应用…' : ai.appliedTaskIds.value.has(ai.activeJob.value.taskId) ? '已应用' : originalDescription ? '应用描述' : '应用到当前草稿' }}</button><button v-else-if="!ai.activeJob.value && !ai.uncertain.value" class="btn primary" :disabled="!ai.canStart.value" @click="startTask">{{ ai.launching.value || ai.starting.value ? '正在提交…' : startLabel }}</button></div>
    </template>
  </section>
</template>

<style scoped>
.video-prompt-results{display:flex;flex-direction:column;gap:14px;margin:14px 0}.video-prompt-results strong{display:block;font-size:12px;margin-bottom:8px}.video-prompt-preview{width:100%;line-height:1.8;resize:vertical;white-space:pre-wrap}
.recommendation-preview p { white-space:pre-wrap;font-size:12px;line-height:1.8;color:var(--text-2); }.recommendation-preview strong { display:block;font-weight:500;color:var(--text); }
.screenplay-preview { max-height:320px;line-height:1.8;resize:vertical; }
.studio-ai-panel{flex:none;min-width:0;max-height:46%;display:flex;flex-direction:column;background:var(--surface);border-block:1px solid var(--border);padding:0 24px}
.studio-ai-panel.compact-result{max-height:none}.recovered-preview{padding:4px 0 12px}.recovered-heading{display:flex;align-items:center;gap:12px;flex-wrap:wrap;font-size:12px;margin-bottom:8px}.recovered-heading>span{font-size:11px;color:var(--muted)}.recovered-actions{display:flex;align-items:center;gap:14px;margin-top:12px}
.panel-heading{display:flex;align-items:center;justify-content:space-between;gap:16px;flex:none;padding:10px 0}.panel-heading>h2{margin:0;font-size:14px;font-weight:550}.panel-heading>.btn{font-size:11px;padding:5px 9px}
.panel-content{min-height:0;overflow:auto;overscroll-behavior-y:contain;scrollbar-width:none;padding:0 0 12px}.panel-content::-webkit-scrollbar{display:none}.panel-actions{display:flex;align-items:center;justify-content:flex-end;gap:8px;border-top:1px solid var(--border);padding:9px 0;flex:none}.panel-actions>.btn{font-size:12px;padding:7px 12px}
@media(max-width:750px){.studio-ai-panel{padding:0 16px;max-height:48%}}

.continuation-panel{margin:14px 0}.continuation-panel>.status-note{display:flex;align-items:center;gap:8px;margin:0 0 10px}.continuation-actions{display:flex;flex-wrap:wrap;gap:8px}.continuation-spinner{animation:continuation-spin 1s linear infinite;flex:none}@keyframes continuation-spin{to{transform:rotate(360deg)}}@media(prefers-reduced-motion:reduce){.continuation-spinner{animation:none}}
.calibration-preview{font-size:12px;line-height:1.8;margin:16px 0}.calibration-preview ul{padding-left:20px}.calibration-preview blockquote{margin:6px 0;color:var(--muted)}.calibration-reviews{max-height:280px;overflow:auto;scrollbar-width:none}.calibration-reviews table{width:100%;border-collapse:collapse;font-size:11px;text-align:left}.calibration-reviews th,.calibration-reviews td{border-bottom:1px solid var(--border);padding:8px;vertical-align:top}.calibration-reviews th{font-weight:500;color:var(--muted)}
.description-preview{width:100%;line-height:1.9;resize:vertical}.request-form>strong{font-size:14px;font-weight:500}
.intro{font-size:12px;line-height:1.9;color:var(--muted);margin:2px 0 20px}.request-form{display:flex;flex-direction:column;align-items:flex-start;gap:17px}.model-row{display:flex;gap:15px;width:100%}.model-row>.field{flex:1}.field{font-size:12px;color:var(--muted);gap:8px;min-width:0}.field .input{font-size:12px}.field small{font-size:10px;line-height:1.9;color:var(--faint)}.budget-field{width:100%}.budget-field>span{display:flex;justify-content:space-between;gap:15px}.budget-field>div{display:flex;align-items:center;gap:10px}.budget-field input{width:140px}.budget-field>div>span{font-size:11px;color:var(--faint)}.quote-card{width:100%;border:1px solid var(--border);border-radius:10px;background:var(--primary-soft);padding:15px}.quote-title{display:flex;justify-content:space-between;align-items:center;gap:15px}.quote-title strong{font-size:13px;font-weight:500}.quote-title>span{font-size:10px;color:var(--faint)}.rate-table{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:12px;margin:18px 0 12px}.rate-table>div{display:flex;flex-direction:column;gap:8px;font-size:11px}.rate-table span{color:var(--faint)}.rate-table strong{font-size:13px;font-weight:500;font-variant-numeric:tabular-nums}.quote-card>p{font-size:10px;color:var(--faint);margin:0;line-height:1.8}.status-note,.source-note{font-size:11px;color:var(--faint);line-height:1.9}.error{font-size:12px;line-height:1.9;color:var(--danger);margin:15px 0}.uncertain-note{display:flex;align-items:flex-start;gap:10px;border:1px solid var(--border);background:var(--primary-soft);border-radius:10px;padding:17px;margin:16px 0}.uncertain-note>svg{flex:none;margin-top:1px;color:var(--muted)}.uncertain-note strong{font-size:12px;font-weight:500}.uncertain-note p{font-size:11px;color:var(--muted);line-height:1.9}.uncertain-note .btn{font-size:11px}.job-panel{padding-top:2px}.job-heading{display:flex;align-items:center;justify-content:space-between;gap:15px}h3{font-size:16px;font-weight:550;margin:7px 0 0}.job-heading .btn{font-size:11px}.source-note{padding-bottom:15px;border-bottom:1px solid var(--border);font-size:10px}.result-summary{display:flex;flex-direction:column;gap:10px;padding:10px 0 17px}.result-summary strong{font-size:13px;font-weight:500}.result-summary>span{font-size:12px;color:var(--muted)}.result-summary p{font-size:11px;color:var(--faint);line-height:1.9;margin:0}.result-assets,.result-shots{display:flex;flex-direction:column;border:1px solid var(--border);border-radius:9px;overflow:hidden}.result-assets article,.result-shots article{display:flex;align-items:flex-start;gap:13px;padding:13px 14px;border-bottom:1px solid var(--border);font-size:11px}.result-assets article:last-child,.result-shots article:last-child{border-bottom:0}.result-assets article>span,.result-shots article>span{color:var(--faint);flex:none;font-size:10px;padding-top:2px}.result-assets article>div,.result-shots article>div{min-width:0;flex:1}.result-assets strong,.result-shots strong{font-size:12px;font-weight:500}.result-assets p,.result-shots p{font-size:11px;color:var(--muted);line-height:1.9;white-space:pre-wrap;margin:7px 0 0}.result-assets small,.result-shots small{font-size:10px;color:var(--faint)}.warnings{padding-left:19px;color:var(--warning);font-size:11px;line-height:1.9}.source-script{font-size:12px;color:var(--muted);margin:15px 0}.source-script .input{font-size:11px;line-height:1.9;margin-top:12px}.applied-note{display:flex;align-items:center;gap:8px;color:var(--muted);font-size:12px;padding:18px 0}.job-panel>.btn{margin-top:17px;font-size:11px}
@media(max-width:650px){.model-row{flex-direction:column}.rate-table{grid-template-columns:1fr 1fr}.quote-title{align-items:flex-start;flex-direction:column;gap:8px}}
.current-job-status{display:inline-block;font-size:11px;color:var(--muted);margin-top:6px}
</style>
