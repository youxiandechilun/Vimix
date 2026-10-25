import type { DateFilters } from "../../http/date-filters";

export type ContentType = "TEXT" | "IMAGE" | "VIDEO" | "TRANSCRIPTION" | "SPEECH" | "OTHER";
export type UsageStatus = "RESERVED" | "RUNNING" | "AWAITING_USAGE" | "PARTIALLY_SETTLED" | "RECONCILING" | "SETTLED" | "RELEASED";
export interface UsageFilters extends DateFilters { type: ContentType | ""; keyword: string; status: UsageStatus | ""; page: number; pageSize: number }
export interface UsageSummary {
  id: number; user: { id: number; nickname: string; accountName: string | null };
  contentType: ContentType; purpose: string; modelName: string; modelCode: string; status: UsageStatus;
  usageCalls: number; textTokens: number | null; mediaDelivered: number; mediaTotal: number;
  consumedMicro: string; isDev: boolean; createdAt: string;
}
export interface UsageCall {
  id: number; businessRequestId: string; providerRequestId: string | null; modelCode: string;
  inputTokens: number | null; outputTokens: number | null; cacheReadTokens: number | null; cacheWriteTokens: number | null;
  exactPoints: string | null; integrity: string; createdAt: string;
}
export interface UsageMedia { id: number; modelCode: string; status: string; unitPriceMicro: string }
export interface UsageTask {
  id: number; taskType: string; status: string; errorCode: string | null; errorMessage: string | null;
  createdAt: string; updatedAt: string;
}
export interface UsageDetail {
  summary: UsageSummary;
  billing: { reservedMicro: string; settledTextMicro: string; settledMediaMicro: string; pendingCalls: number; unknownMedia: number };
  calls: UsageCall[]; mediaUnits: UsageMedia[]; tasks: UsageTask[];
}
