import { onScopeDispose, ref, watch, type Ref } from "vue";
import { errorMessage } from "@/api/http";
import { transientRequestFailure, recoveryDelay } from "@/utils/request-recovery";
import { taskApi, type TaskListQuery, type UserTaskView } from "./task-api";
import { isActiveTask, needsTaskRefresh } from "./task-display";

/** 刷新保留当前内容；请求完成后再排下轮，隐藏或离开时取消。 */
export function useTaskList(query: Ref<TaskListQuery>, visible: Ref<boolean>, autoRefresh: Ref<boolean> = ref(true)) {
  const tasks = ref<UserTaskView[]>([]);
  const total = ref(0);
  const loading = ref(false);
  const error = ref<string | null>(null);
  const connectionMessage = ref<string | null>(null);
  let controller: AbortController | null = null;
  let timer: ReturnType<typeof setTimeout> | null = null;
  let requestVersion = 0;
  let consecutiveFailures = 0;
  let disposed = false;

  function stop(): void {
    if (timer) clearTimeout(timer);
    timer = null;
    controller?.abort();
    requestVersion++;
    loading.value = false;
  }

  async function load(manual = false): Promise<void> {
    if (disposed || !visible.value) return;
    stop();
    if (manual) consecutiveFailures = 0;
    const version = requestVersion;
    const current = new AbortController();
    controller = current;
    loading.value = true;
    try {
      const result = await taskApi.list(query.value, current.signal);
      if (version !== requestVersion || current.signal.aborted) return;
      tasks.value = result.list;
      total.value = result.total;
      error.value = null;
      connectionMessage.value = null;
      consecutiveFailures = 0;
    } catch (cause) {
      if (version !== requestVersion || current.signal.aborted) return;
      consecutiveFailures++;
      if (transientRequestFailure(cause)) {
        error.value = null;
        connectionMessage.value = "连接暂时中断，正在后台刷新任务状态；已有任务会继续执行。";
      } else { error.value = errorMessage(cause); connectionMessage.value = null; }
    } finally {
      if (version === requestVersion && !current.signal.aborted) {
        loading.value = false;
        if (autoRefresh.value && !error.value && (connectionMessage.value || tasks.value.some(needsTaskRefresh)) && visible.value) {
          const interval = tasks.value.some(isActiveTask) ? 3_000 : 15_000;
          timer = setTimeout(() => { void load(); }, recoveryDelay(interval, consecutiveFailures));
        }
      }
    }
  }

  watch([query, visible], () => { stop(); if (visible.value) void load(true); }, { immediate: true });
  watch(autoRefresh, (enabled) => {
    if (timer) clearTimeout(timer);
    timer = null;
    if (enabled && visible.value) void load(true);
  });
  onScopeDispose(() => { disposed = true; stop(); });
  return { tasks, total, loading, error, connectionMessage, refresh: () => load(true) };
}
