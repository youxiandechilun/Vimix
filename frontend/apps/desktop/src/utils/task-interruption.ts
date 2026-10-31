interface TaskFailure { status: string; errorCode?: string | null }
const interruptions = new Set([
  "STUDIO_MODEL_TIMEOUT", "STUDIO_START_UNKNOWN", "UNIT_STALE", "UNIT_INTERRUPTED", "ANALYSIS_INTERRUPTED",
  "UPSTREAM_RESPONSE_INTERRUPTED", "UPSTREAM_UNAVAILABLE", "UPSTREAM_RATE_LIMITED", "UPSTREAM_USAGE_UNCONFIRMED",
  "AGENT_UNAVAILABLE", "PREPARATION_INTERRUPTED", "UNIT_START_UNKNOWN", "WAITING_STOPPED",
]);

/** 仅改变呈现，不改变FAILED/UNKNOWN业务状态，也不据此授权重新请求模型。 */
export function interruptedTask(task: TaskFailure | null | undefined): boolean {
  return !!task && ["FAILED", "PARTIAL", "UNKNOWN"].includes(task.status) && interruptions.has(task.errorCode ?? "");
}

export function interruptionTitle(task: TaskFailure): string {
  if (task.errorCode === "WAITING_STOPPED") return "等待已结束，原内容和费用记录已保留";
  if (task.status === "UNKNOWN") return "原任务结果待核实，内容和请求记录已保留";
  if (task.errorCode === "UPSTREAM_RATE_LIMITED") return "模型服务暂时受限，可稍后重试";
  return "本次生成暂时中断，草稿和已有内容已保留";
}
