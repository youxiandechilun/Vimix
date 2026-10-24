<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import PageHeader from "@/components/common/PageHeader.vue";
import CollectionPagination from "@/components/common/CollectionPagination.vue";
import VIcon from "@/components/common/VIcon.vue";
import TextModelSelect from "@/components/common/TextModelSelect.vue";
import { usePageSize } from "@/composables/usePageSize";
import { useSession } from "@/stores/session";
import TaskFiltersForm from "./components/TaskFilters.vue";
import TaskTable from "./components/TaskTable.vue";
import TaskActivityDialog from "./components/TaskActivityDialog.vue";
import { canRetryTask } from "./task-display";
import { parseTaskFilters, taskFilterRoute, taskFiltersActive, taskListQuery, type TaskFilters } from "./task-filter";
import { useTaskList } from "./use-task-list";
import { useTaskActions } from "./use-task-actions";
import { useTaskCreators } from "./use-task-creators";
import { canDeleteTask, useTaskDelete } from "./use-task-delete";

const route = useRoute();
const router = useRouter();
const session = useSession();
const identity = computed(() => session.profile?.id ?? null);
const { creators, loading: creatorsLoading, error: creatorsError, refresh: refreshCreators } = useTaskCreators(identity);
const filters = computed(() => parseTaskFilters(route.query));
const page = computed<number>({
  get: () => { const value = Number(route.query.page); return Number.isSafeInteger(value) && value > 0 ? value : 1; },
  set: (value: number) => replaceQuery(filters.value, value),
});
const pageSize = usePageSize("vimix.tasks.pageSize");
const query = computed(() => taskListQuery(filters.value, page.value, pageSize.value));
const visible = ref(!document.hidden);
const autoRefresh = ref(true);
const { tasks, total, loading, error, refresh } = useTaskList(query, visible, autoRefresh);
const selected = ref(new Set<number>());
const chosenTasks = computed(() => tasks.value.filter(task => selected.value.has(task.id)));
const retryCount = computed(() => chosenTasks.value.filter(canRetryTask).length);
const cancelCount = computed(() => chosenTasks.value.filter(task => task.canCancel).length);
const deleteCount = computed(() => chosenTasks.value.filter(canDeleteTask).length);
const { busy: actionsBusy, results: actionResults, retryLockedModelId, retryMessage, cancel, prepareRetry } = useTaskActions(refresh, identity);
const deletion = useTaskDelete(refresh, identity);
const busy = computed(() => actionsBusy.value || deletion.busy.value);
const lastAction = ref<"actions" | "delete">("actions");
const results = computed(() => lastAction.value === "delete" ? deletion.results.value : actionResults.value);
const retryModelId = ref<number | null>(null);
const activityId = ref<number | null>(null);
const emptyText = computed(() => loading.value ? "正在加载任务…" : error.value ? "任务列表暂未加载" : taskFiltersActive(filters.value)
  ? "没有符合筛选条件的任务" : "暂无任务，提交视频分析或创作后可在这里查看进度");
const successCount = computed(() => results.value.filter(result => result.success).length);

function onVisibility(): void { visible.value = !document.hidden; }
document.addEventListener("visibilitychange", onVisibility);
onBeforeUnmount(() => document.removeEventListener("visibilitychange", onVisibility));
watch(pageSize, () => { page.value = 1; });
watch(query, () => { selected.value = new Set(); deletion.dismiss(); });
watch(tasks, list => { const ids = new Set(list.map(task => task.id)); selected.value = new Set([...selected.value].filter(id => ids.has(id))); });
watch([total, loading], ([value, pending]) => {
  if (pending || error.value) return;
  const last = Math.max(1, Math.ceil(value / pageSize.value));
  if (page.value > last) page.value = last;
});
function replaceQuery(next: TaskFilters, nextPage: number): void {
  void router.replace({ query: taskFilterRoute(next, nextPage) });
}
function toggle(id: number): void {
  const next = new Set(selected.value);
  if (next.has(id)) next.delete(id); else next.add(id);
  selected.value = next;
}
function toggleAll(): void {
  selected.value = tasks.value.every(task => selected.value.has(task.id)) ? new Set() : new Set(tasks.value.map(task => task.id));
}
function requestDelete(tasks: typeof chosenTasks.value): void {
  if (busy.value) return;
  lastAction.value = "delete";
  deletion.prepare(tasks);
}
function retry(tasks: typeof chosenTasks.value): void {
  if (busy.value) return;
  deletion.dismiss();
  lastAction.value = "actions";
  void prepareRetry(tasks, retryModelId.value);
}
function requestCancel(tasks: typeof chosenTasks.value): void {
  if (busy.value) return;
  deletion.dismiss();
  lastAction.value = "actions";
  void cancel(tasks);
}
</script>

<template>
  <div class="tasks-page">
    <PageHeader title="任务列表">
      <button type="button" class="btn" :disabled="loading" @click="refresh"><VIcon name="refresh" />{{ loading ? "刷新中…" : "刷新" }}</button>
    </PageHeader>
    <TaskFiltersForm :value="filters" :creators="creators" :creators-loading="creatorsLoading" @apply="replaceQuery($event, 1)" />
    <div v-if="creatorsError" class="load-error" role="status">博主筛选加载失败：{{ creatorsError }}<button type="button" class="link-btn" :disabled="creatorsLoading" @click="refreshCreators">重试</button></div>
    <div v-if="error" class="load-error" role="status">{{ error }}<button type="button" class="link-btn" :disabled="loading" @click="refresh">重新加载</button></div>
    <section class="records" aria-label="任务管理" :aria-busy="loading">
      <div class="table-toolbar">
        <div class="bulk-actions">
          <button type="button" class="btn sm" :disabled="busy || !retryCount" @click="retry(chosenTasks)"><VIcon name="refresh" :size="15" />重试{{ retryCount ? `（${retryCount}）` : '' }}</button>
          <button type="button" class="btn sm" :disabled="busy || !cancelCount" @click="requestCancel(chosenTasks)"><VIcon name="close" :size="15" />取消{{ cancelCount ? `（${cancelCount}）` : '' }}</button>
          <button type="button" class="btn sm danger" :disabled="busy || !deleteCount" :title="selected.size && !deleteCount ? '任务进行中或结果待核实，暂不能删除' : '删除选中的已结束任务记录'" @click="requestDelete(chosenTasks)"><VIcon name="trash" :size="15" />删除{{ deleteCount ? `（${deleteCount}）` : '' }}</button>
          <span v-if="selected.size" class="selection-count">已选 {{ selected.size }} 项</span>
        </div>
        <div class="list-controls">
          <div class="retry-model"><TextModelSelect v-model="retryModelId" :active="true" requires-images :disabled="busy" :locked-value="retryLockedModelId" /></div>
          <label class="auto-refresh"><input v-model="autoRefresh" type="checkbox" role="switch" /><span class="switch-track" aria-hidden="true" /><span>自动刷新</span></label>
        </div>
      </div>
      <p v-if="retryMessage" class="retry-message" role="status">{{ retryMessage }}</p>
      <div v-if="deletion.pending.value.length" class="delete-confirm" role="group" aria-label="确认删除任务记录">
        <div><strong>删除 {{ deletion.pending.value.length }} 条任务记录？</strong><p>只删除列表记录，报告和账单保留。<span v-if="deletion.skippedCount.value">另 {{ deletion.skippedCount.value }} 条任务尚未结束或待核实，将保留。</span></p></div>
        <div class="confirm-actions"><button type="button" class="btn sm" :disabled="busy" @click="deletion.dismiss">保留</button>
          <button type="button" class="btn sm danger" :disabled="busy" @click="deletion.confirm">{{ deletion.busy.value ? '删除中…' : '确认删除' }}</button></div>
      </div>
      <details v-if="results.length" class="action-results" open>
        <summary role="status">操作结果：{{ successCount }} 项成功，{{ results.length - successCount }} 项未完成</summary>
        <ul><li v-for="result in results" :key="result.id" :class="{ failed: !result.success }"><strong>#{{ result.id }} {{ result.title }}</strong><span>{{ result.message }}</span></li></ul>
      </details>
      <TaskTable :tasks="tasks" :selected="selected" :loading="loading" :busy="busy" :empty-text="emptyText"
        @toggle="toggle" @toggle-all="toggleAll" @retry="retry([$event])" @cancel="requestCancel([$event])" @remove="requestDelete([$event])" @activity="activityId = $event" />
      <CollectionPagination v-model="page" v-model:page-size="pageSize" :total="total" :loading="loading" label="任务列表分页" />
    </section>
    <TaskActivityDialog :task-id="activityId" @close="activityId = null" />
  </div>
</template>

<style scoped>
.tasks-page { height: 100%; min-height: 0; display: flex; flex-direction: column; gap: 14px; padding: 0 28px 24px; }
.tasks-page > .page-header { margin: 0; }
.records { display: flex; flex-direction: column; flex: 1; min-height: 220px; }
.table-toolbar { display: flex; justify-content: space-between; align-items: center; flex-wrap: wrap; gap: 12px; margin-bottom: 12px; }
.bulk-actions { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; }
.list-controls { display: flex; flex-wrap: wrap; align-items: center; gap: 12px 18px; }
.retry-model { width: 320px; max-width: 100%; }
.retry-model :deep(.text-model-select) { margin: 0; }
.retry-model :deep(label) { flex-wrap: nowrap; font-size: 12px; color: var(--muted); gap: 10px; white-space: nowrap; }
.retry-model :deep(select) { height: 32px; font-size: 12px; border-radius: 7px; }
.retry-message { margin: 0 0 12px; font-size: 13px; color: var(--text-2); line-height: 1.6; }
.delete-confirm { display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 12px; padding: 12px 14px; margin-bottom: 12px; border: 1px solid var(--border); border-radius: 8px; font-size: 13px; }
.delete-confirm strong { font-weight: 500; }
.delete-confirm p { margin: 5px 0 0; color: var(--muted); line-height: 1.6; }
.confirm-actions { display: flex; align-items: center; gap: 8px; }
.selection-count { color: var(--muted); font-size: 12px; }
.auto-refresh { display: inline-flex; align-items: center; gap: 8px; position: relative; color: var(--text-2); font-size: 13px; cursor: pointer; }
.auto-refresh input { position: absolute; width: 32px; height: 20px; opacity: 0; }
.switch-track { width: 32px; height: 18px; display: inline-block; background: var(--border-strong); border-radius: 10px; position: relative; transition: background .15s; }
.switch-track::after { content: ""; position: absolute; width: 14px; height: 14px; top: 2px; left: 2px; border-radius: 50%; background: var(--surface); transition: transform .15s; }
.auto-refresh input:checked + .switch-track { background: var(--info); }
.auto-refresh input:checked + .switch-track::after { transform: translateX(14px); }
.auto-refresh input:focus-visible + .switch-track { outline: 2px solid var(--info); outline-offset: 3px; }
.load-error { display: flex; align-items: center; flex-wrap: wrap; gap: 12px; padding: 12px 14px; color: var(--danger); background: var(--danger-soft); border-radius: 8px; }
.action-results { margin-bottom: 12px; border: 1px solid var(--border); border-radius: 8px; padding: 10px 14px; font-size: 13px; color: var(--text-2); }
.action-results summary { cursor: pointer; }
.action-results ul { margin: 8px 0 0; padding-left: 18px; max-height: 130px; overflow: auto; }
.action-results li { line-height: 1.6; }
.action-results strong { display: inline-block; max-width: 340px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; vertical-align: bottom; font-weight: 400; margin-right: 12px; }
.action-results .failed { color: var(--danger); }
@media (max-width: 1050px) { .tasks-page { padding-right: 20px; padding-left: 20px; } }
@media (max-height: 640px) { .tasks-page { height: auto; min-height: 100%; } .records :deep(.table-wrap) { max-height: 400px; flex-basis: 260px; } }
@media (prefers-reduced-motion: reduce) { .switch-track, .switch-track::after { transition: none; } }
</style>
