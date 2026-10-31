import { ApiError, request } from "./http";

export interface TaskRecoveryState {
  taskId: number;
  state: "RUNNING" | "DELIVERY_PENDING" | "RETRY_ALLOWED" | "VERIFY_REQUIRED" | "COMPLETED" | "FINISHED";
  message: string;
  canRecover: boolean;
  canRetry: boolean;
  billingPending: boolean;
  canStopWaiting?: boolean;
}

function parse(value: unknown, taskId: number): TaskRecoveryState {
  const result = value as Partial<TaskRecoveryState> | null;
  if (!result || result.taskId !== taskId || !["RUNNING", "DELIVERY_PENDING", "RETRY_ALLOWED", "VERIFY_REQUIRED", "COMPLETED", "FINISHED"].includes(String(result.state))
    || typeof result.message !== "string" || typeof result.canRecover !== "boolean" || typeof result.canRetry !== "boolean"
    || typeof result.billingPending !== "boolean" || result.canStopWaiting !== undefined && typeof result.canStopWaiting !== "boolean") throw new ApiError("BAD_RESPONSE", "任务核实响应无效，请稍后再核实原任务", 0, null, "");
  return result as TaskRecoveryState;
}
export const taskRecoveryApi = {
  check: async (id: number, signal: AbortSignal) => parse(await request(`/api/v1/tasks/${id}/recovery`, { signal }), id),
  recover: async (id: number, signal: AbortSignal) => parse(await request(`/api/v1/tasks/${id}/recover`, { method: "POST", body: {}, signal }), id),
  stopWaiting: async (id: number, signal: AbortSignal) => parse(await request(`/api/v1/tasks/${id}/stop-waiting`, { method: "POST", body: {}, signal }), id),
};
