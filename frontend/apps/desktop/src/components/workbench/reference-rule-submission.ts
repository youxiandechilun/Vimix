import { newKey } from "@/api/http";

export interface ReferenceRuleSubmission {
  ownerId: number;
  videoId: number;
  analysisId: number;
  seriesName: string;
  modelId: number;
  maxPoints: number;
  key: string;
  taskId: number | null;
}

const pending = new Map<string, ReferenceRuleSubmission>();
const storageKey = (ownerId: number, videoId: number): string => `vimix.reference-rule:${ownerId}:${videoId}`;

/** 原提交按账号和视频冻结；刷新后只核实原请求，不因分析版本或模型变化换键收费。 */
export function referenceRuleSubmission(ownerId: number, videoId: number): ReferenceRuleSubmission | null {
  const key = storageKey(ownerId, videoId);
  if (pending.has(key)) return pending.get(key)!;
  try {
    const saved = JSON.parse(localStorage.getItem(key) ?? "null") as ReferenceRuleSubmission | null;
    if (saved && saved.ownerId === ownerId && saved.videoId === videoId && Number.isSafeInteger(saved.analysisId)
        && saved.analysisId > 0 && Number.isSafeInteger(saved.modelId) && saved.modelId > 0
        && typeof saved.seriesName === "string" && saved.seriesName.length > 0 && saved.seriesName.length <= 64
        && typeof saved.key === "string" && saved.key.length > 0 && saved.key.length <= 64
        && Number.isSafeInteger(saved.maxPoints) && saved.maxPoints >= 1 && saved.maxPoints <= 500
        && (saved.taskId === null || Number.isSafeInteger(saved.taskId) && saved.taskId > 0)) {
      pending.set(key, saved);
      return saved;
    }
  } catch { /* 本机存储不可用时沿用本次运行中的快照。 */ }
  return null;
}

export function saveReferenceRuleSubmission(submission: ReferenceRuleSubmission): void {
  const key = storageKey(submission.ownerId, submission.videoId);
  pending.set(key, submission);
  try { localStorage.setItem(key, JSON.stringify(submission)); } catch { /* 内存中仍保留原键。 */ }
}

export function createReferenceRuleSubmission(ownerId: number, videoId: number, analysisId: number,
  seriesName: string, modelId: number, maxPoints: number): ReferenceRuleSubmission {
  const existing = referenceRuleSubmission(ownerId, videoId);
  if (existing) return existing;
  const submission = { ownerId, videoId, analysisId, seriesName, modelId, maxPoints, key: newKey(), taskId: null };
  saveReferenceRuleSubmission(submission);
  return submission;
}

export function clearReferenceRuleSubmission(submission: ReferenceRuleSubmission): void {
  const key = storageKey(submission.ownerId, submission.videoId);
  if (referenceRuleSubmission(submission.ownerId, submission.videoId)?.key !== submission.key) return;
  pending.delete(key);
  try { localStorage.removeItem(key); } catch { /* 已确认的请求可从内存清理。 */ }
}
