export const orderStatuses: Record<string, string> = {
  CREATED: "待支付",
  PAYING: "支付中",
  PAID_PENDING_CREDIT: "已支付，待到账",
  CREDITED: "已到账",
  FAILED: "支付失败",
  CLOSED: "已关闭",
  REFUNDING: "退款中",
  REFUNDED: "已退款",
  RECONCILING: "对账中",
};

const paymentChannels: Record<string, string> = {
  ONLINE: "在线支付",
  ALIPAY: "支付宝",
  WECHAT: "微信支付",
  WXPAY: "微信支付",
  DEV_SANDBOX: "开发沙箱",
};

const orderTypes: Record<string, string> = {
  MEMBERSHIP: "会员订阅",
  CREDIT_PACKAGE: "积分充值",
};

export function paymentChannelLabel(channel: string): string { return paymentChannels[channel] ?? "其他支付方式"; }
export function orderTypeLabel(orderType: string): string { return orderTypes[orderType] ?? "其他商品"; }
export function orderStatusLabel(status: string): string { return orderStatuses[status] ?? "未知状态"; }
export function orderStatusType(status: string): "success" | "danger" | "warning" | "info" {
  if (status === "CREDITED") return "success";
  if (status === "FAILED") return "danger";
  if (["PAYING", "PAID_PENDING_CREDIT", "REFUNDING", "RECONCILING"].includes(status)) return "warning";
  return "info";
}
