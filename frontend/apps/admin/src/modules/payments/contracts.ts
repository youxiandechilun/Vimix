import { array, member, nullable, record, text } from "../settings/contracts";
import type { PaymentChannel, PaymentDraft, PayType } from "./types";

export function parsePaymentChannels(value: unknown): PaymentChannel[] {
  return array(value, (item) => {
    const row = record(item);
    return {
      channel: text(row.channel), provider: member(row.provider, ["NONE", "DEV_SANDBOX", "EPAY"]),
      status: member(row.status, ["UNCONFIGURED", "ACTIVE", "DISABLED"]), merchantId: nullable(row.merchantId, text),
      secretEnv: nullable(row.secretEnv, text), configJson: nullable(row.configJson, text),
    };
  });
}

export function paymentDraft(channel: PaymentChannel): PaymentDraft {
  let parsed: unknown;
  try { parsed = channel.configJson ? JSON.parse(channel.configJson) : {}; }
  catch { throw new Error("现有支付配置不是有效 JSON，无法安全编辑，请检查服务端配置。"); }
  const config = record(parsed);
  const string = (name: string): string => {
    const value = config[name];
    if (value === null || value === undefined) return "";
    if (typeof value !== "string") throw new Error(`现有支付配置字段 ${name} 格式异常，无法安全编辑。`);
    return value;
  };
  const types = config.payTypes;
  const choices: PayType[] = types === undefined || types === null ? ["alipay", "wxpay"]
    : array(types, (type) => member(type, ["alipay", "wxpay", "qqpay"]));
  return {
    provider: channel.provider, status: channel.status === "ACTIVE" ? "ACTIVE" : "DISABLED", merchantId: channel.merchantId ?? "", secretEnv: channel.secretEnv ?? "",
    gateway: string("gateway"), payTypes: choices, notifyBaseUrl: string("notifyBaseUrl"), returnUrl: string("returnUrl"),
  };
}
