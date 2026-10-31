<script setup lang="ts">
import { computed, toRef } from "vue";
import VIcon from "@/components/common/VIcon.vue";
import TaskRecoveryAction from "@/components/common/TaskRecoveryAction.vue";
import { interruptedTask, interruptionTitle } from "@/utils/task-interruption";
import { useSession } from "@/stores/session";
import { useReferenceAnalysis } from "./use-reference-analysis";
import type { ReferenceVideo, TaskRow } from "@/types/content";

const props = defineProps<{ referenceVideo: ReferenceVideo; latestTask: TaskRow | null; modelId: number | null;
  modelSupportsImages: boolean; disabled?: boolean }>();
const emit = defineEmits<{ completed: [] }>();
const session = useSession();
const analysis = useReferenceAnalysis(toRef(props, "referenceVideo"), toRef(props, "latestTask"), toRef(props, "modelId"),
  computed(() => session.profile?.id ?? null), () => emit("completed"));
const modelBlocked = computed(() => analysis.lockedModelId.value === undefined && (!props.modelId || !props.modelSupportsImages));
const status = computed(() => {
  switch (analysis.task.value?.status) {
    case "QUEUED": return "分析已提交，等待执行";
    case "RUNNING": return "正在分析参考视频";
    case "CANCEL_REQUESTED": return "正在取消分析";
    case "UNKNOWN": return "分析结果待核实，请勿重复提交";
    case "FAILED": return interruptedTask(analysis.task.value) ? interruptionTitle(analysis.task.value) : analysis.task.value.errorMessage || "视频分析失败，可重试或更换参考";
    case "CANCELLED": return "视频分析已取消";
    case "SUCCEEDED": case "PARTIAL": return "分析已结束，但尚无可用分析报告";
    default: return "先分析视频，再根据真实内容复刻";
  }
});
</script>

<template>
  <div class="reference-analysis" :aria-busy="analysis.busy.value || analysis.refreshing.value">
    <p class="analysis-status" role="status">{{ status }}</p>
    <p v-if="analysis.connectionMessage.value" class="muted" role="status">{{ analysis.connectionMessage.value }}</p>
    <details v-if="analysis.task.value && interruptedTask(analysis.task.value) && analysis.task.value.errorMessage" class="muted"><summary>查看中断原因</summary><p>{{ analysis.task.value.errorMessage }}</p></details>
    <TaskRecoveryAction v-if="analysis.task.value" :task-id="analysis.task.value.id" :status="analysis.task.value.status" @refreshed="analysis.refresh" />
    <p v-if="analysis.pollError.value" class="error" role="alert">进度读取失败：{{ analysis.pollError.value }}</p>
    <p v-if="analysis.message.value && !analysis.pending.value" class="error" role="status">{{ analysis.message.value }}</p>
    <template v-if="!analysis.pending.value">
      <p v-if="modelBlocked" class="muted">请在输入框选择支持看图的文本模型。</p>
      <button type="button" class="btn primary sm" :disabled="disabled || analysis.busy.value || modelBlocked"
        @click="analysis.start"><VIcon name="sparkle" :size="15" />{{ analysis.busy.value ? '提交中…' : analysis.lockedModelId.value !== undefined ? '确认原提交结果' : analysis.task.value ? '重新分析' : '分析视频' }}</button>
      <details class="analysis-pricing"><summary>查看分析计费</summary><p>文字分析按实际用量结算，本次授权上限 30 积分。</p><p>{{ analysis.transcriptionNotice.value }}</p></details>
    </template>
    <button v-if="analysis.pending.value" type="button" class="link-btn" :disabled="analysis.refreshing.value"
      @click="analysis.refresh">{{ analysis.refreshing.value ? '正在读取进度…' : '刷新进度' }}</button>
    <RouterLink v-if="analysis.task.value" class="link-btn task-link" to="/tasks">查看任务列表</RouterLink>
  </div>
</template>

<style scoped>
.reference-analysis { padding: 10px 0; font-size: 13px; line-height: 1.6; }
.reference-analysis p { margin: 0 0 10px; }
.analysis-status { color: var(--text-2); }
.error { color: var(--danger); }
.task-link { display: inline-block; margin-left: 12px; }
.analysis-pricing { margin-top: 10px; color: var(--muted); font-size: 12px; }
.analysis-pricing summary { cursor: pointer; }
.analysis-pricing p { margin: 6px 0 0; }
</style>
