import { ApiError, newKey } from "@/api/http";
import type { ReferenceVideo, TaskRow } from "@/types/content";

export interface AnalysisSubmissionItem {
  videoId: number;
  title: string;
  key: string;
  task: TaskRow | null;
  error: unknown;
}

export interface AnalysisSubmission {
  modelId: number;
  maxPoints: number;
  items: AnalysisSubmissionItem[];
}

// 尚未确认接收的提交在本次客户端运行中保留；关闭再打开也复用相同 key。
const pending = new Map<string, AnalysisSubmission>();

const REJECTED_CODES = new Set(["BAD_REQUEST", "UNAUTHENTICATED", "FORBIDDEN", "NOT_FOUND", "CREDIT_INSUFFICIENT",
  "PRICE_NOT_READY", "MODEL_UNAVAILABLE", "CAPABILITY_UNSUPPORTED"]);

/** 仅把确认发生在接收前的业务校验错误视为拒绝；网络或格式异常仍可能已经创建任务。 */
export function isAnalysisSubmissionRejected(error: unknown): boolean {
  return error instanceof ApiError && REJECTED_CODES.has(error.code);
}

export function canReconfigureAnalysisSubmission(submission: AnalysisSubmission): boolean {
  return submission.items.length > 0 && submission.items.every(item => item.task === null && isAnalysisSubmissionRejected(item.error));
}

export function analysisSelectionKey(userId: number, videos: Pick<ReferenceVideo, "id">[]): string {
  return `${userId}:${videos.map(video => video.id).sort((a, b) => a - b).join(",")}`;
}

export function pendingAnalysisSubmission(key: string): AnalysisSubmission | null { return pending.get(key) ?? null; }

/** 改变选择组合不能绕开同一视频尚未确认的请求。 */
export function conflictingAnalysisSubmission(userId: number, videos: Pick<ReferenceVideo, "id">[]): AnalysisSubmission | null {
  const key = analysisSelectionKey(userId, videos);
  const ids = new Set(videos.map(video => video.id));
  for (const [pendingKey, submission] of pending) {
    if (pendingKey !== key && pendingKey.startsWith(`${userId}:`) && !canReconfigureAnalysisSubmission(submission)
      && submission.items.some(item => ids.has(item.videoId))) return submission;
  }
  return null;
}

export function createAnalysisSubmission(key: string, videos: Pick<ReferenceVideo, "id" | "title">[], modelId: number,
  maxPoints: number): AnalysisSubmission {
  const submission = { modelId, maxPoints, items: videos.map(video => ({ videoId: video.id, title: video.title,
    key: newKey(), task: null, error: null })) };
  pending.set(key, submission);
  return submission;
}

export function completeAnalysisSubmission(key: string): void { pending.delete(key); }

export async function submitAnalysis(submission: AnalysisSubmission,
  submit: (videoId: number, key: string, maxPoints: number, modelId: number) => Promise<TaskRow>,
  isCurrent: () => boolean = () => true): Promise<void> {
  for (const item of submission.items) {
    if (!isCurrent()) return;
    if (item.task) continue;
    item.error = null;
    try { item.task = await submit(item.videoId, item.key, submission.maxPoints, submission.modelId); }
    catch (cause) { item.error = cause; }
  }
}
