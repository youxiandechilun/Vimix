import type { MessageView } from "@/types/content";

const RECOVERABLE_PLAN_ERRORS = new Set(["PLAN_NOT_SAVED"]);

export interface PlanRecovery {
  messageId: number;
  taskId: number;
  savedShots: number;
  durationSec: number | null;
  nextShot: number | null;
  buttonLabel: string;
  description: string;
}

function seconds(value: number): string { return Number(value.toFixed(3)).toString(); }

/** Only structured plan-save failure and the persisted public draft can describe a continuation. */
export function planRecoveryFor(message: MessageView): PlanRecovery | null {
  if (message.role !== "AGENT" || message.kind !== "TEXT" || message.status !== "FAILED" || !message.chatTask
    || !message.chatTask.steps?.some(step => step.stepType === "PLAN_SAVE" && RECOVERABLE_PLAN_ERRORS.has(step.errorCode ?? ""))
    || message.process?.draft?.complete) return null;
  const draft = message.process?.draft;
  const savedShots = draft && Number.isInteger(draft.savedShots) && draft.savedShots > 0 && draft.savedShots <= 120 ? draft.savedShots : 0;
  const durationSec = savedShots && draft && Number.isFinite(draft.durationSec) && draft.durationSec >= 0 ? draft.durationSec : null;
  const nextShot = savedShots > 0 && savedShots < 120 ? savedShots + 1 : null;
  const progress = `已保存 ${savedShots} 个分镜${durationSec !== null ? `，累计 ${seconds(durationSec)} 秒` : ""}`
    + (draft?.targetDurationSec && Number.isFinite(draft.targetDurationSec) ? `（目标 ${seconds(draft.targetDurationSec)} 秒）` : "");
  return { messageId: message.id, taskId: message.chatTask.id, savedShots, durationSec, nextShot,
    buttonLabel: savedShots ? "继续未完成方案" : "补全可编辑方案",
    description: savedShots ? `${progress}。将保留已保存分镜，${nextShot ? `从第 ${nextShot} 镜继续编写。` : "继续完成方案校验与保存。"}`
      : "继续时沿用当前项目和已确认的画布设定，补全并保存可编辑方案。" };
}

export function latestPlanRecovery(messages: MessageView[]): PlanRecovery | null {
  const latestPlanIndex = messages.findLastIndex(message => message.kind === "PLAN" && message.plan !== null);
  for (let index = messages.length - 1; index > latestPlanIndex; index--) {
    const message = messages[index];
    if (!message) continue;
    const recovery = planRecoveryFor(message);
    if (recovery) return recovery;
  }
  return null;
}
