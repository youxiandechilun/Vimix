const taskStatusLabels: Readonly<Record<string, string>> = {
  QUEUED: "排队中", RUNNING: "进行中", PARTIAL: "部分完成", SUCCEEDED: "已完成",
  FAILED: "失败", UNKNOWN: "结果待确认", CANCEL_REQUESTED: "取消中", CANCELLED: "已取消",
};
const taskTypeLabels: Readonly<Record<string, string>> = {
  CHAT: "对话", ANALYSIS: "视频分析", DISTILL: "规则提炼", GENERATE: "生成",
  REDO: "单镜重做", REDO_SHOT: "单镜重做", COMPOSE: "合成", SYNC: "同步", SPEECH: "口播配音",
};
const modelKindLabels: Readonly<Record<string, string>> = { TEXT: "文本", IMAGE: "图片", VIDEO: "视频", TRANSCRIPTION: "语音转写", SPEECH: "口播配音" };
const orderStatusLabels: Readonly<Record<string, string>> = {
  CREATED: "已创建", PAYING: "支付中", PAID_PENDING_CREDIT: "已付待到账", CREDITED: "已到账",
  FAILED: "支付失败", CLOSED: "已关闭", REFUNDING: "退款中", REFUNDED: "已退款", RECONCILING: "对账中",
};

export function taskStatusLabel(code: string): string { return taskStatusLabels[code] ?? "其他"; }
export function taskTypeLabel(code: string): string { return taskTypeLabels[code] ?? "其他"; }
export function modelKindLabel(code: string): string { return modelKindLabels[code] ?? "其他"; }
export function orderStatusLabel(code: string): string { return orderStatusLabels[code] ?? "其他"; }
