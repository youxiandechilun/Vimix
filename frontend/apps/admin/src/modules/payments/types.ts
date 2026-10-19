export type PaymentProvider = "NONE" | "DEV_SANDBOX" | "EPAY";
export type PaymentStatus = "UNCONFIGURED" | "ACTIVE" | "DISABLED";
export type PayType = "alipay" | "wxpay" | "qqpay";
export interface PaymentChannel {
  channel: string; provider: PaymentProvider; status: PaymentStatus; merchantId: string | null; secretEnv: string | null; configJson: string | null;
}
export interface PaymentDraft {
  provider: PaymentProvider; status: Exclude<PaymentStatus, "UNCONFIGURED">; merchantId: string; secretEnv: string;
  gateway: string; payTypes: PayType[]; notifyBaseUrl: string; returnUrl: string;
}
interface EpayConfig { gateway: string; payTypes: PayType[]; notifyBaseUrl: string | null; returnUrl: string | null }
export interface PaymentInput {
  provider: PaymentProvider; status: PaymentDraft["status"]; merchantId: string | null; secretEnv: string | null; config: EpayConfig | null; reason: string;
}
export const paymentProviders: Record<PaymentProvider, string> = { NONE: "未配置", DEV_SANDBOX: "本机开发沙箱", EPAY: "易支付" };
export const paymentStatuses: Record<PaymentStatus, string> = { UNCONFIGURED: "未配置", ACTIVE: "启用", DISABLED: "停用" };
export const payTypes: Record<PayType, string> = { alipay: "支付宝", wxpay: "微信支付", qqpay: "QQ 钱包" };
export const channelName = (channel: string): string => channel === "ONLINE" ? "在线支付" : channel;
