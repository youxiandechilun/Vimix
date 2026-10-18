import { ElMessage } from "element-plus";

/** 管理后台 HTTP 客户端：管理员令牌、响应解包、错误提示。业务规则与权限以服务端为准。 */
export interface ApiEnvelope<T> {
  code: string;
  message: string;
  data: T;
  traceId: string;
}

export interface PageResult<T> {
  list: T[];
  total: number;
  page: number;
  pageSize: number;
}

export class ApiError extends Error {
  constructor(readonly code: string, message: string, readonly traceId: string) {
    super(message);
  }
}

const TOKEN_KEY = "vimix.admin.token";
const base = import.meta.env.VITE_API_BASE ?? "http://127.0.0.1:18080";
let onUnauthorized: (() => void) | null = null;

export function setUnauthorizedHandler(handler: () => void): void {
  onUnauthorized = handler;
}

export function getToken(): string | null {
  try {
    return sessionStorage.getItem(TOKEN_KEY);
  } catch {
    return null;
  }
}

export function setToken(token: string | null): void {
  try {
    if (token) sessionStorage.setItem(TOKEN_KEY, token);
    else sessionStorage.removeItem(TOKEN_KEY);
  } catch {
    // 存储不可用时本次会话需重新登录
  }
}

async function request<T>(method: string, path: string, body?: unknown): Promise<T> {
  const headers: Record<string, string> = {};
  const token = getToken();
  if (token) headers.Authorization = `Bearer ${token}`;
  if (body !== undefined) headers["Content-Type"] = "application/json; charset=utf-8";
  let response: Response;
  try {
    response = await fetch(base + "/api/admin" + path, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) });
  } catch {
    throw new ApiError("NETWORK", "无法连接 Vimix 后端服务", "");
  }
  let parsed: ApiEnvelope<T> | null = null;
  try {
    parsed = (await response.json()) as ApiEnvelope<T>;
  } catch {
    parsed = null;
  }
  if (!parsed || typeof parsed.code !== "string") throw new ApiError("BAD_RESPONSE", `服务返回了无法识别的响应（HTTP ${response.status}）`, "");
  if (parsed.code !== "OK") {
    if (parsed.code === "UNAUTHENTICATED") onUnauthorized?.();
    throw new ApiError(parsed.code, parsed.message, parsed.traceId);
  }
  return parsed.data;
}

export const api = {
  get: <T>(path: string) => request<T>("GET", path),
  post: <T>(path: string, body: unknown = {}) => request<T>("POST", path, body),
  put: <T>(path: string, body: unknown = {}) => request<T>("PUT", path, body),
};

/** 包装后台操作：失败时统一提示（含 traceId 便于排查），返回是否成功。 */
export async function run<T>(action: () => Promise<T>, success?: string): Promise<T | null> {
  try {
    const result = await action();
    if (success) ElMessage.success(success);
    return result;
  } catch (e) {
    const err = e as ApiError;
    ElMessage.error(err.traceId ? `${err.message}（${err.traceId}）` : err.message ?? "操作失败");
    return null;
  }
}

export function query(params: Record<string, string | number | null | undefined>): string {
  const p = new URLSearchParams();
  Object.entries(params).forEach(([k, v]) => { if (v !== null && v !== undefined && v !== "") p.set(k, String(v)); });
  const s = p.toString();
  return s ? `?${s}` : "";
}

export function points(micro: string | number | null | undefined, digits = 6): string {
  if (micro === null || micro === undefined || micro === "") return "—";
  const v = Number(micro) / 1_000_000;
  return Number.isFinite(v) ? v.toLocaleString("zh-CN", { maximumFractionDigits: digits }) : "—";
}

export function money(minor: number, currency: string): string {
  return `${currency === "CNY" ? "¥" : currency + " "}${(minor / 100).toFixed(2)}`;
}

export function time(iso: string | null | undefined): string {
  if (!iso) return "—";
  return new Date(iso).toLocaleString("zh-CN", { timeZone: "Asia/Shanghai", hour12: false });
}

export function bytes(n: number | null | undefined): string {
  if (n === null || n === undefined) return "—";
  const units = ["B", "KB", "MB", "GB", "TB"];
  let v = n;
  let i = 0;
  while (v >= 1024 && i < units.length - 1) { v /= 1024; i++; }
  return `${v.toFixed(i ? 1 : 0)} ${units[i]}`;
}
