import type { ApiEnvelope } from "@/types/api";

/** 统一 HTTP 客户端：鉴权头、响应解包、错误映射、超时与取消。页面只调用模块 API。 */
export class ApiError extends Error {
  constructor(
    readonly code: string,
    message: string,
    readonly status: number,
    readonly detail: unknown,
    readonly traceId: string,
  ) {
    super(message);
  }
}

const TOKEN_KEY = "vimix.token";
let apiBase = "http://127.0.0.1:18080";
let unauthorizedHandler: (() => void) | null = null;

export async function initApiBase(): Promise<void> {
  const config = await window.vimixDesktop?.config().catch(() => null);
  if (config?.apiBase) apiBase = config.apiBase;
}

export function apiBaseUrl(): string {
  return apiBase;
}

export function getToken(): string | null {
  try {
    return localStorage.getItem(TOKEN_KEY);
  } catch {
    return null;
  }
}

export function setToken(token: string | null): void {
  try {
    if (token) localStorage.setItem(TOKEN_KEY, token);
    else localStorage.removeItem(TOKEN_KEY);
  } catch {
    // 存储不可用时仅保留本次会话内存中的状态
  }
}

export function onUnauthorized(handler: () => void): void {
  unauthorizedHandler = handler;
}

interface RequestOptions {
  method?: "GET" | "POST" | "PUT" | "DELETE";
  body?: unknown;
  form?: FormData;
  signal?: AbortSignal;
  timeoutMs?: number;
}

export async function request<T>(path: string, options: RequestOptions = {}): Promise<T> {
  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), options.timeoutMs ?? 60_000);
  options.signal?.addEventListener("abort", () => controller.abort());
  const headers: Record<string, string> = {};
  const token = getToken();
  if (token) headers.Authorization = `Bearer ${token}`;
  let body: BodyInit | undefined;
  if (options.form) body = options.form;
  else if (options.body !== undefined) {
    headers["Content-Type"] = "application/json; charset=utf-8";
    body = JSON.stringify(options.body);
  }
  let response: Response;
  try {
    response = await fetch(apiBase + path, { method: options.method ?? "GET", headers, body, signal: controller.signal });
  } catch (error) {
    if (options.signal?.aborted) throw new ApiError("ABORTED", "请求已取消", 0, null, "");
    throw new ApiError("NETWORK", "无法连接 Vimix 服务，请确认本机服务已启动", 0, null, "");
  } finally {
    clearTimeout(timeout);
  }
  let parsed: ApiEnvelope<T> | null = null;
  try {
    parsed = (await response.json()) as ApiEnvelope<T>;
  } catch {
    parsed = null;
  }
  if (!parsed || typeof parsed.code !== "string") {
    throw new ApiError("BAD_RESPONSE", "服务返回了无法识别的响应", response.status, null, "");
  }
  if (parsed.code !== "OK") {
    if (parsed.code === "UNAUTHENTICATED") unauthorizedHandler?.();
    throw new ApiError(parsed.code, parsed.message, response.status, parsed.data, parsed.traceId);
  }
  return parsed.data;
}

export const http = {
  get: <T>(path: string, signal?: AbortSignal) => request<T>(path, { signal }),
  post: <T>(path: string, body?: unknown) => request<T>(path, { method: "POST", body: body ?? {} }),
  put: <T>(path: string, body?: unknown) => request<T>(path, { method: "PUT", body: body ?? {} }),
  del: <T>(path: string) => request<T>(path, { method: "DELETE" }),
  upload: <T>(path: string, form: FormData) => request<T>(path, { method: "POST", form, timeoutMs: 30 * 60_000 }),
};

export function errorMessage(error: unknown): string {
  if (error instanceof ApiError) return error.message;
  if (error instanceof Error) return error.message;
  return "操作失败，请稍后重试";
}

export function newKey(): string {
  return crypto.randomUUID().replaceAll("-", "");
}
