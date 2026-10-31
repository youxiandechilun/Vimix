import { ApiError } from "@/api/http";

/** 只用于安全的查询／同请求键核实；不把权限、余额和参数错误当断线。 */
export function transientRequestFailure(cause: unknown): boolean {
  return cause instanceof ApiError && (["NETWORK", "TIMEOUT", "BAD_RESPONSE"].includes(cause.code)
    || [408, 425, 429].includes(cause.status) || cause.status >= 500);
}

export function recoveryDelay(interval: number, failures: number): number {
  return Math.min(30_000, interval * 2 ** Math.min(4, Math.max(0, failures - 1)));
}
