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
let memoryToken: string | null = null;
let storageUnavailable = false;

export async function initApiBase(): Promise<void> {
  const config = await window.vimixDesktop?.config().catch(() => null);
  if (config?.apiBase) apiBase = config.apiBase;
}

export function apiBaseUrl(): string {
  return apiBase;
}

export function getToken(): string | null {
  if (storageUnavailable) return memoryToken;
  try { memoryToken = localStorage.getItem(TOKEN_KEY); } catch { /* Retain this session if storage becomes unavailable. */ }
  return memoryToken;
}

/** Authenticated binary exports keep tokens out of URLs and download file names. */
export async function downloadBinary(path:string,signal?:AbortSignal):Promise<Blob>{
  const token=getToken();let response:Response;
  try{response=await fetch(apiBase+path,{headers:token?{Authorization:`Bearer ${token}`}:{},signal});}
  catch{throw new ApiError(signal?.aborted?"ABORTED":"NETWORK",signal?.aborted?"导出已取消":"无法连接 Vimix 服务",0,null,"");}
  if(!response.ok){
    let detail:{code?:string;message?:string}={};try{detail=await response.json();}catch{/* HTTP status remains authoritative. */}
    if(response.status===401&&token===getToken())unauthorizedHandler?.();
    throw new ApiError(detail.code||"EXPORT_FAILED",detail.message||`导出失败（HTTP ${response.status}）`,response.status,null,"");
  }
  if(!response.headers.get("content-type")?.toLowerCase().includes("application/zip"))throw new ApiError("BAD_RESPONSE","导出文件格式不正确",response.status,null,"");
  if(Number(response.headers.get("content-length"))>512*1024*1024){await response.body?.cancel();throw new ApiError("EXPORT_TOO_LARGE","该项目较大，请使用最新版桌面客户端流式导出",response.status,null,"");}
  return response.blob();
}

export function setToken(token: string | null): void {
  memoryToken = token;
  try {
    if (token) localStorage.setItem(TOKEN_KEY, token);
    else localStorage.removeItem(TOKEN_KEY);
    storageUnavailable = false;
  } catch { storageUnavailable = true; }
}

export function onUnauthorized(handler: () => void): void {
  unauthorizedHandler = handler;
}

/** 长连接由调用方管理取消和空闲时限；凭据仍使用统一请求头。 */
export async function openEventStream(path: string, signal: AbortSignal): Promise<Response> {
  const token = getToken();
  const headers: Record<string, string> = { Accept: "text/event-stream" };
  if (token) headers.Authorization = `Bearer ${token}`;
  let response: Response;
  try { response = await fetch(apiBase + path, { method: "GET", headers, signal }); }
  catch {
    if (signal.aborted) throw new ApiError("ABORTED", "请求已取消", 0, null, "");
    throw new ApiError("NETWORK", "无法连接 Vimix 服务，请确认本机服务已启动", 0, null, "");
  }
  if (!response.ok) {
    let value: unknown = null;
    try { value = await response.json(); } catch { /* 由稳定HTTP错误代替无效响应。 */ }
    if (signal.aborted) throw new ApiError("ABORTED", "请求已取消", 0, null, "");
    const code = value && typeof value === "object" && "code" in value && typeof value.code === "string" ? value.code
      : response.status === 401 ? "UNAUTHENTICATED" : "HTTP_ERROR";
    const message = value && typeof value === "object" && "message" in value && typeof value.message === "string"
      ? value.message : "对话连接暂时不可用";
    if ((code === "UNAUTHENTICATED" || response.status === 401) && token === getToken()) unauthorizedHandler?.();
    throw new ApiError(code, message, response.status, null, "");
  }
  if (!response.headers.get("content-type")?.toLowerCase().includes("text/event-stream") || !response.body) {
    await response.body?.cancel();
    throw new ApiError("BAD_RESPONSE", "对话连接返回格式不正确", response.status, null, "");
  }
  return response;
}

interface RequestOptions {
  method?: "GET" | "POST" | "PUT" | "PATCH" | "DELETE";
  body?: unknown;
  form?: FormData;
  signal?: AbortSignal;
  timeoutMs?: number;
}

export async function request<T>(path: string, options: RequestOptions = {}): Promise<T> {
  if (options.signal?.aborted) throw new ApiError("ABORTED", "请求已取消", 0, null, "");
  const timeoutMs = options.timeoutMs ?? 60_000;
  if (!Number.isFinite(timeoutMs) || timeoutMs <= 0 || timeoutMs > 2_147_483_647)
    throw new ApiError("BAD_REQUEST", "请求超时配置无效", 0, null, "");
  const controller = new AbortController(), abort = () => controller.abort();
  let timedOut = false;
  const timeout = setTimeout(() => { timedOut = true; controller.abort(); }, timeoutMs);
  options.signal?.addEventListener("abort", abort, { once: true });
  const token = getToken();
  try {
    const headers: Record<string, string> = { Accept: "application/json" };
    if (token) headers.Authorization = "Bearer " + token;
    let body: BodyInit | undefined;
    if (options.form) body = options.form;
    else if (options.body !== undefined) {
      headers["Content-Type"] = "application/json; charset=utf-8";
      try { body = JSON.stringify(options.body); }
      catch { throw new ApiError("BAD_REQUEST", "请求内容无法序列化，请检查输入", 0, null, ""); }
    }
    const response = await fetch(apiBase + path, { method: options.method ?? "GET", headers, body, signal: controller.signal });
    if (controller.signal.aborted) throw new DOMException("Aborted", "AbortError");
    let parsed: ApiEnvelope<T> | null = null;
    try { parsed = await response.json() as ApiEnvelope<T>; }
    catch (cause) { if (controller.signal.aborted) throw cause; }
    // Some transports may finish a buffered body after cancellation; never apply it.
    if (options.signal?.aborted || timedOut) throw new DOMException("Aborted", "AbortError");
    if (token && !path.startsWith("/api/v1/auth/login/") && (response.status === 401 || parsed?.code === "UNAUTHENTICATED") && token === getToken()) unauthorizedHandler?.();
    if (!parsed || typeof parsed.code !== "string")
      throw new ApiError(response.ok ? "BAD_RESPONSE" : response.status === 401 ? "UNAUTHENTICATED" : "HTTP_ERROR",
        response.ok ? "服务返回了无法识别的响应" : "服务暂时不可用（HTTP " + response.status + "）", response.status, null, "");
    if (parsed.code !== "OK")
      throw new ApiError(parsed.code, parsed.message, response.status, parsed.data, parsed.traceId);
    if (!response.ok)
      throw new ApiError("HTTP_ERROR", "服务暂时不可用（HTTP " + response.status + "）", response.status, null, parsed.traceId);
    if (!Object.prototype.hasOwnProperty.call(parsed, "data")) throw new ApiError("BAD_RESPONSE", "服务返回的数据不完整", response.status, null, parsed.traceId);
    return parsed.data;
  } catch (cause) {
    if (options.signal?.aborted) throw new ApiError("ABORTED", "请求已取消", 0, null, "");
    if (timedOut) throw new ApiError("TIMEOUT", "请求超时，请稍后核实原操作状态", 0, null, "");
    if (cause instanceof ApiError) throw cause;
    throw new ApiError("NETWORK", "无法连接 Vimix 服务，请确认本机服务已启动", 0, null, "");
  } finally {
    clearTimeout(timeout);
    options.signal?.removeEventListener("abort", abort);
  }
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
