/** HTTP 边界统一错误；不向用户展示底层网络异常或完整响应。 */
export class ApiError extends Error {
  readonly code: string;
  readonly traceId: string;
  readonly httpStatus?: number;

  constructor(code: string, message: string, traceId = "", httpStatus?: number) {
    super(message);
    this.name = "ApiError";
    this.code = code;
    this.traceId = traceId;
    this.httpStatus = httpStatus;
  }
}

export function isCancelled(error: unknown): boolean {
  return error instanceof ApiError && error.code === "CANCELLED";
}

export function errorMessage(error: unknown): string {
  if (!(error instanceof ApiError)) return "操作未完成，请稍后重试";
  return error.traceId ? `${error.message}（请求标识：${error.traceId}）` : error.message;
}

export function httpError(status: number, traceId = ""): ApiError {
  if (status === 401) return new ApiError("UNAUTHENTICATED", "登录已失效，请重新登录", traceId, status);
  if (status === 403) return new ApiError("FORBIDDEN", "没有权限执行该操作", traceId, status);
  if (status === 404) return new ApiError("NOT_FOUND", "请求的资源不存在，请刷新后重试", traceId, status);
  if (status === 429) return new ApiError("TOO_MANY_REQUESTS", "操作过于频繁，请稍后重试", traceId, status);
  if (status >= 500) return new ApiError("SERVER_ERROR", "服务暂时不可用，请稍后重试", traceId, status);
  return new ApiError("HTTP_ERROR", `请求未完成（HTTP ${status}），请检查输入后重试`, traceId, status);
}
