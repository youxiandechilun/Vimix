import type { ChannelInput, ChannelRow, MessageProvider } from "./types";

export interface ChannelDraft {
  provider: MessageProvider; sender: string; secretEnv: string; host: string; port: number; security: string;
  username: string; fromName: string; url: string; method: string; contentType: string;
  headers: string; body: string; successContains: string;
}

function object(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

export function channelDraft(row: ChannelRow): ChannelDraft {
  let parsed: unknown;
  try { parsed = row.configJson ? JSON.parse(row.configJson) : {}; }
  catch { throw new Error("现有通道配置不是有效 JSON，无法安全编辑，请检查服务端配置。"); }
  if (!object(parsed)) throw new Error("现有通道配置格式异常，无法安全编辑，请检查服务端配置。");
  const text = (key: string, fallback = ""): string => {
    const value = parsed[key];
    if (value === undefined || value === null) return fallback;
    if (typeof value !== "string") throw new Error(`现有通道配置字段 ${key} 格式异常，无法安全编辑。`);
    return value;
  };
  let headers = "";
  if (parsed.headers !== undefined && parsed.headers !== null) {
    if (!object(parsed.headers) || !Object.values(parsed.headers).every((value) => typeof value === "string")) {
      throw new Error("现有请求头配置格式异常，无法安全编辑。");
    }
    headers = Object.entries(parsed.headers).map(([key, value]) => `${key}: ${value}`).join("\n");
  }
  if (parsed.port !== undefined && (typeof parsed.port !== "number" || !Number.isInteger(parsed.port) || parsed.port < 1 || parsed.port > 65535)) {
    throw new Error("现有 SMTP 端口配置无效，无法安全编辑。");
  }
  const security = text("security", "SSL");
  const method = text("method", "POST");
  const contentType = text("contentType", "JSON");
  if (!["SSL", "STARTTLS", "NONE"].includes(security) || !["POST", "GET"].includes(method) || !["JSON", "FORM", "NONE"].includes(contentType)) {
    throw new Error("现有通道的加密或请求方式不在支持范围内，无法安全编辑。");
  }
  return {
    provider: row.provider, sender: row.sender ?? "", secretEnv: row.secretEnv ?? "", host: text("host"),
    port: typeof parsed.port === "number" ? parsed.port : 465, security, username: text("username"),
    fromName: text("fromName", "Vimix"), url: text("url"), method, contentType,
    headers, body: text("body"), successContains: text("successContains"),
  };
}

export function parseHeaders(text: string): Record<string, string> {
  const headers: Record<string, string> = {};
  for (const line of text.split("\n").filter((value) => value.trim())) {
    const index = line.indexOf(":");
    const name = line.slice(0, index).trim();
    if (index < 1 || !/^[!#$%&'*+.^_`|~\w-]+$/.test(name)) throw new Error("每行请求头需使用“名称: 值”格式。");
    headers[name] = line.slice(index + 1).trim();
  }
  return headers;
}

export function channelInput(form: ChannelDraft, reason: string): ChannelInput {
  return {
    provider: form.provider, sender: form.sender.trim() || null, secretEnv: form.secretEnv.trim() || null, reason,
    config: form.provider === "SMTP"
      ? { host: form.host.trim(), port: form.port, security: form.security, username: form.username.trim() || null, fromName: form.fromName.trim() || null }
      : form.provider === "HTTP_SMS"
        ? { url: form.url.trim(), method: form.method, contentType: form.contentType, headers: parseHeaders(form.headers), body: form.body || null, successContains: form.successContains || null }
        : null,
  };
}
