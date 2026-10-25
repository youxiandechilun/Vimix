<script setup lang="ts">
import ModalDialog from "@/components/common/ModalDialog.vue";
import type { UserTaskView } from "../task-api";

const props = defineProps<{ tasks: UserTaskView[]; skippedCount: number; busy: boolean }>();
const emit = defineEmits<{ close: []; confirm: [] }>();

function close(): void {
  if (!props.busy) emit("close");
}

function confirm(): void {
  if (!props.busy && props.tasks.length) emit("confirm");
}
</script>

<template>
  <ModalDialog :open="tasks.length > 0" title="删除任务记录？" :width="480" @close="close">
    <div class="delete-task-content" :aria-busy="busy">
      <p v-if="tasks.length === 1" class="delete-task-name">{{ tasks[0]?.title || '未命名任务' }}</p>
      <p v-else class="delete-task-count">将删除 {{ tasks.length }} 条任务记录。</p>
      <p class="delete-task-description">只删除列表记录，报告和账单保留。</p>
      <p v-if="tasks.some(task => task.status === 'UNKNOWN')" class="delete-task-description">待核实请求和积分占用会保留，仍需核对。</p>
      <p v-if="skippedCount" class="delete-task-skipped">另 {{ skippedCount }} 条任务尚未结束，将保留。</p>
      <p v-if="busy" class="delete-task-progress" role="status">正在删除，请稍候…</p>
    </div>
    <template #footer>
      <button type="button" class="btn" :disabled="busy" @click="close">取消</button>
      <button type="button" class="btn danger" :disabled="busy || !tasks.length" @click="confirm">{{ busy ? '删除中…' : '确认删除' }}</button>
    </template>
  </ModalDialog>
</template>

<style scoped>
.delete-task-content { color: var(--text-2); font-size: 14px; line-height: 1.7; }
.delete-task-content p { margin: 0 0 10px; }
.delete-task-content p:last-child { margin-bottom: 0; }
.delete-task-name { color: var(--text); font-weight: 500; overflow-wrap: anywhere; }
.delete-task-count { color: var(--text); font-weight: 500; }
.delete-task-description, .delete-task-skipped { color: var(--muted); }
.delete-task-progress { color: var(--text-2); }
</style>
