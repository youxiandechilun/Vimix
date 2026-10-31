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
  errorCode?: string | null;
  referenceVideoId: number | null;
  analysisId: number | null;
  projectId: number | null;
  creatorId: number | null;
  creatorName: string | null;
  inputTokens: number | null;
  outputTokens: number | null;
  canCancel: boolean;
  hasConversation: boolean;
  createdAt: IsoTime;
  updatedAt: IsoTime;
}

export interface TaskListQuery {
  status: string;
  type: string;
  page: number;
  pageSize: number;
  keyword?: string;
  creatorId?: number | null;
  createdFrom?: string;
  createdTo?: string;
}

export interface TaskActivityStep {
  id: number;
  stepNo: number;
  stepType: string;
  status: string;
  progressText: string;
  errorMessage: string | null;
  startedAt: IsoTime | null;
  finishedAt: IsoTime | null;
}

export interface TaskActivity {
  task: UserTaskView;
  steps: TaskActivityStep[];
  errorCode: string | null;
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
    && (!("errorCode" in value) || value.errorCode === null || typeof value.errorCode === "string")
    && "referenceVideoId" in value && nullableInteger(value.referenceVideoId) && "projectId" in value && nullableInteger(value.projectId)
    && "analysisId" in value && nullableInteger(value.analysisId)
    && "creatorId" in value && nullableInteger(value.creatorId)
    && "creatorName" in value && (value.creatorName === null || typeof value.creatorName === "string")
    && "inputTokens" in value && nullableInteger(value.inputTokens) && "outputTokens" in value && nullableInteger(value.outputTokens)
    && "canCancel" in value && typeof value.canCancel === "boolean"
    && "hasConversation" in value && typeof value.hasConversation === "boolean"
    && "createdAt" in value && isoTime(value.createdAt) && "updatedAt" in value && isoTime(value.updatedAt);
}

function isStep(value: unknown): value is TaskActivityStep {
  if (!value || typeof value !== "object") return false;
  return "id" in value && integer(value.id) && "stepNo" in value && integer(value.stepNo)
    && "stepType" in value && typeof value.stepType === "string" && "status" in value && typeof value.status === "string"
    && "progressText" in value && typeof value.progressText === "string"
    && "errorMessage" in value && (value.errorMessage === null || typeof value.errorMessage === "string")
    && "startedAt" in value && (value.startedAt === null || isoTime(value.startedAt))
    && "finishedAt" in value && (value.finishedAt === null || isoTime(value.finishedAt));
}

export function parseTaskActivity(value: unknown): TaskActivity {
  if (value && typeof value === "object" && "task" in value && isTask(value.task)
    && "steps" in value && Array.isArray(value.steps) && value.steps.every(isStep)
    && "errorCode" in value && (value.errorCode === null || typeof value.errorCode === "string")) {
    return { task: value.task, steps: value.steps, errorCode: value.errorCode };
  }
  throw new ApiError("BAD_RESPONSE", "任务日志返回格式不完整，请稍后刷新", 0, null, "");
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
    if (query.keyword?.trim()) params.set("keyword", query.keyword.trim());
    if (query.creatorId !== null && query.creatorId !== undefined) params.set("creatorId", String(query.creatorId));
    if (query.createdFrom) params.set("createdFrom", query.createdFrom);
    if (query.createdTo) params.set("createdTo", query.createdTo);
    return parseTaskPage(await http.get<unknown>(`/api/v1/tasks?${params}`, signal));
  },
  async activity(id: number, signal?: AbortSignal): Promise<TaskActivity> {
    return parseTaskActivity(await http.get<unknown>(`/api/v1/tasks/${id}/activity`, signal));
  },
  async remove(id: number): Promise<void> {
    const result = await http.del<unknown>(`/api/v1/tasks/${id}`);
    if (result !== null) throw new ApiError("BAD_RESPONSE", "删除任务返回格式不完整，请刷新列表核实", 0, null, "");
  },
};
