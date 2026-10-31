<script setup lang="ts">
import VIcon from "@/components/common/VIcon.vue";
import { studioTaskSubject, studioTaskStatus, STUDIO_TASK_LABELS } from "@/creation/studio-task-display";
import { dateTime } from "@/utils/format";
import type { StudioAiController } from "@/composables/use-studio-ai";
const props=defineProps<{ controller:StudioAiController; defaultOpen?:boolean }>();
const ai=props.controller;
async function select(taskId:number){await ai.resume(taskId,{history:true});ai.reveal();}
</script>
<template>
  <details class="studio-task-history" :open="defaultOpen"><summary>最近任务 <small>{{ ai.recentJobs.value.length }}</small></summary>
    <div class="history-head"><button class="link-btn" @click="ai.refreshRecent">刷新列表</button></div>
    <p v-if="ai.historyError.value" class="history-error" role="alert">{{ ai.historyError.value }}</p>
    <p v-if="!ai.recentJobs.value.length" class="history-empty">暂无任务。</p>
    <button v-for="job in ai.recentJobs.value" :key="job.taskId" class="history-row" :disabled="ai.starting.value || ai.applying.value || ai.locked.value && job.taskId!==ai.activeJob.value?.taskId" @click="select(job.taskId)">
      <span><b>{{ STUDIO_TASK_LABELS[job.operation] }} · {{ studioTaskSubject(job) }}</b><small>{{ dateTime(job.updatedAt) }}</small></span><strong>{{ studioTaskStatus(job,ai.appliedTaskIds.value.has(job.taskId)) }}</strong><VIcon name="chevron-right" :size="14" />
    </button>
  </details>
</template>
<style scoped>
.studio-task-history{margin:8px 0 12px;font-size:12px;color:var(--muted)}summary{cursor:pointer;line-height:1.8}summary small{margin-left:8px}.history-head{display:flex;justify-content:flex-end;margin:7px 0}.link-btn{font-size:11px}.history-error{color:var(--danger)}.history-empty{font-size:12px}.history-row{display:flex;align-items:center;gap:14px;width:100%;padding:9px 0;border:0;border-bottom:1px solid var(--border);background:none;text-align:left}.history-row>span{flex:1;min-width:0}.history-row b{display:block;font-size:12px;font-weight:500;line-height:1.7}.history-row small{display:block;font-size:11px;color:var(--muted);line-height:1.7}.history-row strong{font-size:11px;font-weight:400;color:var(--muted)}.history-row:disabled{cursor:default}
</style>
