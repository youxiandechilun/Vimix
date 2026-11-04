import type { StudioAiJob } from "./studio-ai-result";
import { interruptedTask } from "@/utils/task-interruption";

export const STUDIO_TASK_LABELS: Record<string, string> = {
  SCRIPT_RECOMMEND: "推荐剧本设定",
  SCRIPT_CREATE: "创作剧本",
  VIDEO_PROMPT: "生成视频提示词",
  ASSETS: "识别角色、场景与物品", ORIGINAL_ASSETS: "识别角色、场景与物品",
  ASSET_AUDIT: "补全设定", ORIGINAL_ASSET_COVERAGE: "核对素材完整性",
  ASSET_DESCRIPTION: "优化描述", ORIGINAL_ASSET_DESCRIPTION: "优化描述",
  STORYBOARD: "编排分镜", ORIGINAL_STORYBOARD: "编排分镜",
  STORYBOARD_SPLIT: "拆分镜头", STORYBOARD_DETAIL: "细化分镜", STORYBOARD_REFINE: "优化所选分镜",
  STORYBOARD_REGENERATE: "重新编排分镜", ORIGINAL_STORYBOARD_REORDER: "重排问题镜头",
  ORIGINAL_STORYBOARD_CALIBRATION: "校准全片素材与场景",
};
export function studioTaskSubject(job: StudioAiJob): string {
  if (job.operation === "SCRIPT_RECOMMEND") return "剧本创作建议";
  if (job.operation === "SCRIPT_CREATE") return "剧本创作";
  if (job.targetAsset) return ({ character: "角色", scene: "场景", prop: "物品" }[job.targetAsset.kind] + " · " + job.targetAsset.name);
  if (job.targetShots?.length) return "镜头 " + job.targetShots.map(shot => shot.order).join("、");
  if (!job.operation) return "当前项目";
  return job.operation.includes("ASSET") ? "当前剧本的角色、场景与物品" : "当前剧本的分镜";
}
export function studioTaskStatus(job: StudioAiJob, applied = false): string {
  if (interruptedTask(job)) return job.errorCode === "WAITING_STOPPED" ? "等待已结束" : job.status === "UNKNOWN" ? "正在核实原任务" : "暂时中断";
  if (job.status === "SUCCEEDED") return applied ? "已完成并应用" : "已完成，可查看结果";
  return ({ RUNNING: "正在处理", QUEUED: "等待执行", UNKNOWN: "正在核实原任务", FAILED: "生成失败",
    CANCEL_REQUESTED: "正在取消", CANCELLED: "已取消" } as Record<string,string>)[job.status] ?? job.status;
}
