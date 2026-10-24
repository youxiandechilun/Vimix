import { ref } from "vue";
import { errorMessage } from "@/api/http";
import { referenceApi, workbenchApi } from "@/api/modules";
import type { ReferenceVideo } from "@/types/content";
import type { UserTaskView } from "./task-api";
import { retryReferenceIds } from "./task-display";

export interface TaskActionResult { id: number; title: string; success: boolean; message: string }

/** 批量动作逐项记录结果；重试只准备确认弹窗，不自动发起收费任务。 */
export function useTaskActions(refresh: () => Promise<void>) {
  const busy = ref(false);
  const results = ref<TaskActionResult[]>([]);
  const retryVideos = ref<ReferenceVideo[]>([]);
  const retryOpen = ref(false);

  async function cancel(tasks: UserTaskView[]): Promise<void> {
    if (busy.value) return;
    const eligible = tasks.filter(task => task.canCancel);
    if (!eligible.length) return;
    busy.value = true;
    results.value = [];
    try {
      for (const task of eligible) {
        try {
          const accepted = await workbenchApi.cancelTask(task.id);
          results.value.push({ id: task.id, title: task.title, success: accepted,
            message: accepted ? "已发送取消请求" : "当前任务已无法取消，请刷新状态" });
        } catch (cause) {
          results.value.push({ id: task.id, title: task.title, success: false, message: errorMessage(cause) });
        }
      }
    } finally {
      busy.value = false;
      await refresh();
    }
  }

  async function prepareRetry(tasks: UserTaskView[]): Promise<void> {
    if (busy.value) return;
    const ids = retryReferenceIds(tasks);
    if (!ids.length) return;
    busy.value = true;
    results.value = [];
    retryVideos.value = [];
    try {
      const settled = await Promise.allSettled(ids.map(id => referenceApi.get(id)));
      settled.forEach((result, index) => {
        if (result.status === "fulfilled") retryVideos.value.push(result.value);
        else {
          const task = tasks.find(item => item.referenceVideoId === ids[index])!;
          results.value.push({ id: task.id, title: task.title, success: false, message: errorMessage(result.reason) });
        }
      });
      retryOpen.value = retryVideos.value.length > 0;
    } finally { busy.value = false; }
  }

  return { busy, results, retryVideos, retryOpen, cancel, prepareRetry };
}
