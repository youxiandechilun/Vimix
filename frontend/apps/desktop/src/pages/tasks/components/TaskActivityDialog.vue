<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from "vue";
import ModalDialog from "@/components/common/ModalDialog.vue";
import VIcon from "@/components/common/VIcon.vue";
import { errorMessage } from "@/api/http";
import { dateTime } from "@/utils/format";
import { taskApi, type TaskActivity } from "../task-api";
import { TASK_STATUSES, taskStepLabel, needsTaskRefresh } from "../task-display";

const props = defineProps<{ taskId: number | null }>();
const emit = defineEmits<{ close: [] }>();
const activity = ref<TaskActivity | null>(null);
const loading = ref(false);
const error = ref<string | null>(null);
let controller: AbortController | null = null;
let pollTimer: ReturnType<typeof setTimeout> | undefined;

function stop(): void {
  if(pollTimer)clearTimeout(pollTimer);pollTimer=undefined;
  controller?.abort();
  controller = null;
  loading.value = false;
}

function close(): void {
  stop();
  activity.value = null;
  error.value = null;
  emit("close");
}

async function load(): Promise<void> {
  stop();
  if (props.taskId === null) return;
  const current = new AbortController();
  controller = current;
  loading.value = true;
  error.value = null;
  try {
    const result = await taskApi.activity(props.taskId, current.signal);
    if (!current.signal.aborted) {
      activity.value = result;
      if(needsTaskRefresh(result.task))pollTimer=setTimeout(()=>{void load();},3000);
    }
  } catch (cause) {
    if (!current.signal.aborted) error.value = errorMessage(cause);
  } finally {
    if (!current.signal.aborted) {
      loading.value = false;
      if (controller === current) controller = null;
    }
  }
}
watch(() => props.taskId, () => { activity.value = null; void load(); }, { immediate: true });
onBeforeUnmount(stop);
</script>

<template>
  <ModalDialog :open="taskId !== null" title="任务日志" :width="680" @close="close">
    <div class="activity-toolbar"><span>任务 #{{ taskId }}</span><button type="button" class="btn sm" :disabled="loading" @click="load"><VIcon name="refresh" :size="14" />刷新</button></div>
    <p v-if="error" class="activity-error" role="status">{{ error }}</p>
    <p v-if="loading && !activity" class="muted" role="status">正在加载日志…</p>
    <template v-if="activity">
      <h3>{{ activity.task.title }}</h3>
      <div class="summary"><span class="tag" :class="{ danger: activity.task.status === 'FAILED' }">{{ TASK_STATUSES[activity.task.status] || activity.task.status }}</span>
        <span>{{ activity.task.progressText }}</span><span v-if="needsTaskRefresh(activity.task)" class="live-note">自动更新中</span></div>
      <p class="task-time">提交 {{ dateTime(activity.task.createdAt) }} · 更新 {{ dateTime(activity.task.updatedAt) }}</p>
      <p v-if="activity.task.errorMessage" class="activity-error">{{ activity.task.errorMessage }}</p>
      <p v-if="activity.errorCode" class="error-code">错误代码：{{ activity.errorCode }}</p>
      <ol v-if="activity.steps.length" class="steps">
        <li v-for="step in activity.steps" :key="step.id" :class="{ failed: step.status === 'FAILED' }">
          <div class="step-title"><strong>{{ step.stepNo }}. {{ taskStepLabel(step) }}</strong><span>{{ TASK_STATUSES[step.status] || step.status }}</span></div>
          <p v-if="step.progressText">{{ step.progressText }}</p>
          <p v-if="step.errorMessage" class="activity-error">{{ step.errorMessage }}</p>
          <div class="step-time"><span v-if="step.startedAt">开始 {{ dateTime(step.startedAt) }}</span><span v-if="step.finishedAt">结束 {{ dateTime(step.finishedAt) }}</span></div>
        </li>
      </ol>
      <p v-else class="no-steps">该任务暂无步骤记录</p>
    </template>
  </ModalDialog>
</template>

<style scoped>
.activity-toolbar { display: flex; align-items: center; justify-content: space-between; color: var(--muted); font-size: 13px; margin: 4px 0 18px; }
h3 { margin: 0 0 14px; font-size: 15px; font-weight: 500; line-height: 1.65; overflow-wrap: anywhere; }
.summary { display: flex; flex-wrap: wrap; align-items: center; gap: 10px; color: var(--text-2); font-size: 13px; }
.activity-error { color: var(--danger); line-height: 1.7; overflow-wrap: anywhere; font-size: 13px; }
.error-code { color: var(--muted); font-size: 12px; }
.steps { list-style: none; margin: 24px 0 0; padding: 0 0 0 10px; }
.steps li { position: relative; padding: 0 0 24px 20px; border-left: 1px solid var(--border); }
.steps li:last-child { border-left-color: transparent; }
.steps li::before { content: ""; position: absolute; left: -4px; top: 7px; width: 7px; height: 7px; border-radius: 50%; background: var(--info); }
.steps li.failed::before { background: var(--danger); }
.step-title { display: flex; justify-content: space-between; gap: 14px; font-size: 13px; line-height: 1.6; }
.step-title strong { font-weight: 500; }
.step-title > span { color: var(--muted); white-space: nowrap; }
.steps p { margin: 6px 0; font-size: 13px; color: var(--text-2); line-height: 1.6; }
.steps .activity-error { color: var(--danger); }
.step-time { display: flex; flex-wrap: wrap; gap: 6px 16px; margin-top: 8px; font-size: 11px; color: var(--muted); }
.no-steps { margin: 32px 0; color: var(--muted); font-size: 13px; }
.live-note,.task-time{font-size:11px;color:var(--muted);line-height:1.8}.steps p{white-space:pre-wrap}
</style>
