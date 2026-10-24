import type { UserTaskView } from "./task-api";

export const TASK_TYPES: Record<string, string> = {
  ANALYSIS: "视频分析", DISTILL: "规则提炼", CHAT: "创作对话", GENERATE: "生成镜头", REDO_SHOT: "重做镜头", COMPOSE: "合成成片",
};
export const TASK_STATUSES: Record<string, string> = {
  QUEUED: "排队中", RUNNING: "进行中", SUCCEEDED: "已完成", FAILED: "失败", PARTIAL: "部分完成",
  UNKNOWN: "结果待核实", CANCEL_REQUESTED: "取消请求中", CANCELLED: "已取消",
};

export function isActiveTask(task: Pick<UserTaskView, "status">): boolean {
  return ["QUEUED", "RUNNING", "CANCEL_REQUESTED"].includes(task.status);
}

export function needsTaskRefresh(task: Pick<UserTaskView, "status">): boolean {
  return isActiveTask(task) || task.status === "UNKNOWN";
}

export function taskProgressCount(task: Pick<UserTaskView, "progressDone" | "progressTotal">): string | null {
  const { progressDone: done, progressTotal: total } = task;
  return done !== null && total !== null && total > 0 && done <= total ? `已完成 ${done} / ${total}` : null;
}

export function taskResultLink(task: UserTaskView): { to: string; label: string } | null {
  if (task.taskType === "ANALYSIS" && task.referenceVideoId !== null && ["SUCCEEDED", "PARTIAL"].includes(task.status)) {
    return { to: `/references/${task.referenceVideoId}/analysis`, label: "查看分析" };
  }
  if (task.taskType === "DISTILL" && ["SUCCEEDED", "PARTIAL"].includes(task.status)) return { to: "/rules", label: "查看规则" };
  if (task.projectId !== null) return { to: `/workbench/${task.projectId}`, label: "查看会话" };
  return null;
}
