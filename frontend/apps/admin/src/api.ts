import { ElMessage } from "element-plus";
import { createHttpClient } from "./http/client";
import { errorMessage, isCancelled } from "./http/errors";

export { setUnauthorizedHandler } from "./http/client";
export type { ApiEnvelope, RequestOptions } from "./http/client";
export { ApiError, errorMessage, isCancelled } from "./http/errors";
export { getToken, setToken } from "./http/token";

export interface PageResult<T> {
  list: T[];
  total: number;
  page: number;
  pageSize: number;
}

/** 超时、取消及认证由 HTTP 客户端处理，业务规则与权限以服务端为准。 */
export const api = createHttpClient({ base: import.meta.env.VITE_API_BASE ?? "http://127.0.0.1:18080" });

/** 包装后台操作：失败时统一提示（含 traceId 便于排查），返回是否成功。 */
export async function run<T>(action: () => Promise<T>, success?: string): Promise<T | null> {
  try {
    const result = await action();
    if (success) ElMessage.success(success);
    return result;
  } catch (error: unknown) {
    if (!isCancelled(error)) ElMessage.error(errorMessage(error));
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
  const date = new Date(iso);
  return Number.isNaN(date.getTime()) ? "—" : date.toLocaleString("zh-CN", { timeZone: "Asia/Shanghai", hour12: false });
}

export function bytes(n: number | null | undefined): string {
  if (n === null || n === undefined) return "—";
  const units = ["B", "KB", "MB", "GB", "TB"];
  let v = n;
  let i = 0;
  while (v >= 1024 && i < units.length - 1) { v /= 1024; i++; }
  return `${v.toFixed(i ? 1 : 0)} ${units[i]}`;
}
