import { onScopeDispose, ref, watch, type Ref } from "vue";
import { workbenchApi } from "@/api/modules";
import { errorMessage } from "@/api/http";
import type { TaskView } from "@/types/content";

export interface TaskRecoveryFeedback { text: string; failed: boolean }

/** 只核实已提交的上游请求；不创建生成任务，不发起费用授权。 */
export function useTaskResultRecovery(scope: Readonly<Ref<string>>, refresh: () => Promise<void>) {
  const busyIds = ref<number[]>([]);
  const feedback = ref<Record<number, TaskRecoveryFeedback>>({});
  let version = 0;
  let active = true;
  watch(scope, () => { version++; busyIds.value = []; feedback.value = {}; }, { flush: "sync" });
  onScopeDispose(() => { active = false; version++; });

  async function recover(task: TaskView): Promise<void> {
    if (!task.canRecoverResult || task.recoveryInProgress || busyIds.value.includes(task.id)) return;
    const expected = version;
    const current = () => active && expected === version;
    busyIds.value = [...busyIds.value, task.id];
    feedback.value = { ...feedback.value, [task.id]: { text: "正在核实原请求并取回已完成结果…", failed: false } };
    try {
      const result = await workbenchApi.recoverTaskResults(task.id);
      if (!current()) return;
      const recovered = result.items.filter(item => item.status === "RECOVERED").length;
      const downloadPending = (item: (typeof result.items)[number]) => ["RUNNING", "CHECKING", "UNKNOWN"].includes(item.status)
        && item.message?.startsWith("上游已完成") && item.message.includes("文件尚未取回");
      const downloading = result.items.filter(downloadPending).length;
      const waiting = result.items.filter(item => ["RUNNING", "CHECKING"].includes(item.status) && !downloadPending(item)).length;
      const unknown = result.items.filter(item => item.status === "UNKNOWN" && !downloadPending(item)).length;
      const failed = result.items.filter(item => ["FAILED", "UNAVAILABLE"].includes(item.status));
      const parts: string[] = [];
      if (recovered) parts.push(`已找回 ${recovered} 个结果，可查看或用于继续生成`);
      if (downloading) parts.push(`${downloading} 个结果上游已完成，文件尚未取回；可稍后按原请求重试下载`);
      if (waiting) parts.push(`${waiting} 个原请求仍在处理，可稍后再次核实`);
      if (unknown) parts.push(`${unknown} 个原请求暂时无法核实，可稍后重试`);
      if (failed.length) parts.push(`${failed.length} 个结果暂未找回${failed[0]?.message ? `：${failed[0].message}` : ""}`);
      if (!parts.length) parts.push("本次没有可找回的结果");
      parts.push("本次未发起新生成，未扣费");
      feedback.value = { ...feedback.value, [task.id]: { text: parts.join("；"), failed: !recovered && (downloading > 0 || unknown > 0 || failed.length > 0) } };
      try { await refresh(); }
      catch (cause) {
        if (current()) feedback.value = { ...feedback.value, [task.id]: { text: `${parts.join("；")}。任务显示刷新失败，请刷新会话查看：${errorMessage(cause)}`, failed: true } };
      }
    } catch (cause) {
      if (current()) feedback.value = { ...feedback.value, [task.id]: { text: `核实暂未完成：${errorMessage(cause)}。没有发起新生成或新增扣费；可稍后再次核实原请求。`, failed: true } };
    } finally { if (current()) busyIds.value = busyIds.value.filter(id => id !== task.id); }
  }
  return { busyIds, feedback, recover };
}
