import type { ContentType, UsageStatus, UsageSummary } from "./types";

export const contentTypes: Record<ContentType, string> = { TEXT: "文字", IMAGE: "图片", VIDEO: "视频", TRANSCRIPTION: "语音转写", SPEECH: "口播配音", OTHER: "其他" };
export const usageStatuses: Record<UsageStatus, string> = {
  RESERVED: "等待使用", RUNNING: "使用中", AWAITING_USAGE: "用量待确认", PARTIALLY_SETTLED: "部分扣费",
  RECONCILING: "待核实", SETTLED: "已结算", RELEASED: "已释放",
};
export const mediaStatuses: Record<string, string> = { DELIVERED: "已交付", FAILED: "失败", UNKNOWN: "结果待确认", WAIVED: "平台承担" };
export const purposeLabels: Record<string, string> = {
  CHAT: "对话", ANALYSIS: "视频分析", DISTILL: "规则提炼", GENERATION: "内容生成", GENERATE: "内容生成",
  REDO_SHOT: "镜头重做", COMPOSE: "合成", TRANSCRIPTION: "语音转写", SPEECH: "口播配音",
};
export const taskStatuses: Record<string, string> = {
  QUEUED: "排队中", RUNNING: "进行中", SUCCEEDED: "已完成", PARTIAL: "部分完成", FAILED: "失败",
  UNKNOWN: "结果待确认", CANCEL_REQUESTED: "取消中", CANCELLED: "已取消",
};
export const integrityLabels: Record<string, string> = {
  COMPLETE: "完整", WAIVED: "平台承担", MISSING: "用量缺失", CONFLICT: "用量矛盾",
  INCONSISTENT: "用量矛盾", INVALID: "用量无效", PARTIAL: "部分缺失",
};
export function usageQuantity(row: UsageSummary): string {
  if (row.contentType === "TEXT") {
    if (row.usageCalls === 0) return "尚无用量";
    return row.textTokens === null ? "用量待确认" : `${row.textTokens.toLocaleString("zh-CN")} 个计量单位`;
  }
  if (row.contentType === "IMAGE" || row.contentType === "VIDEO" || row.contentType === "TRANSCRIPTION" || row.contentType === "SPEECH") {
    const units = { IMAGE: "张", VIDEO: "条", TRANSCRIPTION: "次转写", SPEECH: "段配音" };
    return `${row.mediaDelivered.toLocaleString("zh-CN")} / ${row.mediaTotal.toLocaleString("zh-CN")} ${units[row.contentType]}`;
  }
  return "—";
}
/** 不把微积分转成浮点数，保留完整整数金额。 */
export function usagePoints(value: string): string {
  const amount = BigInt(value), whole = amount / 1_000_000n;
  const fraction = (amount % 1_000_000n).toString().padStart(6, "0").replace(/0+$/, "");
  return `${whole.toLocaleString("zh-CN")}${fraction ? `.${fraction}` : ""}`;
}
