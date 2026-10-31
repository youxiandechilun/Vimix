import type { UserTaskView } from "./task-api";

export const TASK_TYPES: Record<string, string> = {
  ANALYSIS: "视频分析", DISTILL: "规则提炼", CHAT: "创作对话", GENERATE: "生成镜头", REDO_SHOT: "重做镜头", COMPOSE: "合成成片", SPEECH: "口播配音", VIDEO_REVIEW: "视频内容验收", STUDIO: "创作工坊文字任务",
};
export const TASK_STATUSES: Record<string, string> = {
  QUEUED: "排队中", RUNNING: "进行中", SUCCEEDED: "已完成", FAILED: "失败", PARTIAL: "部分完成",
  UNKNOWN: "结果待核实", CANCEL_REQUESTED: "取消请求中", CANCELLED: "已取消",
};

const TASK_STEPS: Record<string, string> = {
  MEDIA_FETCH: "获取媒体", MODEL_START: "启动模型", ANALYSIS: "视频分析", DISTILL: "提炼规则",
  PLAN_SAVE: "保存可编辑方案",
  PLAN_OUTLINE: "保存总体方案",
  IMAGE: "生成图片", VIDEO: "生成视频", COMPOSE: "合成成片", SPEECH: "口播配音",
};

export function taskStepLabel(step: { stepType: string; progressText: string }): string {
  return TASK_STEPS[step.stepType] || step.progressText || "执行步骤";
}

export function isActiveTask(task: Pick<UserTaskView, "status">): boolean {
  return ["QUEUED", "RUNNING", "CANCEL_REQUESTED"].includes(task.status);
}

export function needsTaskRefresh(task: Pick<UserTaskView, "status">): boolean {
  return isActiveTask(task) || task.status === "UNKNOWN";
}

export function taskProgressCount(task: Pick<UserTaskView, "progressDone" | "progressTotal">): string | null {
  const { progressDone: done, progressTotal: total } = task;
  return done !== null && total !== null && Number.isSafeInteger(done) && Number.isSafeInteger(total)
    && done >= 0 && total > 0 && done <= total ? `已完成 ${done} / ${total}` : null;
}

/** 只使用服务端的真实步骤计数；失败任务不能被画成完成。 */
export function taskProgressPercent(task: Pick<UserTaskView, "status" | "progressDone" | "progressTotal">): number | null {
  if (!taskProgressCount(task)) return null;
  const percent = Math.floor(task.progressDone! * 100 / task.progressTotal!);
  return percent === 100 && task.status !== "SUCCEEDED" ? null : percent;
}

export function canRetryTask(task: Pick<UserTaskView, "taskType" | "status" | "referenceVideoId">): boolean {
  return task.taskType === "ANALYSIS" && ["FAILED", "CANCELLED"].includes(task.status) && task.referenceVideoId !== null;
}

export function retryReferenceIds(tasks: UserTaskView[]): number[] {
  return [...new Set(tasks.filter(canRetryTask).map(task => task.referenceVideoId!))];
}

export function tokenCount(value: number | null): string {
  return value === null ? "—" : value.toLocaleString("zh-CN");
}

export function taskResultLink(task: UserTaskView): { to: string; label: string } | null {
  if (task.taskType === "STUDIO" && task.projectId !== null) return { to: `/studio/${task.projectId}?section=creative&tab=cast&aiTask=${task.id}`, label: "查看创作工坊" };
  if (task.taskType === "ANALYSIS" && task.referenceVideoId !== null && task.analysisId !== null) {
    return { to: `/references/${task.referenceVideoId}/analysis?version=${task.analysisId}`, label: "查看分析" };
  }
  if (task.taskType === "DISTILL" && ["SUCCEEDED", "PARTIAL"].includes(task.status)) return { to: "/rules", label: "查看规则" };
  if (task.hasConversation && task.projectId !== null) return { to: `/workbench/${task.projectId}`, label: "查看会话" };
  return null;
}
