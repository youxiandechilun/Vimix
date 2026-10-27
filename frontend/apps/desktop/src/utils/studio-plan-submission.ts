import { ApiError, newKey } from "@/api/http";
import { workbenchApi } from "@/api/modules";
import type { GenerationStage, Quote, TaskRow, VideoReviewQuote } from "@/types/content";

/** Persist before submitting so an interrupted response can only replay the same request. */
export interface StudioPlanSubmission {
  planId: number;
  key: string;
  stage: GenerationStage;
  totalMicro: string;
  models: { imageModelId?: number; videoModelId?: number; speechModelId?: number; expectedReview?: VideoReviewQuote | null };
}

export function studioSubmissionFromQuote(quote: Quote, planId: number, stage: GenerationStage): StudioPlanSubmission {
  if (quote.planVersionId !== planId || quote.stage !== stage) throw new Error("生成参数已变化，请重试。");
  if (quote.blockers.length) throw new Error(quote.blockers.join("；"));
  if (Number(quote.shortfallMicro) > 0) throw new Error("积分不足，请充值后重试。");
  if (!quote.units.length || !/^\d+$/.test(String(quote.totalMicro)) || !Number.isSafeInteger(Number(quote.totalMicro)))
    throw new Error("生成参数无效，请重试。");
  const image = quote.lines.find(line => line.kind === "IMAGE");
  const video = quote.lines.find(line => line.kind === "VIDEO");
  const speech = quote.lines.find(line => line.kind === "SPEECH");
  return { planId, key: newKey(), stage, totalMicro: String(quote.totalMicro), models: {
    ...(image ? { imageModelId: image.modelId } : {}), ...(video ? { videoModelId: video.modelId } : {}),
    ...(speech ? { speechModelId: speech.modelId } : {}), ...(quote.review ? { expectedReview: quote.review } : {}),
  } };
}

export function readStudioSubmission(value: unknown): StudioPlanSubmission | null {
  if (!value || typeof value !== "object") return null;
  const saved = value as Partial<StudioPlanSubmission>;
  if (!Number.isSafeInteger(saved.planId) || Number(saved.planId) <= 0 || typeof saved.key !== "string" || !/^[\w-]{1,80}$/.test(saved.key)
    || !["IMAGES", "DIRECT_VIDEO", "SMART", "AUTO", "CONTINUOUS"].includes(String(saved.stage))
    || typeof saved.totalMicro !== "string" || !/^\d+$/.test(saved.totalMicro) || !Number.isSafeInteger(Number(saved.totalMicro))
    || !saved.models || typeof saved.models !== "object") return null;
  for (const key of ["imageModelId", "videoModelId", "speechModelId"] as const)
    if (saved.models[key] !== undefined && (!Number.isSafeInteger(saved.models[key]) || saved.models[key]! <= 0)) return null;
  return saved as StudioPlanSubmission;
}

export function submitStudioPlan(submission: StudioPlanSubmission,
  confirm: typeof workbenchApi.confirm = workbenchApi.confirm): Promise<TaskRow> {
  return confirm(submission.planId, submission.key, submission.totalMicro, submission.stage, [], submission.models);
}

export function definiteStudioSubmissionFailure(cause: unknown): boolean {
  return cause instanceof ApiError && cause.status >= 400 && cause.status < 500 && ![408, 425, 429].includes(cause.status);
}
