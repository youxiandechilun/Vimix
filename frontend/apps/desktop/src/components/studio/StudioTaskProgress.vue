<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from "vue";
import VIcon from "@/components/common/VIcon.vue";
import TaskRecoveryAction from "@/components/common/TaskRecoveryAction.vue";
import StudioTaskFailure from "./StudioTaskFailure.vue";
import type { StudioAiController } from "@/composables/use-studio-ai";
import { STUDIO_TASK_LABELS, studioTaskSubject, studioTaskStatus } from "@/creation/studio-task-display";
import { dateTime } from "@/utils/format";
import type { CreationAssetKind } from "@/creation/types";
import { interruptedTask, interruptionTitle } from "@/utils/task-interruption";

const props = defineProps<{ ai: StudioAiController; pipelineRunning: boolean; pipelineStatus: string; flowStatus: string;
  timingEditable?:boolean; resolvedStoryboard?:boolean; continuePrompts?:boolean;
  pipelineRecoverable?: boolean; pipelineRecovering?: boolean; pipelinePending?: boolean; pipelineStatusDetails?: string;
  activity: { id: string; kind: CreationAssetKind; name: string; description: string; state: string;detail?:string }[] }>();
const emit = defineEmits<{ retryStoryboard: []; recoverAssets: []; verifyAssets: []; retryAssets: []; editTiming: []; resumePrompts: [] }>();
const job = computed(() => props.ai.activeJob.value);
const failedJob = computed(() => !!job.value && ["FAILED","CANCELLED"].includes(job.value.status));
const interrupted = computed(() => interruptedTask(job.value));
const pipelineFocus = computed(() => props.pipelineRecoverable || props.pipelineRecovering
  || !!props.activity.length && (props.pipelineRunning || props.pipelinePending));
const hasVerifyingAssets = computed(() => props.activity.some(item => item.state === "VERIFYING"));
const failedAssets = computed(() => props.activity.filter(item => item.state === "FAILED"));
const canVerifyAssets = computed(() => pipelineFocus.value && props.pipelinePending && hasVerifyingAssets.value
  && !props.pipelineRecoverable && !props.pipelineRecovering);
const canRetryAssets = computed(() => props.pipelinePending && !!failedAssets.value.length && !hasVerifyingAssets.value
  && !props.pipelineRunning && !props.pipelineRecoverable && !props.pipelineRecovering);
function recoverAssets() { if (props.pipelineRecoverable && !props.pipelineRunning && !props.pipelineRecovering) emit("recoverAssets"); }
function verifyAssets() { if (canVerifyAssets.value) emit("verifyAssets"); }
function retryAssets() { if (canRetryAssets.value) emit("retryAssets"); }
const expanded = ref(false), now = ref(Date.now());
let timer: ReturnType<typeof setInterval> | undefined;
const active = computed(() => props.pipelineRunning || props.pipelineRecovering || props.ai.loading.value || props.ai.starting.value
  || !!job.value && ["RUNNING","UNKNOWN","CANCEL_REQUESTED"].includes(job.value.status));
watch(active, value => {
  if(timer)clearInterval(timer);timer=undefined;now.value=Date.now();
  if(value)timer=setInterval(()=>now.value=Date.now(),1000);
},{immediate:true});
onBeforeUnmount(()=>{if(timer)clearInterval(timer);});
const elapsed = computed(() => {
  const created = Date.parse(job.value?.createdAt ?? "");
  if(!Number.isFinite(created))return "";
  const seconds = Math.max(0,Math.floor((now.value-created)/1000));
  return seconds>=60 ? Math.floor(seconds/60)+"分"+seconds%60+"秒" : seconds+"秒";
});
const description = computed(() => !!job.value && ["ASSET_DESCRIPTION","ORIGINAL_ASSET_DESCRIPTION"].includes(job.value.operation));
const descriptionReady = computed(() => description.value && !!props.ai.descriptionPreviewAvailable.value
  && job.value?.status === "SUCCEEDED" && !props.ai.appliedTaskIds.value.has(job.value.taskId));
const retainedSourceConflict = computed(() => !active.value && !description.value && job.value?.status === "SUCCEEDED"
  && props.ai.resultSourceChanged?.value === true && !!props.ai.resultError.value);
const canRetryStoryboard = computed(() => !!job.value && ["STORYBOARD", "STORYBOARD_REGENERATE", "ORIGINAL_STORYBOARD"].includes(job.value.operation)
  && ["FAILED", "CANCELLED"].includes(job.value.status) && !active.value && !pipelineFocus.value && !props.ai.preparingResult.value
  && !props.ai.applying.value && !props.ai.locked?.value && !props.ai.receiptBlocked?.value && !props.ai.uncertain?.value);
function retryStoryboard() { if (canRetryStoryboard.value) emit("retryStoryboard"); }
const taskErrors = computed(() => pipelineFocus.value ? [] : [...new Set([job.value?.errorMessage, props.ai.resultError.value, props.ai.error.value]
  .map(message => message?.trim() ?? "").filter(message => !!message
    && !(retainedSourceConflict.value && !expanded.value && message === props.ai.resultError.value.trim())))]);
const heading = computed(() => pipelineFocus.value
  ? props.pipelineRecovering ? "正在找回设定图" : hasVerifyingAssets.value ? "正在核实设定图结果"
    : failedAssets.value.length && !props.pipelineRunning ? "部分设定图未完成" : props.flowStatus || props.pipelineStatus || "正在生成设定图"
  : (job.value ? STUDIO_TASK_LABELS[job.value.operation] : "") || props.flowStatus
  || props.pipelineStatus || (job.value ? STUDIO_TASK_LABELS[job.value.operation] : STUDIO_TASK_LABELS[props.ai.operation?.value ?? ""] || "创作任务"));
const kindLabel = { character: "角色", scene: "场景", prop: "物品" };
const stateLabel:Record<string,string> = { DONE:"已回填并固定", FAILED:"生成失败", FILLING:"正在回填", RUNNING:"已提交，处理中",
  QUEUED:"等待制作", VERIFYING:"正在核实原请求", RECOVERING:"正在找回原结果", PAUSED:"已暂停" };
const done = computed(() => props.activity.filter(item=>item.state==="DONE").length);
const visible = computed(() => (!props.ai.open?.value || pipelineFocus.value) && (!!job.value || !!props.activity.length || !!props.flowStatus || pipelineFocus.value || !!props.ai.descriptionTarget?.value || props.ai.loading.value || props.ai.starting.value || !!props.ai.error.value));
</script>

<template>
  <section v-if="visible" class="studio-task-progress" aria-label="创作任务与制作进度">
    <StudioTaskFailure v-if="failedJob && !pipelineFocus" :controller="ai" :can-retry="canRetryStoryboard || ai.canRetryFailed?.value" :retry-label="canRetryStoryboard ? '重试生成分镜' : undefined" :timing-editable="timingEditable" :resolved-storyboard="resolvedStoryboard" :continue-prompts="continuePrompts" @retry="canRetryStoryboard ? retryStoryboard() : ai.retryFailed()" @edit-timing="emit('editTiming')" @resume-prompts="emit('resumePrompts')" />
    <template v-else>
    <div class="progress-heading">
      <span v-if="active || ai.preparingResult.value" class="task-spinner" aria-hidden="true" />
      <VIcon v-else :name="interrupted ? 'info' : ai.error.value || ai.resultError.value && !retainedSourceConflict || job?.status==='FAILED' ? 'alert' : job?.status==='SUCCEEDED' || activity.length && done===activity.length ? 'check-circle' : 'layers'" :size="16" />
      <strong>{{ heading }}</strong>
      <span v-if="pipelineFocus && activity.length" class="subject">已完成 {{ done }} / {{ activity.length }}</span>
      <span v-else-if="job && active" class="subject">{{ studioTaskSubject(job) }}<template v-if="elapsed"> · 已等待 {{ elapsed }}</template></span>
      <span v-else-if="job" class="subject">{{ studioTaskSubject(job) }} · {{ studioTaskStatus(job,ai.appliedTaskIds.value.has(job.taskId)) }}</span>
      <span v-else-if="activity.length" class="subject">已完成 {{ done }} / {{ activity.length }}</span>
      <button v-if="continuePrompts && !active && !pipelineFocus" type="button" class="btn primary sm" @click="emit('resumePrompts')">继续生成视频提示词</button>
      <button v-else-if="canRetryStoryboard" type="button" class="btn primary sm" @click="retryStoryboard"><VIcon name="refresh" :size="14" />重试生成分镜</button>
      <button v-else-if="ai.canRetryFailed?.value" type="button" class="btn sm" @click="ai.retryFailed()">按当前草稿重试</button>
      <button v-if="pipelineRecoverable || pipelineRecovering" type="button" class="btn sm" :disabled="pipelineRunning || pipelineRecovering" @click="recoverAssets"><VIcon name="refresh" :size="14" />{{ pipelineRecovering ? '正在找回设定图…' : '核实并找回设定图' }}</button>
      <button v-else-if="canVerifyAssets" type="button" class="btn sm" @click="verifyAssets"><VIcon name="refresh" :size="14" />核实原设定任务</button>
      <button v-else-if="canRetryAssets" type="button" class="btn primary sm" @click="retryAssets"><VIcon name="refresh" :size="14" />重试未完成的 {{ failedAssets.length }} 项</button>
      <button class="link-btn" :aria-expanded="expanded || descriptionReady" @click="expanded=!expanded">{{ expanded ? '收起进度' : descriptionReady ? '查看优化结果' : '查看明细' }}</button>
      <button v-if="job?.status==='SUCCEEDED' && !description && ai.canApply.value" class="btn sm" @click="ai.reveal()">查看并应用结果</button>
      <button class="link-btn" @click="ai.reveal()">任务设置与历史</button>
    </div>
    <p v-if="pipelineStatusDetails" class="live-progress" role="status" aria-label="设定图任务状态">{{ pipelineStatusDetails }}</p>
    <p v-if="ai.connectionMessage?.value" class="live-progress" role="status">{{ ai.connectionMessage.value }}</p>
    <TaskRecoveryAction v-if="job && !pipelineFocus" :task-id="job.taskId" :status="job.status" :disabled="ai.starting.value || ai.polling?.value" @refreshed="ai.resume(job.taskId)" />
    <p v-if="!pipelineFocus && active && job?.progressText && !expanded" class="live-progress" role="status">{{ job.progressText }}</p>
    <template v-if="interrupted && job"><p class="live-progress" role="status">{{ interruptionTitle(job) }}</p><details v-if="taskErrors.length" class="interruption-details"><summary>查看中断原因</summary><p v-for="message in taskErrors" :key="message">{{ message }}</p></details></template>
    <template v-else><p v-for="message in taskErrors" :key="message" class="task-error" role="alert">{{ message }}</p></template>
    <p v-if="retainedSourceConflict && !expanded" class="retained-result-note"><button class="link-btn" @click="expanded=true">较早的文字任务结果待核对</button></p>
    <div v-if="expanded || descriptionReady" class="progress-detail">
      <div v-if="job && !pipelineFocus" class="text-task">
        <div class="task-meta"><strong>{{ studioTaskSubject(job) }} · {{ STUDIO_TASK_LABELS[job.operation] }}</strong><span>{{ ai.preparingResult.value ? '正在校验生成结果' : studioTaskStatus(job,ai.appliedTaskIds.value.has(job.taskId)) }}</span></div>
        <p>提交 {{ dateTime(job.createdAt) }}<template v-if="job.updatedAt!==job.createdAt"> · 更新 {{ dateTime(job.updatedAt) }}</template></p>
        <p v-if="active && job.progressText" class="live-progress" role="status">{{ job.progressText }}</p>
        <details v-if="!description"><summary>本次使用的剧本</summary><p class="source">{{ job.sourceScript }}</p></details>
        <div v-if="descriptionReady" class="description-output">
          <label class="field"><span>{{ job.targetAsset?.name }} · 优化后的描述</span><textarea class="input" rows="5" maxlength="2000" aria-label="优化描述结果" :readonly="!ai.sourceMatches.value"
            :value="ai.descriptionPreview.value" @input="ai.setDescriptionPreview(($event.target as HTMLTextAreaElement).value)" /></label>
          <div class="result-actions"><button class="btn primary sm" :disabled="!ai.canApply.value" @click="ai.applyResult()">{{ ai.applying.value ? '正在应用…' : '应用描述' }}</button><button class="btn ghost sm" @click="ai.discardDescriptionPreview()">保留原描述</button></div>
        </div>
      </div>
      <ol v-if="activity.length && (pipelineFocus || !job)" class="asset-activity" aria-label="设定图制作明细">
        <li v-for="item in activity" :key="item.id" :data-state="item.state">
          <VIcon :name="item.state==='DONE' ? 'check-circle' : item.state==='FAILED' ? 'alert' : item.kind==='character' ? 'users' : item.kind==='scene' ? 'image' : 'layers'" :size="16" />
          <div><strong>{{ kindLabel[item.kind] }} · {{ item.name }}</strong><p>{{ item.description || '根据当前剧本设定制作' }}</p><p v-if="item.detail" class="asset-status-detail">{{ item.detail }}</p></div><span>{{ stateLabel[item.state] || item.state }}</span>
        </li>
      </ol>
    </div>
    </template>
  </section>
</template>

<style scoped>
.studio-task-progress{flex:none;border-bottom:1px solid var(--border);background:var(--surface);padding:0 24px;font-size:12px;min-width:0}
.progress-heading{display:flex;align-items:center;gap:10px;min-height:46px;flex-wrap:wrap;padding:8px 0}
.progress-heading>strong{font-size:12px;font-weight:550}.subject{flex:1;min-width:100px;line-height:1.6;color:var(--muted);overflow-wrap:anywhere}
.link-btn{font-size:11px;white-space:nowrap}.progress-detail{max-height:260px;overflow:auto;overscroll-behavior:contain;scrollbar-width:none;padding:4px 0 14px}.progress-detail::-webkit-scrollbar{display:none}
.task-meta{display:flex;justify-content:space-between;align-items:center;gap:10px;line-height:1.8}.task-meta strong{font-weight:500}.task-meta>span,.text-task>p{font-size:11px;color:var(--muted)}
.retained-result-note{margin:0;padding:0 0 10px;color:var(--muted)}
.live-progress{margin:0;padding:0 0 10px;color:var(--text-2);font-size:12px;line-height:1.7}
.interruption-details{font-size:12px;color:var(--muted);margin:0 0 10px}.interruption-details summary{cursor:pointer}.interruption-details p{line-height:1.7;overflow-wrap:anywhere}
.text-task details{font-size:11px;color:var(--muted);margin:12px 0}.source{white-space:pre-wrap;line-height:1.8;max-height:180px;overflow:auto}
.description-output{margin-top:14px}.description-output .field{font-size:12px;gap:8px}.description-output textarea{line-height:1.8;font-size:12px}.result-actions{display:flex;gap:8px;margin-top:10px}
.asset-activity{list-style:none;padding:0;margin:12px 0 0;display:grid;grid-template-columns:repeat(auto-fit,minmax(280px,1fr));gap:8px 20px}
.asset-activity li{display:flex;align-items:flex-start;gap:10px;padding:10px 0;border-bottom:1px solid var(--border)}.asset-activity li>svg{margin-top:2px;flex:none}
.asset-activity li>div{flex:1;min-width:0}.asset-activity strong{font-weight:500;font-size:12px}.asset-activity p{font-size:11px;color:var(--muted);margin:5px 0 0;line-height:1.7;display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow:hidden}
.asset-activity li>span{font-size:10px;color:var(--muted);flex:none;padding-top:2px}.asset-activity [data-state=FAILED]>span,.task-error{color:var(--danger)!important}
.asset-activity p.asset-status-detail{display:block;overflow:visible;color:var(--text-2);overflow-wrap:anywhere}.asset-activity [data-state=FAILED] .asset-status-detail{color:var(--danger)}
.task-spinner{width:14px;height:14px;border:2px solid var(--border);border-top-color:var(--text);border-radius:50%;animation:task-spin 1s linear infinite;flex:none}@keyframes task-spin{to{transform:rotate(360deg)}}@media(prefers-reduced-motion:reduce){.task-spinner{animation:none}}
@media(max-width:750px){.studio-task-progress{padding:0 16px}.progress-heading .subject{flex-basis:70%}.task-meta{align-items:flex-start;flex-direction:column;gap:2px}}
</style>
