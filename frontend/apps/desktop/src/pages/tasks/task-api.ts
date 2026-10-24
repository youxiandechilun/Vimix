import { ApiError, http } from "@/api/http";
import type { IsoTime, PageResult } from "@/types/api";

export interface UserTaskView {
  id: number;
  taskType: string;
  status: string;
  title: string;
  progressText: string;
  progressDone: number | null;
  progressTotal: number | null;
  errorMessage: string | null;
  referenceVideoId: number | null;
  projectId: number | null;
  createdAt: IsoTime;
  updatedAt: IsoTime;
}

export interface TaskListQuery {
  status: string;
  type: string;
  page: number;
  pageSize: number;
}

const integer = (value: unknown): value is number => typeof value === "number" && Number.isSafeInteger(value) && value >= 0;
const nullableInteger = (value: unknown): value is number | null => value === null || integer(value);
const isoTime = (value: unknown): value is string => typeof value === "string" && Number.isFinite(Date.parse(value));

function isTask(value: unknown): value is UserTaskView {
  if (!value || typeof value !== "object") return false;
  return "id" in value && integer(value.id) && "taskType" in value && typeof value.taskType === "string"
    && "status" in value && typeof value.status === "string" && "title" in value && typeof value.title === "string"
    && "progressText" in value && typeof value.progressText === "string"
    && "progressDone" in value && nullableInteger(value.progressDone) && "progressTotal" in value && nullableInteger(value.progressTotal)
    && "errorMessage" in value && (value.errorMessage === null || typeof value.errorMessage === "string")
    && "referenceVideoId" in value && nullableInteger(value.referenceVideoId) && "projectId" in value && nullableInteger(value.projectId)
    && "createdAt" in value && isoTime(value.createdAt) && "updatedAt" in value && isoTime(value.updatedAt);
}

export function parseTaskPage(value: unknown): PageResult<UserTaskView> {
  if (value && typeof value === "object" && "list" in value && Array.isArray(value.list) && value.list.every(isTask)
    && "total" in value && integer(value.total) && "page" in value && integer(value.page) && value.page > 0
    && "pageSize" in value && integer(value.pageSize) && value.pageSize > 0) {
    return { list: value.list, total: value.total, page: value.page, pageSize: value.pageSize };
  }
  throw new ApiError("BAD_RESPONSE", "任务列表返回格式不完整，请稍后刷新", 0, null, "");
}

export const taskApi = {
  async list(query: TaskListQuery, signal?: AbortSignal): Promise<PageResult<UserTaskView>> {
    const params = new URLSearchParams({ page: String(query.page), pageSize: String(query.pageSize) });
    if (query.status) params.set("status", query.status);
    if (query.type) params.set("type", query.type);
    return parseTaskPage(await http.get<unknown>(`/api/v1/tasks?${params}`, signal));
  },
};
