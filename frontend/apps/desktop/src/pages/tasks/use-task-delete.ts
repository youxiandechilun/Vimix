import { onScopeDispose, ref, watch, type Ref } from "vue";
import { errorMessage } from "@/api/http";
import { taskApi, type UserTaskView } from "./task-api";
import type { TaskActionResult } from "./use-task-actions";

export function canDeleteTask(task: Pick<UserTaskView, "status">): boolean {
  return ["SUCCEEDED", "FAILED", "PARTIAL", "CANCELLED"].includes(task.status);
}

export function taskDeleteReason(task: Pick<UserTaskView, "status">): string {
  if (canDeleteTask(task)) return "删除列表记录";
  return task.status === "UNKNOWN" ? "结果待核实，暂不能删除" : "任务尚未结束，暂不能删除";
}

/** 删除只影响列表记录；确认后逐项提交，身份变更立即停止余下请求。 */
export function useTaskDelete(refresh: () => Promise<void>, identity: Ref<number | null>) {
  const busy = ref(false);
  const pending = ref<UserTaskView[]>([]);
  const skippedCount = ref(0);
  const results = ref<TaskActionResult[]>([]);
  let generation = 0;

  function dismiss(): void {
    if (busy.value) return;
    pending.value = [];
    skippedCount.value = 0;
  }

  watch(identity, () => {
    generation++;
    pending.value = [];
    skippedCount.value = 0;
    results.value = [];
  }, { flush: "sync" });
  onScopeDispose(() => { generation++; });

  function prepare(tasks: UserTaskView[]): void {
    if (busy.value || identity.value === null) return;
    const unique = [...new Map(tasks.map(task => [task.id, task])).values()];
    pending.value = unique.filter(canDeleteTask);
    skippedCount.value = unique.length - pending.value.length;
    results.value = [];
  }

  async function confirm(): Promise<void> {
    if (busy.value || !pending.value.length || identity.value === null) return;
    const current = generation;
    const requested = pending.value;
    busy.value = true;
    results.value = [];
    try {
      for (const task of requested) {
        if (generation !== current) break;
        try {
          await taskApi.remove(task.id);
          if (generation === current) results.value.push({ id: task.id, title: task.title, success: true, message: "已删除列表记录" });
        } catch (cause) {
          if (generation === current) results.value.push({ id: task.id, title: task.title, success: false, message: errorMessage(cause) });
        }
      }
    } finally {
      busy.value = false;
      if (generation === current) {
        dismiss();
        await refresh();
      }
    }
  }

  return { busy, pending, skippedCount, results, prepare, dismiss, confirm };
}
