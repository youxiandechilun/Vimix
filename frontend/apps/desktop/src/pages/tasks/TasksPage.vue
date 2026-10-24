<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import PageHeader from "@/components/common/PageHeader.vue";
import CollectionPagination from "@/components/common/CollectionPagination.vue";
import VIcon from "@/components/common/VIcon.vue";
import { usePageSize } from "@/composables/usePageSize";
import { dateTime } from "@/utils/format";
import { TASK_STATUSES, TASK_TYPES, isActiveTask, taskProgressCount, taskResultLink } from "./task-display";
import { useTaskList } from "./use-task-list";

const route = useRoute();
const router = useRouter();
const status = computed<string>({ get: () => typeof route.query.status === "string" ? route.query.status : "",
  set: (value: string) => replaceQuery(value, type.value, 1) });
const type = computed<string>({ get: () => typeof route.query.type === "string" ? route.query.type : "",
  set: (value: string) => replaceQuery(status.value, value, 1) });
const page = computed<number>({ get: () => { const value = Number(route.query.page); return Number.isSafeInteger(value) && value > 0 ? value : 1; },
  set: (value: number) => replaceQuery(status.value, type.value, value) });
const pageSize = usePageSize("vimix.tasks.pageSize");
const query = computed(() => ({ status: status.value, type: type.value, page: page.value, pageSize: pageSize.value }));
const visible = ref(!document.hidden);
const { tasks, total, loading, error, refresh } = useTaskList(query, visible);
const hasFilters = computed(() => Boolean(status.value || type.value));

function onVisibility(): void { visible.value = !document.hidden; }
document.addEventListener("visibilitychange", onVisibility);
onBeforeUnmount(() => document.removeEventListener("visibilitychange", onVisibility));
watch(pageSize, () => { page.value = 1; });
watch([total, loading], ([value, pending]) => { if (pending || error.value) return; const last = Math.max(1, Math.ceil(value / pageSize.value)); if (page.value > last) page.value = last; });
function replaceQuery(nextStatus: string, nextType: string, nextPage: number): void {
  void router.replace({ query: { ...(nextStatus ? { status: nextStatus } : {}), ...(nextType ? { type: nextType } : {}),
    ...(nextPage > 1 ? { page: nextPage } : {}) } });
}
function reset(): void { replaceQuery("", "", 1); }
</script>

<template>
  <div class="tasks-page">
    <PageHeader title="任务列表">
      <button type="button" class="btn" :disabled="loading" @click="refresh"><VIcon name="refresh" />{{ loading ? "刷新中…" : "刷新" }}</button>
    </PageHeader>
    <div class="filters">
      <label>任务类型<select v-model="type" class="input"><option value="">全部类型</option>
        <option v-for="(label, value) in TASK_TYPES" :key="value" :value="value">{{ label }}</option>
        <option v-if="type && !TASK_TYPES[type]" :value="type">其他任务（{{ type }}）</option>
      </select></label>
      <label>任务状态<select v-model="status" class="input"><option value="">全部状态</option>
        <option v-for="(label, value) in TASK_STATUSES" :key="value" :value="value">{{ label }}</option>
        <option v-if="status && !TASK_STATUSES[status]" :value="status">其他状态（{{ status }}）</option>
      </select></label>
      <button v-if="hasFilters" type="button" class="btn" @click="reset">重置</button>
    </div>
    <div v-if="error" class="load-error" role="status">{{ error }}<button type="button" class="link-btn" :disabled="loading" @click="refresh">重新加载</button></div>
    <section class="records" aria-label="我的任务" :aria-busy="loading">
      <div class="table-wrap">
        <table>
          <thead><tr><th>任务</th><th>状态与进度</th><th>提交时间</th><th>操作</th></tr></thead>
          <tbody>
            <tr v-for="task in tasks" :key="task.id">
              <td class="task-name"><strong>{{ task.title || TASK_TYPES[task.taskType] || "其他任务" }}</strong><span class="task-type">{{ TASK_TYPES[task.taskType] || `其他任务（${task.taskType}）` }}</span></td>
              <td class="task-progress">
                <span class="tag" :class="{ info: isActiveTask(task), danger: task.status === 'FAILED', warn: ['PARTIAL', 'UNKNOWN'].includes(task.status) }">{{ TASK_STATUSES[task.status] || `其他状态（${task.status}）` }}</span>
                <span v-if="task.progressText" class="stage">{{ task.progressText }}</span>
                <span v-if="taskProgressCount(task)" class="count">{{ taskProgressCount(task) }}</span>
                <span v-if="task.errorMessage" class="task-error">{{ task.errorMessage }}</span>
              </td>
              <td class="task-time"><time :datetime="task.createdAt">{{ dateTime(task.createdAt) }}</time><span v-if="task.updatedAt !== task.createdAt">更新 {{ dateTime(task.updatedAt) }}</span></td>
              <td><div class="row actions">
                <RouterLink v-if="task.referenceVideoId !== null" :to="`/references/${task.referenceVideoId}`" class="link-btn">来源视频</RouterLink>
                <RouterLink v-if="taskResultLink(task)" :to="taskResultLink(task)?.to ?? ''" class="link-btn">{{ taskResultLink(task)?.label }}</RouterLink>
                <span v-if="task.referenceVideoId === null && !taskResultLink(task)" class="muted">—</span>
              </div></td>
            </tr>
            <tr v-if="!tasks.length"><td colspan="4" class="empty" role="status">{{ loading ? "正在加载任务…" : error ? "任务列表暂未加载" : hasFilters ? "没有符合筛选条件的任务" : "暂无任务，提交视频分析或创作后可在这里查看进度" }}</td></tr>
          </tbody>
        </table>
      </div>
      <CollectionPagination v-model="page" v-model:page-size="pageSize" :total="total" :loading="loading" label="任务列表分页" />
    </section>
  </div>
</template>

<style scoped>
.tasks-page { height: 100%; min-height: 0; display: flex; flex-direction: column; gap: 20px; padding: 0 28px 24px; }
.tasks-page > .page-header { margin: 0; }
.filters { display: flex; align-items: flex-end; flex-wrap: wrap; gap: 14px; }
.filters label { display: flex; align-items: center; gap: 10px; color: var(--text-2); }
.filters select { width: 150px; }
.records { display: flex; flex-direction: column; flex: 1; min-height: 0; border-top: 1px solid var(--border); }
.table-wrap { flex: 1; min-height: 0; overflow: auto; overscroll-behavior: contain; }
table { width: 100%; min-width: 700px; border-collapse: collapse; text-align: left; }
th { position: sticky; top: 0; z-index: 1; background: var(--surface); color: var(--muted); font-weight: 400; }
th, td { padding: 18px 14px; border-bottom: 1px solid var(--border); vertical-align: top; }
th:first-child, td:first-child { padding-left: 0; }
th:last-child, td:last-child { padding-right: 0; }
.task-name { width: 32%; min-width: 190px; max-width: 360px; overflow-wrap: anywhere; }
.task-name strong { display: block; font-weight: 500; line-height: 1.6; }
.task-type, .task-time > span { display: block; margin-top: 6px; color: var(--muted); font-size: 13px; }
.task-progress { min-width: 220px; max-width: 380px; }
.stage, .count, .task-error { display: block; margin-top: 8px; line-height: 1.6; overflow-wrap: anywhere; }
.stage, .count { color: var(--text-2); }
.task-error { color: var(--danger); }
.task-time { white-space: nowrap; color: var(--text-2); font-variant-numeric: tabular-nums; }
.actions { flex-wrap: wrap; gap: 10px 14px; white-space: nowrap; }
.empty { height: 220px; text-align: center; vertical-align: middle; color: var(--muted); }
.load-error { display: flex; align-items: center; flex-wrap: wrap; gap: 12px; padding: 12px 14px; color: var(--danger); background: var(--danger-soft); border-radius: 8px; }
@media (max-width: 1050px) { .tasks-page { padding-right: 20px; padding-left: 20px; } }
</style>
