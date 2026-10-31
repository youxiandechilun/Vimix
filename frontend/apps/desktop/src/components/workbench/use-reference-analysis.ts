import { computed, onActivated, onDeactivated, onScopeDispose, ref, watch, type Ref } from "vue";
import { referenceApi } from "@/api/modules";
import { ApiError, errorMessage } from "@/api/http";
import { useDirectAnalysis } from "@/components/creators/use-direct-analysis";
import type { ReferenceVideo, TaskRow } from "@/types/content";
import { transientRequestFailure, recoveryDelay } from "@/utils/request-recovery";

const activeStatuses = new Set(["QUEUED", "RUNNING", "CANCEL_REQUESTED", "UNKNOWN"]);

/** 分析使用独立授权，原会话只观察已接收任务，恢复页面不会自动重新提交。 */
export function useReferenceAnalysis(video: Ref<ReferenceVideo>, latestTask: Ref<TaskRow | null>,
  modelId: Ref<number | null>, userId: Ref<number | null>, completed: () => void) {
  const videos = computed(() => [video.value]);
  const submission = useDirectAnalysis(videos, modelId, userId);
  const task = ref<TaskRow | null>(null);
  const pollError = ref("");
  const connectionMessage = ref("");
  const refreshing = ref(false);
  const visible = ref(!document.hidden);
  const pending = computed(() => task.value !== null && activeStatuses.has(task.value.status));
  let timer: ReturnType<typeof setTimeout> | null = null;
  let controller: AbortController | null = null;
  let version = 0;
  let failures = 0;
  let pollBlocked = false;
  let notifiedTask: number | null = null;
  let active = true;
  let disposed = false;

  function stop(): void {
    if (timer) clearTimeout(timer);
    timer = null;
    controller?.abort();
    controller = null;
    version++;
    refreshing.value = false;
  }

  function notifyResult(): void {
    const current = task.value;
    if (current && !activeStatuses.has(current.status) && notifiedTask !== current.id) {
      notifiedTask = current.id;
      completed();
    }
  }

  async function refresh(): Promise<void> {
    if (disposed || !active || !visible.value || !task.value) return;
    stop();
    const generation = version;
    const currentId = task.value.id;
    const abort = new AbortController();
    controller = abort;
    refreshing.value = true;
    try {
      const result = await referenceApi.task(currentId, abort.signal);
      if (abort.signal.aborted || generation !== version) return;
      task.value = result;
      pollError.value = "";
      connectionMessage.value = ""; pollBlocked = false;
      failures = 0;
      notifyResult();
    } catch (cause) {
      if (abort.signal.aborted || generation !== version) return;
      failures++;
      if (transientRequestFailure(cause)) {
        pollError.value = ""; connectionMessage.value = "连接暂时中断，正在后台核实分析进度；未重新提交分析。";
      } else { pollBlocked = true; pollError.value = errorMessage(cause); connectionMessage.value = ""; }
    } finally {
      if (generation === version && !abort.signal.aborted) {
        refreshing.value = false;
        if (pending.value && !pollBlocked && visible.value) {
          timer = setTimeout(() => { void refresh(); }, recoveryDelay(task.value?.status === "UNKNOWN" ? 15_000 : 3_000, failures));
        }
      }
    }
  }

  async function start(): Promise<void> {
    if (pending.value) return;
    const result = await submission.start();
    if (!result?.isCurrent()) return;
    const accepted = result.items.find(item => item.videoId === video.value.id)?.task;
    if (!accepted) {
      if (result.items.some(item => item.error instanceof ApiError && item.error.code === "CONFLICT")) {
        try {
          const existing = await referenceApi.analyses(video.value.id);
          if (!result.isCurrent()) return;
          if (existing.versions.length) { completed(); return; }
          task.value = existing.latestTask;
          if (pending.value) void refresh();
        } catch (cause) { if (result.isCurrent()) pollError.value = errorMessage(cause); }
      }
      return;
    }
    stop();
    task.value = accepted;
    failures = 0;
    pollError.value = "";
    void refresh();
  }

  async function retryRefresh(): Promise<void> { failures = 0; pollBlocked = false; await refresh(); }
  function visibilityChanged(): void {
    visible.value = !document.hidden;
    stop();
    if (visible.value && pending.value) void retryRefresh();
  }
  document.addEventListener("visibilitychange", visibilityChanged);
  watch([() => video.value.id, userId], () => {
    stop(); task.value = null; notifiedTask = null; failures = 0; pollBlocked = false; pollError.value = ""; connectionMessage.value = "";
  }, { flush: "sync" });
  watch([latestTask, () => video.value.id], () => {
    stop();
    if (userId.value === null) { task.value = null; return; }
    task.value = latestTask.value;
    failures = 0;
    pollBlocked = false; connectionMessage.value = "";
    pollError.value = "";
    if (pending.value) void refresh();
  }, { immediate: true });
  onDeactivated(() => { active = false; stop(); });
  onActivated(() => { if (!active) { active = true; if (pending.value) void retryRefresh(); } });
  onScopeDispose(() => { disposed = true; stop(); document.removeEventListener("visibilitychange", visibilityChanged); });

  return { task, pending, pollError, connectionMessage, refreshing, busy: submission.busy, message: submission.message,
    lockedModelId: submission.lockedModelId, transcriptionNotice: submission.transcriptionNotice, start, refresh: retryRefresh };
}
