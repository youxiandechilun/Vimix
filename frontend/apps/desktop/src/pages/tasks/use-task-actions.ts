import { computed, onActivated, onDeactivated, onScopeDispose, ref, watch, type Ref } from "vue";
import { errorMessage } from "@/api/http";
import { referenceApi, workbenchApi } from "@/api/modules";
import type { ReferenceVideo } from "@/types/content";
import type { UserTaskView } from "./task-api";
import { retryReferenceIds } from "./task-display";
import { useDirectAnalysis } from "@/components/creators/use-direct-analysis";

export interface TaskActionResult { id: number; title: string; success: boolean; message: string }

/** 批量动作逐项记录结果；重试沿页面内所选模型直接提交。 */
export function useTaskActions(refresh: () => Promise<void>, userId: Ref<number | null>) {
  const actionBusy = ref(false);
  const results = ref<TaskActionResult[]>([]);
  const retryVideos = ref<ReferenceVideo[]>([]);
  const retryModelId = ref<number | null>(null);
  const analysis = useDirectAnalysis(retryVideos, retryModelId, userId);
  const busy = computed(() => actionBusy.value || analysis.busy.value);
  let generation = 0;
  let disposed = false;
  let active = true;
  onScopeDispose(() => { disposed = true; generation++; });
  onDeactivated(() => { active = false; generation++; actionBusy.value = false; });
  onActivated(() => { active = true; generation++; actionBusy.value = false; });
  watch(userId, () => {
    generation++;
    actionBusy.value = false;
    results.value = [];
    retryVideos.value = [];
    retryModelId.value = null;
  }, { flush: "sync" });

  function currentAction(): (() => boolean) | null {
    const identity = userId.value;
    if (disposed || !active || busy.value || identity === null) return null;
    const origin = ++generation;
    return () => !disposed && active && generation === origin && userId.value === identity;
  }

  async function cancel(tasks: UserTaskView[]): Promise<void> {
    const eligible = tasks.filter(task => task.canCancel);
    if (!eligible.length) return;
    const isCurrent = currentAction();
    if (!isCurrent) return;
    actionBusy.value = true;
    results.value = [];
    try {
      for (const task of eligible) {
        if (!isCurrent()) return;
        try {
          const accepted = await workbenchApi.cancelTask(task.id);
          if (!isCurrent()) return;
          results.value.push({ id: task.id, title: task.title, success: accepted,
            message: accepted ? "已发送取消请求" : "当前任务已无法取消，请刷新状态" });
        } catch (cause) {
          if (!isCurrent()) return;
          results.value.push({ id: task.id, title: task.title, success: false, message: errorMessage(cause) });
        }
      }
    } finally {
      if (isCurrent()) {
        actionBusy.value = false;
        await refresh();
      }
    }
  }

  async function prepareRetry(tasks: UserTaskView[], modelId: number | null): Promise<void> {
    const ids = retryReferenceIds(tasks);
    if (!ids.length) return;
    const isCurrent = currentAction();
    if (!isCurrent) return;
    actionBusy.value = true;
    results.value = [];
    retryVideos.value = [];
    try {
      const settled = await Promise.allSettled(ids.map(id => referenceApi.get(id)));
      if (!isCurrent()) return;
      settled.forEach((result, index) => {
        if (result.status === "fulfilled") retryVideos.value.push(result.value);
        else {
          const task = tasks.find(item => item.referenceVideoId === ids[index]);
          if (task) results.value.push({ id: task.id, title: task.title, success: false, message: errorMessage(result.reason) });
        }
      });
      retryModelId.value = modelId;
      const submitted = await analysis.start();
      if (!isCurrent() || (submitted && !submitted.isCurrent())) return;
      if (submitted) {
        for (const item of submitted.items) {
          const original = tasks.find(task => task.referenceVideoId === item.videoId);
          if (!original) continue;
          results.value.push({ id: original.id, title: original.title, success: item.task !== null,
            message: item.task ? "已提交新的分析任务" : errorMessage(item.error) });
        }
        await refresh();
      }
    } finally { if (isCurrent()) actionBusy.value = false; }
  }

  return { busy, results, retryLockedModelId: analysis.lockedModelId, retryMessage: analysis.message, cancel, prepareRetry };
}
