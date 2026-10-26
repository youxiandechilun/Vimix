<script setup lang="ts">
import { computed, onDeactivated, ref, watch } from "vue";
import ModalDialog from "@/components/common/ModalDialog.vue";
import VIcon from "@/components/common/VIcon.vue";
import { useToast } from "@/stores/toast";
import type { TaskActionResult } from "../use-task-actions";

const props = defineProps<{ results: TaskActionResult[]; busy: boolean; operation: "删除" | "取消" | "重试" }>();
const toast = useToast();
const completed = ref<TaskActionResult[]>([]);
const operation = ref(props.operation);
const noticeOpen = ref(false);
const detailsOpen = ref(false);
const failures = computed(() => completed.value.filter(result => !result.success));
const successCount = computed(() => completed.value.length - failures.value.length);
const title = computed(() => successCount.value ? "部分任务未完成" : `${operation.value}未完成`);
let published: TaskActionResult[] | null = null;

function successMessage(count: number): string {
  if (operation.value === "删除") return `已删除 ${count} 条任务记录`;
  if (operation.value === "取消") return `已发送 ${count} 项取消请求`;
  return `已提交 ${count} 项重试任务`;
}

function dismiss(): void { noticeOpen.value = false; detailsOpen.value = false; }

// 批量操作全部返回后只发布一次，避免每处理一项都弹提示或推挤任务表格。
watch([() => props.results, () => props.busy], ([results, busy]) => {
  if (busy || !results.length) {
    dismiss();
    completed.value = [];
    published = null;
    return;
  }
  if (published === results) return;
  published = results;
  operation.value = props.operation;
  completed.value = results.map(result => ({ ...result }));
  if (!failures.value.length) toast.success(successMessage(results.length));
  else noticeOpen.value = true;
}, { deep: true, immediate: true });
onDeactivated(dismiss);
</script>

<template>
  <Teleport to="body">
    <aside v-if="noticeOpen" class="task-feedback" aria-label="任务操作结果">
      <span class="feedback-icon" aria-hidden="true"><VIcon name="alert" :size="19" /></span>
      <div class="feedback-content">
        <div role="status" aria-live="polite">
          <strong>{{ title }}</strong>
          <p>{{ successCount }} 项已处理<span aria-hidden="true"> · </span>{{ failures.length }} 项未完成</p>
        </div>
        <button type="button" class="feedback-details" @click="detailsOpen = true">查看详情<VIcon name="chevron-right" :size="14" /></button>
      </div>
      <button type="button" class="feedback-close" aria-label="关闭操作结果" @click="dismiss"><VIcon name="close" :size="16" /></button>
    </aside>
  </Teleport>
  <ModalDialog :open="detailsOpen" :title="`${operation}结果`" :width="520" @close="detailsOpen = false">
    <p class="result-summary"><template v-if="successCount">{{ successMessage(successCount) }}，</template>{{ failures.length }} 项未完成。</p>
    <ul class="failed-tasks" aria-label="未完成的任务">
      <li v-for="result in failures" :key="result.id">
        <VIcon name="alert" :size="17" />
        <div><h3>{{ result.title || '未命名任务' }}</h3><p>{{ result.message }}</p></div>
      </li>
    </ul>
    <template #footer><button type="button" class="btn primary" @click="detailsOpen = false">知道了</button></template>
  </ModalDialog>
</template>

<style scoped>
.task-feedback { position: fixed; right: 28px; bottom: 28px; z-index: 90; width: 360px; max-width: calc(100vw - 40px); display: flex; align-items: flex-start; gap: 12px; padding: 16px; border: 1px solid var(--border); border-radius: 14px; background: var(--surface); box-shadow: var(--shadow-lg); -webkit-app-region: no-drag; }
.feedback-icon { width: 32px; height: 32px; display: grid; place-items: center; flex: none; border-radius: 50%; background: var(--warning-soft); color: var(--warning); }
.feedback-content { flex: 1; min-width: 0; }
.feedback-content strong { display: block; font-size: 14px; font-weight: 500; line-height: 1.5; color: var(--text); }
.feedback-content p { margin: 4px 0 8px; color: var(--muted); font-size: 12px; line-height: 1.5; }
.feedback-details { display: inline-flex; align-items: center; gap: 2px; padding: 0; border: 0; background: none; color: var(--text); font-size: 12px; line-height: 1.5; }
.feedback-details:hover { text-decoration: underline; }
.feedback-close { border: 0; background: none; color: var(--muted); display: grid; place-items: center; width: 24px; height: 24px; border-radius: 6px; padding: 0; flex: none; }
.feedback-close:hover { background: var(--surface-muted); color: var(--text); }
.feedback-close:focus-visible, .feedback-details:focus-visible { outline: 2px solid var(--primary); outline-offset: 3px; }
.result-summary { margin: 0 0 14px; color: var(--text-2); font-size: 13px; line-height: 1.6; }
.failed-tasks { list-style: none; padding: 0; margin: 0; }
.failed-tasks li { display: flex; align-items: flex-start; gap: 10px; padding: 14px 0; border-top: 1px solid var(--border); }
.failed-tasks li > .v-icon { color: var(--danger); margin-top: 2px; }
.failed-tasks li > div { min-width: 0; }
.failed-tasks h3 { margin: 0; font-weight: 500; font-size: 14px; line-height: 1.6; color: var(--text); overflow-wrap: anywhere; }
.failed-tasks p { margin: 5px 0 0; font-size: 13px; line-height: 1.6; color: var(--muted); white-space: pre-wrap; overflow-wrap: anywhere; }
@media (max-width: 700px) { .task-feedback { right: 20px; bottom: 20px; } }
</style>
