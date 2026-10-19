import { watch } from "vue";
import { paginationState } from "./pagination-state";

interface PaginationInput {
  currentPage: number;
  total: number;
  pageSize: number;
  disabled: boolean;
}

/** 只在已结束加载的状态纠正父页码；初始未知总数不触发额外请求。 */
export function usePaginationCorrection(source: () => PaginationInput, correct: (page: number) => void): void {
  let pendingCorrection: string | null = null;
  watch(() => {
    const input = source();
    return [input.currentPage, input.total, input.pageSize, input.disabled] as const;
  }, ([currentPage, total, pageSize, disabled]) => {
    if (disabled) return;
    const target = paginationState(total, pageSize, currentPage).currentPage;
    if (target === currentPage) {
      pendingCorrection = null;
      return;
    }
    const correction = `${currentPage}:${target}`;
    if (correction === pendingCorrection) return;
    pendingCorrection = correction;
    correct(target);
  }, { flush: "post" });
}
