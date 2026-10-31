<script setup lang="ts">
import { computed, ref, watch } from "vue";
import VIcon from "@/components/common/VIcon.vue";
import TaskRecoveryAction from "@/components/common/TaskRecoveryAction.vue";
import StudioTaskHistory from "./StudioTaskHistory.vue";
import { STUDIO_TASK_LABELS } from "@/creation/studio-task-display";
import { interruptedTask, interruptionTitle } from "@/utils/task-interruption";
import type { StudioAiController } from "@/composables/use-studio-ai";
const props=defineProps<{controller:StudioAiController;canRetry?:boolean;retryLabel?:string;closable?:boolean}>();
const emit=defineEmits<{retry:[]}>();
const ai=props.controller,detailsOpen=ref(false),historyOpen=ref(false);
const job=computed(()=>ai.activeJob.value),interrupted=computed(()=>interruptedTask(job.value));
const errors=computed(()=>[...new Set([job.value?.errorMessage,ai.resultError.value,ai.error.value].map(value=>value?.trim()??"").filter(Boolean))]);
const recovering=computed(()=>!!ai.hasRecoveredResult?.value&&!ai.appliedTaskIds.value.has(job.value?.taskId??0));
const appliedRecovered=computed(()=>!!ai.hasRecoveredResult?.value&&ai.appliedTaskIds.value.has(job.value?.taskId??0));
const currentStoryboard=computed(()=>ai.isHistoricalJob?.value?ai.currentAppliedStoryboard?.value:null);
const blockedRecovery=computed(()=>recovering.value&&ai.recoveredPreviewOpen?.value&&!!ai.recoveredResultError?.value&&!currentStoryboard.value);
const busy=computed(()=>ai.starting.value||ai.launching?.value||ai.applying.value||ai.locked?.value||ai.receiptBlocked?.value);
const configurable=computed(()=>typeof ai.newRequest==="function");
const heading=computed(()=>currentStoryboard.value?"当前分镜已完成，正在查看较早的任务记录":appliedRecovered.value?"原任务未完成，找回结果已应用":ai.isHistoricalJob?.value?"较早的创作记录未完成":interrupted.value&&job.value?interruptionTitle(job.value):job.value?.errorCode==="STUDIO_RESULT_INVALID"?"分镜结果未通过校验":`${STUDIO_TASK_LABELS[job.value?.operation??""]??"创作任务"}${job.value?.status==="CANCELLED"?"已取消":"未完成"}`);
watch(()=>job.value?.taskId,()=>{detailsOpen.value=false;historyOpen.value=false;});
function retry(){if(!busy.value&&props.canRetry)emit("retry");}
function configure(){if(busy.value||!ai.newRequest)return;ai.newRequest();ai.reveal();}
function previewRecovered(){detailsOpen.value=false;historyOpen.value=false;ai.previewRecoveredResult();}
</script>
<template>
  <section v-if="job" class="studio-task-failure" aria-label="创作任务结果">
    <div class="failure-summary">
      <div class="failure-status" :role="!currentStoryboard && !interrupted && !appliedRecovered && job.status!=='CANCELLED' ? 'alert' : 'status'"><VIcon :name="currentStoryboard || appliedRecovered ? 'check-circle' : interrupted ? 'info' : 'alert'" :size="16" /><strong>{{ heading }}</strong><span v-if="!appliedRecovered && !currentStoryboard">现有草稿和分镜已保留</span></div>
      <div class="failure-actions">
        <button v-if="currentStoryboard" class="btn primary sm" @click="ai.viewCurrentStoryboard()">查看当前分镜</button>
        <button v-if="recovering && !ai.recoveredPreviewOpen?.value" class="btn sm" :class="{primary:!currentStoryboard}" :disabled="busy" @click="previewRecovered">查看原结果</button>
        <button v-else-if="!currentStoryboard && (!recovering || blockedRecovery) && !appliedRecovered && canRetry" class="btn sm" :class="{primary:!blockedRecovery}" :disabled="busy" @click="retry">{{ retryLabel || '按当前草稿重试' }}</button>
        <button v-if="!currentStoryboard && (!recovering || blockedRecovery) && !appliedRecovered && configurable" class="link-btn" :disabled="busy" @click="configure">调整设置</button>
        <button v-if="errors.length" class="link-btn" :aria-expanded="detailsOpen" @click="detailsOpen=!detailsOpen">{{ detailsOpen ? '收起原因' : interrupted ? '查看中断原因' : '查看原因' }}</button>
        <button class="link-btn" :aria-expanded="historyOpen" @click="historyOpen=!historyOpen">任务历史</button>
        <button v-if="closable" class="link-btn" aria-label="收起任务详情" @click="ai.close()">收起详情</button>
      </div>
    </div>
    <TaskRecoveryAction v-if="interrupted && !appliedRecovered" :task-id="job.taskId" :status="job.status" :disabled="busy || ai.polling?.value" @refreshed="ai.resume(job.taskId)" />
    <div v-if="detailsOpen" class="failure-reasons" aria-label="任务未完成原因"><p v-for="message in errors" :key="message">{{ message }}</p></div>
    <StudioTaskHistory v-if="historyOpen" :controller="ai" :default-open="true" />
  </section>
</template>
<style scoped>
.studio-task-failure{min-width:0;padding:9px 0;font-size:12px}.failure-summary{display:flex;align-items:center;justify-content:space-between;gap:8px 16px;flex-wrap:wrap}.failure-status{display:flex;align-items:center;gap:8px;flex-wrap:wrap;line-height:1.8}.failure-status strong{font-size:12px;font-weight:550}.failure-status>span{color:var(--muted);font-size:11px}.failure-status[role=alert]>svg{color:var(--danger)}.failure-actions{display:flex;align-items:center;gap:8px 12px;flex-wrap:wrap}.failure-actions .btn{font-size:11px;padding:6px 10px}.failure-actions .link-btn{font-size:11px}.failure-reasons{border-left:2px solid var(--border);padding-left:12px;margin:10px 0 2px;max-width:880px;color:var(--text-2)}.failure-reasons p{font-size:12px;line-height:1.8;margin:4px 0;overflow-wrap:anywhere}.task-recovery-action{margin-top:7px}@media(max-width:750px){.failure-actions{width:100%}}
</style>
