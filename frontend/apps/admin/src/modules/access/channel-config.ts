import type { ChannelInput, ChannelRow, MessageProvider } from "./types";

type StoredValue = string | number | boolean | null | StoredValue[] | { [key: string]: StoredValue };
interface StoredConfig { [key: string]: StoredValue }
export interface ChannelDraft {
  provider: MessageProvider; sender: string; secret: string; host: string; port: number; security: string;
  username: string; fromName: string; url: string; method: string; contentType: string;
  headers: string; body: string; successContains: string;
  /** 后端允许扩展连接参数；仅保留已校验的历史 JSON 值，不把它们暴露为代码编辑器。 */
  originalConfigJson: string; originalHeaders: Record<string, string>; originalHeadersText: string; originalProvider: MessageProvider;
}

function object(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}
function stored(value: unknown): StoredValue {
  if (value === null || typeof value === "string" || typeof value === "boolean") return value;
  if (typeof value === "number" && Number.isFinite(value)) return value;
  if (Array.isArray(value)) return value.map((item: unknown) => stored(item));
  if (object(value)) return Object.fromEntries(Object.entries(value).map(([key, item]) => [key, stored(item)]));
  throw new Error("现有连接配置包含无法保留的数据，请联系服务管理员检查。");
}
function storedConfig(value: Record<string, unknown>): StoredConfig {
  return Object.fromEntries(Object.entries(value).map(([key, item]) => [key, stored(item)]));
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
  let originalHeaders: Record<string, string> = {};
  if (parsed.headers !== undefined && parsed.headers !== null) {
    if (!object(parsed.headers) || !Object.values(parsed.headers).every((value) => typeof value === "string")) {
      throw new Error("现有请求头配置格式异常，无法安全编辑。");
    }
    originalHeaders = Object.fromEntries(Object.entries(parsed.headers).map(([key, value]) => {
      if (typeof value !== "string") throw new Error("现有请求头内容格式异常，无法安全编辑。");
      return [key, value];
    }));
    headers = Object.entries(originalHeaders).map(([key, value]) => `${key}: ${value}`).join("\n");
  }
  if (parsed.port !== undefined && (typeof parsed.port !== "number" || !Number.isInteger(parsed.port) || parsed.port < 1 || parsed.port > 65535)) {
    throw new Error("现有 SMTP 端口配置无效，无法安全编辑。");
  }
  const security = text("security", "SSL");
  const method = text("method", "POST");
  const contentType = text("contentType", "JSON");
  storedConfig(parsed);
  return {
    provider: row.provider, sender: row.sender ?? "", secret: "", host: text("host"),
    port: typeof parsed.port === "number" ? parsed.port : 465, security, username: text("username"),
    fromName: text("fromName", "Vimix"), url: text("url"), method, contentType,
    headers, body: text("body"), successContains: text("successContains"), originalConfigJson: row.configJson || "{}", originalHeaders, originalHeadersText: headers, originalProvider: row.provider,
  };
}

export function parseHeaders(text: string): Record<string, string> {
  const entries: [string, string][] = [];
  const names = new Set<string>();
  for (const line of text.split("\n").filter((value) => value.trim())) {
    const index = line.indexOf(":");
    const name = line.slice(0, index).trim();
    if (index < 1 || !/^[!#$%&'*+.^_`|~\w-]+$/.test(name)) throw new Error("每行请求头需使用“名称: 值”格式。");
    if (names.has(name.toLowerCase())) throw new Error("请求头名称不能重复。");
    names.add(name.toLowerCase());
    entries.push([name, line.slice(index + 1).trim()]);
  }
  return Object.fromEntries(entries);
}

export function channelInput(form: ChannelDraft, reason: string): ChannelInput {
  const parsed: unknown = JSON.parse(form.originalConfigJson);
  if (!object(parsed)) throw new Error("无法读取原有连接设置，请重新打开配置。");
  const original = form.provider === form.originalProvider ? storedConfig(parsed) : {};
  return {
    provider: form.provider, sender: form.sender.trim() || null,
    secret: form.provider === "SMTP" || form.provider === "HTTP_SMS" ? form.secret || null : null, reason,
    config: form.provider === "SMTP"
      ? { ...original, host: form.host.trim(), port: form.port, security: form.security, username: form.username.trim() || null, fromName: form.fromName.trim() || null }
      : form.provider === "HTTP_SMS"
        ? { ...original, url: form.url.trim(), method: form.method, contentType: form.contentType,
          headers: form.headers === form.originalHeadersText ? { ...form.originalHeaders } : parseHeaders(form.headers), body: form.body || null, successContains: form.successContains || null }
        : null,
  };
}
