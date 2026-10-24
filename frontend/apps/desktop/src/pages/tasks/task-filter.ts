import type { TaskListQuery } from "./task-api";

export interface TaskFilters {
  keyword: string;
  type: string;
  status: string;
  creatorId: number | null;
  startDate: string;
  endDate: string;
}

export const emptyTaskFilters = (): TaskFilters => ({ keyword: "", type: "", status: "", creatorId: null, startDate: "", endDate: "" });
const stringValue = (value: unknown): string => typeof value === "string" ? value : "";

export function validDate(value: string): boolean {
  return /^[1-9]\d{3}-\d{2}-\d{2}$/.test(value) && Number.isFinite(Date.parse(value))
    && new Date(value).toISOString().slice(0, 10) === value;
}

export function parseTaskFilters(query: Record<string, unknown>): TaskFilters {
  const creator = Number(query.creatorId);
  const start = stringValue(query.startDate);
  const end = stringValue(query.endDate);
  return { keyword: stringValue(query.keyword), type: stringValue(query.type), status: stringValue(query.status),
    creatorId: Number.isSafeInteger(creator) && creator > 0 ? creator : null,
    startDate: validDate(start) ? start : "", endDate: validDate(end) && end < "9999-12-31" ? end : "" };
}

export function taskFilterRoute(filters: TaskFilters, page: number): Record<string, string | number> {
  const result: Record<string, string | number> = {};
  for (const field of ["keyword", "type", "status", "startDate", "endDate"] as const) {
    if (filters[field]) result[field] = filters[field];
  }
  if (filters.creatorId !== null) result.creatorId = filters.creatorId;
  if (page > 1) result.page = page;
  return result;
}

export function taskFiltersActive(filters: TaskFilters): boolean {
  return Boolean(filters.keyword || filters.type || filters.status || filters.creatorId || filters.startDate || filters.endDate);
}

/** 日期筛选沿用业务的 Asia/Shanghai 日界线，结束日期取下一日零时且不包含。 */
export function taskListQuery(filters: TaskFilters, page: number, pageSize: number): TaskListQuery {
  const boundary = (date: string, nextDay = false) => new Date(Date.parse(date + "T00:00:00+08:00") + (nextDay ? 86_400_000 : 0)).toISOString();
  return { status: filters.status, type: filters.type, keyword: filters.keyword.trim(), creatorId: filters.creatorId, page, pageSize,
    ...(validDate(filters.startDate) ? { createdFrom: boundary(filters.startDate) } : {}),
    ...(validDate(filters.endDate) ? { createdTo: boundary(filters.endDate, true) } : {}) };
}
