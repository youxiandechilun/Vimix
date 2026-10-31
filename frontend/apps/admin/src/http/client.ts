import { ApiError, httpError } from "./errors";
import { getToken, setToken } from "./token";

export interface ApiEnvelope<T> {
  code: string;
  message: string;
  data: T;
  traceId: string;
}

export interface RequestOptions<T = unknown> {
  signal?: AbortSignal;
  timeoutMs?: number;
  /** 业务边界提供运行时解析器；未提供时响应数据只能作为 unknown 使用。 */
  parse?: (value: unknown) => T;
}

interface ParsedRequestOptions<T> extends RequestOptions<T> {
  parse: (value: unknown) => T;
}

interface ClientOptions {
  base: string;
  fetch?: typeof fetch;
}

export interface HttpClient {
  get<T>(path: string, options: ParsedRequestOptions<T>): Promise<T>;
  get(path: string, options?: RequestOptions): Promise<unknown>;
  post<T>(path: string, body: unknown, options: ParsedRequestOptions<T>): Promise<T>;
  post(path: string, body?: unknown, options?: RequestOptions): Promise<unknown>;
  put<T>(path: string, body: unknown, options: ParsedRequestOptions<T>): Promise<T>;
  put(path: string, body?: unknown, options?: RequestOptions): Promise<unknown>;
  delete<T>(path: string, body: unknown, options: ParsedRequestOptions<T>): Promise<T>;
  delete(path: string, body?: unknown, options?: RequestOptions): Promise<unknown>;
}

let onUnauthorized: (() => void) | null = null;

export function setUnauthorizedHandler(handler: () => void): void {
  onUnauthorized = handler;
}

function isEnvelope(value: unknown): value is ApiEnvelope<unknown> {
  return typeof value === "object" && value !== null
    && "code" in value && typeof value.code === "string" && value.code.length > 0
    && "message" in value && typeof value.message === "string"
    && "traceId" in value && typeof value.traceId === "string"
    && "data" in value;
}

function expireSession(requestToken: string | null, isLogin: boolean): void {
  // 旧请求的 401 不应清理之后创建的新会话；登录失败也不触发全局跳转。
  if (isLogin || !requestToken || getToken() !== requestToken) return;
  setToken(null);
  onUnauthorized?.();
}

export function createHttpClient(options: ClientOptions): HttpClient {
  async function request(method: string, path: string, body: unknown, settings: RequestOptions): Promise<unknown> {
    const controller = new AbortController();
    const abort = () => controller.abort();
    let timedOut = false;
    const timeoutMs = settings.timeoutMs ?? 20_000;
    if (!Number.isFinite(timeoutMs) || timeoutMs <= 0) throw new ApiError("BAD_REQUEST", "请求超时配置无效");
    const timer = setTimeout(() => { timedOut = true; controller.abort(); }, timeoutMs);
    settings.signal?.addEventListener("abort", abort, { once: true });
    if (settings.signal?.aborted) controller.abort();
    const isLogin = path === "/auth/login";
    const token = isLogin ? null : getToken();
    const headers: Record<string, string> = { Accept: "application/json" };
    if (token) headers.Authorization = `Bearer ${token}`;
    if (body !== undefined) headers["Content-Type"] = "application/json; charset=utf-8";
    try {
      if (controller.signal.aborted) throw new ApiError("CANCELLED", "请求已取消");
      const response = await (options.fetch ?? fetch)(`${options.base.replace(/\/$/, "")}/api/admin${path}`, {
        method, headers, body: body === undefined ? undefined : JSON.stringify(body), signal: controller.signal,
      });
      if (controller.signal.aborted) throw new DOMException("Aborted", "AbortError");
      if (response.status === 401) expireSession(token, isLogin);
      let parsed: unknown;
      try {
        parsed = await response.json();
      } catch (error: unknown) {
        if (controller.signal.aborted) throw error;
        if (!response.ok) throw httpError(response.status);
        throw new ApiError("BAD_RESPONSE", "服务返回的数据格式不正确，请稍后重试");
      }
      if (controller.signal.aborted) throw new DOMException("Aborted", "AbortError");
      if (!isEnvelope(parsed)) {
        if (!response.ok) throw httpError(response.status);
        throw new ApiError("BAD_RESPONSE", "服务返回的数据结构不完整，请稍后重试");
      }
      if (parsed.code !== "OK") {
        if (parsed.code === "UNAUTHENTICATED") expireSession(token, isLogin);
        throw new ApiError(parsed.code, parsed.message.trim() || "操作未完成，请稍后重试", parsed.traceId, response.status);
      }
      if (!response.ok) throw httpError(response.status, parsed.traceId);
      // 只有显式解析器能产生业务类型；未解析数据保留 unknown。
      if (settings.parse) {
        try {
          return settings.parse(parsed.data);
        } catch (error: unknown) {
          if (error instanceof ApiError) throw new ApiError(error.code, error.message, error.traceId || parsed.traceId);
          throw new ApiError("BAD_RESPONSE", "服务返回的业务数据不完整，请稍后重试", parsed.traceId);
        }
      }
      return parsed.data;
    } catch (error: unknown) {
      if (settings.signal?.aborted) throw new ApiError("CANCELLED", "请求已取消");
      if (timedOut) throw new ApiError("TIMEOUT", "请求超时，请检查网络后重试");
      if (error instanceof ApiError) throw error;
      throw new ApiError("NETWORK", "无法连接 Vimix 后端服务，请检查网络后重试");
    } finally {
      clearTimeout(timer);
      settings.signal?.removeEventListener("abort", abort);
    }
  }

  function get<T>(path: string, settings: ParsedRequestOptions<T>): Promise<T>;
  function get(path: string, settings?: RequestOptions): Promise<unknown>;
  function get(path: string, settings: RequestOptions = {}): Promise<unknown> {
    return request("GET", path, undefined, settings);
  }

  function post<T>(path: string, body: unknown, settings: ParsedRequestOptions<T>): Promise<T>;
  function post(path: string, body?: unknown, settings?: RequestOptions): Promise<unknown>;
  function post(path: string, body: unknown = {}, settings: RequestOptions = {}): Promise<unknown> {
    return request("POST", path, body, settings);
  }

  function put<T>(path: string, body: unknown, settings: ParsedRequestOptions<T>): Promise<T>;
  function put(path: string, body?: unknown, settings?: RequestOptions): Promise<unknown>;
  function put(path: string, body: unknown = {}, settings: RequestOptions = {}): Promise<unknown> {
    return request("PUT", path, body, settings);
  }

  function remove<T>(path: string, body: unknown, settings: ParsedRequestOptions<T>): Promise<T>;
  function remove(path: string, body?: unknown, settings?: RequestOptions): Promise<unknown>;
  function remove(path: string, body: unknown = {}, settings: RequestOptions = {}): Promise<unknown> {
    return request("DELETE", path, body, settings);
  }

  return { get, post, put, delete: remove };
}
