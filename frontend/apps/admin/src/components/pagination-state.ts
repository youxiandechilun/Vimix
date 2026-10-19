export interface PaginationState {
  totalPages: number;
  currentPage: number;
  hasPrevious: boolean;
  hasNext: boolean;
}

export function paginationState(total: number, pageSize: number, currentPage: number): PaginationState {
  const totalPages = Number.isSafeInteger(total) && total > 0 && Number.isSafeInteger(pageSize) && pageSize > 0
    ? Math.ceil(total / pageSize) : 0;
  const validCurrent = Number.isSafeInteger(currentPage) && currentPage > 0 ? currentPage : 1;
  const page = Math.min(validCurrent, Math.max(1, totalPages));
  return { totalPages, currentPage: page, hasPrevious: totalPages > 0 && validCurrent > 1, hasNext: totalPages > 0 && page < totalPages };
}

export type PageJump = { valid: true; page: number } | { valid: false; message: string };

export function parsePageJump(input: string, totalPages: number): PageJump {
  if (!Number.isSafeInteger(totalPages) || totalPages < 1) return { valid: false, message: "暂无可跳转的页面" };
  if (!/^[1-9]\d*$/.test(input.trim())) return { valid: false, message: "请输入大于 0 的整数页码" };
  const page = Number(input.trim());
  if (!Number.isSafeInteger(page) || page > totalPages) return { valid: false, message: `页码需在 1 至 ${totalPages} 之间` };
  return { valid: true, page };
}
