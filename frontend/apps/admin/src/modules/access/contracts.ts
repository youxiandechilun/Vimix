import { array, boolean, instant, integer, member, nullable, record, text } from "../settings/contracts";
import type { AccessConfig, ChannelRow, DevMail, MethodRow, PolicyRow } from "./types";

function parseMethod(value: unknown): MethodRow {
  const row = record(value);
  return { method: member(row.method, ["PASSWORD", "EMAIL", "PHONE"]), enabled: boolean(row.enabled) };
}
function parseChannel(value: unknown): ChannelRow {
  const row = record(value);
  const channel = member(row.channel, ["EMAIL", "SMS"]);
  const provider = member(row.provider, ["NONE", "DEV_MAILBOX", "SMTP", "HTTP_SMS"]);
  if (channel === "EMAIL" && provider === "HTTP_SMS" || channel === "SMS" && provider === "SMTP") throw new Error("消息通道与服务商不匹配");
  return {
    channel, provider, status: member(row.status, ["UNCONFIGURED", "UNVERIFIED", "VERIFIED", "FAILED"]),
    sender: nullable(row.sender, text), secretEnv: nullable(row.secretEnv, text), configJson: nullable(row.configJson, text),
    lastTestAt: nullable(row.lastTestAt, instant), lastTestResult: nullable(row.lastTestResult, text),
  };
}
function parsePolicy(value: unknown): PolicyRow {
  const row = record(value);
  return { codeLength: integer(row.codeLength, 4, 8), ttlSeconds: integer(row.ttlSeconds, 60), resendSeconds: integer(row.resendSeconds, 10), maxAttempts: integer(row.maxAttempts, 1, 10) };
}
export function parseAccessConfig(value: unknown): AccessConfig {
  const row = record(value);
  const methods = array(row.methods, parseMethod);
  const channels = array(row.channels, parseChannel);
  if (new Set(methods.map((method) => method.method)).size !== methods.length || new Set(channels.map((channel) => channel.channel)).size !== channels.length) throw new Error("配置中存在重复项目");
  return { methods, channels, policy: parsePolicy(row.policy) };
}
export function parseDevMailbox(value: unknown): DevMail[] {
  return array(value, (item) => {
    const row = record(item);
    return { id: integer(row.id, 1), channel: member(row.channel, ["EMAIL", "SMS"]), target: text(row.target), content: text(row.content), createdAt: instant(row.createdAt) };
  });
}
