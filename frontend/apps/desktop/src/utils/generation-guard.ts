import type { MessageView, TaskView } from "@/types/content";

export function automaticTask(task: TaskView): boolean {
  return task.generationStage === "AUTO" || task.generationStage === "CONTINUOUS" || task.generationStage === "SMART";
}

/** 服务端任务投影是唯一状态来源；通知与原任务可能引用同一个任务。 */
export function unfinishedTask(messages: MessageView[], onlyAutomatic = false): TaskView | null {
  const tasks = new Map<number, TaskView>();
  for (const message of messages) for (const task of [message.task, message.chatTask]) if (task) tasks.set(task.id, task);
  return [...tasks.values()].reverse().find(task => !task.continuationTaskId && (!onlyAutomatic || automaticTask(task)) &&
    (["QUEUED", "RUNNING", "CANCEL_REQUESTED", "UNKNOWN"].includes(task.status) || (automaticTask(task) && (task.canResume === true || ["PARTIAL", "FAILED"].includes(task.status))))) ?? null;
}

export function generationGuardText(task: TaskView): string {
  if (automaticTask(task) && (task.canResume || ["PARTIAL", "FAILED"].includes(task.status))) return "原视频任务尚未完成，请先查看已生成结果或继续原任务。";
  if (task.status === "UNKNOWN") return "原任务结果正在核实，请查看原任务，暂不重新生成方案。";
  return "当前任务仍在执行，请等待完成后再生成新方案。";
}
