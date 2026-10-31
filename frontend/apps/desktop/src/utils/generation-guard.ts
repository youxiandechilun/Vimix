import type { MessageView, TaskView } from "@/types/content";

export function automaticTask(task: TaskView): boolean {
  return task.generationStage === "AUTO" || task.generationStage === "CONTINUOUS" || task.generationStage === "SMART";
}

export function audioTimingBlocked(task: TaskView): boolean {
  return !!task.audioTimingRepair || task.errorCode === "AUDIO_TIMING_BLOCKED"
    || task.steps?.some(step => step.errorCode === "AUDIO_TIMING_BLOCKED") === true;
}

/** A fully stopped audio timing failure does not make the project's next draft read-only. */
export function terminalAudioPause(task: TaskView): boolean {
  return automaticTask(task) && !task.continuationTaskId && ["PARTIAL", "FAILED"].includes(task.status)
    && audioTimingBlocked(task) && !task.recoveryInProgress
    && !!task.steps?.length && task.steps.every(step => ["SUCCEEDED", "FAILED", "CANCELLED"].includes(step.status));
}

/** Only the server can prove a stopped quality failure is eligible for a new text repair plan. */
export function terminalQualityPause(task: TaskView): boolean {
  return automaticTask(task) && task.canAutoRepair === true && !task.continuationTaskId && ["PARTIAL", "FAILED"].includes(task.status)
    && (task.errorCode === "VIDEO_QUALITY_BLOCKED" || task.steps?.some(step => step.errorCode === "VIDEO_QUALITY_BLOCKED"))
    && !task.recoveryInProgress && !!task.steps?.length
    && task.steps.every(step => ["SUCCEEDED", "FAILED", "CANCELLED"].includes(step.status));
}

/** Manual repair is offered only when the original task cannot adapt its audio automatically. */
export function canRepairAudioPlan(task: TaskView): boolean {
  return terminalAudioPause(task) && task.audioTimingRepair?.autoAdaptable !== true;
}

export function planBlockingTask(messages: MessageView[]): TaskView | null {
  return unfinishedTask(messages.map(message => ({ ...message,
    task: message.task && (terminalAudioPause(message.task) || terminalQualityPause(message.task)) ? null : message.task,
    chatTask: message.chatTask && (terminalAudioPause(message.chatTask) || terminalQualityPause(message.chatTask)) ? null : message.chatTask,
  })));
}

export function latestAudioRepairTask(messages: MessageView[]): TaskView | null {
  const tasks = new Map<number, TaskView>();
  for (const message of messages) for (const task of [message.task, message.chatTask]) if (task) tasks.set(task.id, task);
  return [...tasks.values()].reverse().find(canRepairAudioPlan) ?? null;
}

/** A new independently confirmed plan may follow a proven stopped failure; the original stays protected. */
export function mediaBlockingTask(messages: MessageView[], targetPlanId: number): TaskView | null {
  if (!Number.isSafeInteger(targetPlanId) || targetPlanId < 1) return unfinishedTask(messages);
  const tasks = new Map<number, TaskView>();
  for (const message of messages) for (const task of [message.task, message.chatTask]) if (task) tasks.set(task.id, task);
  const previous = new Set([...tasks.values()].filter(task => Number.isSafeInteger(task.planVersionId) && task.planVersionId! > 0
    && task.planVersionId !== targetPlanId && (terminalAudioPause(task) || terminalQualityPause(task))).map(task => task.id));
  return unfinishedTask(messages.map(message => ({ ...message,
    task: message.task && previous.has(message.task.id) ? null : message.task,
    chatTask: message.chatTask && previous.has(message.chatTask.id) ? null : message.chatTask,
  })));
}

/** 服务端任务投影是唯一状态来源；通知与原任务可能引用同一个任务。 */
export function unfinishedTask(messages: MessageView[], onlyAutomatic = false): TaskView | null {
  const tasks = new Map<number, TaskView>();
  for (const message of messages) for (const task of [message.task, message.chatTask]) if (task) tasks.set(task.id, task);
  return [...tasks.values()].reverse().find(task => !task.continuationTaskId && (!onlyAutomatic || automaticTask(task)) &&
    (["QUEUED", "RUNNING", "CANCEL_REQUESTED", "UNKNOWN"].includes(task.status) || (automaticTask(task) && (task.canResume === true || ["PARTIAL", "FAILED"].includes(task.status))))) ?? null;
}

export function generationGuardText(task: TaskView): string {
  if (task.recoveryInProgress) return "正在按原请求核实并取回已完成文件，请勿重复生成。";
  if (task.recoveredResultCount && automaticTask(task)) return "原任务未完成，请先处理原任务。";
  if ((task.steps ?? []).some(step => ["RESULT_DOWNLOAD_PENDING", "RESULT_DOWNLOAD_FAILED"].includes(step.errorCode ?? "")))
    return ["FAILED", "PARTIAL"].includes(task.status) ? "上游已完成，文件尚未取回，请核实原任务结果。" : "上游已完成，正在按原任务取回文件，请勿重复生成。";
  if (automaticTask(task) && (task.canResume || ["PARTIAL", "FAILED"].includes(task.status))) return "原视频任务尚未完成，请先查看已生成结果或继续原任务。";
  if (task.status === "UNKNOWN") return "原任务结果正在核实，请查看原任务，暂不重新生成方案。";
  return "当前任务仍在执行，请等待完成后再生成新方案。";
}
