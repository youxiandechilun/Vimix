import { ApiError } from "@/api/http";
import { useUi } from "@/stores/ui";
import type { Shortfall } from "@/types/api";

/** 把 CREDIT_INSUFFICIENT 映射为原操作内的积分不足弹窗；返回 true 表示已处理。 */
export function useShortfall() {
  const ui = useUi();
  return function handle(error: unknown, returnTo: string, retry: (() => void) | null = null): boolean {
    if (!(error instanceof ApiError) || error.code !== "CREDIT_INSUFFICIENT") return false;
    const detail = (error.detail ?? {}) as Partial<Shortfall>;
    ui.shortfall = {
      requiredMicro: String(detail.requiredMicro ?? "0"),
      availableMicro: String(detail.availableMicro ?? "0"),
      shortfallMicro: String(detail.shortfallMicro ?? "0"),
      returnTo,
      retry,
    };
    return true;
  };
}

export const EFFORT_LABELS: Record<string, string> = {
  none: "关闭", minimal: "极低", low: "低", medium: "标准", high: "高", xhigh: "更高", max: "最高",
};
