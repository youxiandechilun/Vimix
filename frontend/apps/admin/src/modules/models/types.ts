export type ModelKind = "TEXT" | "IMAGE" | "VIDEO";
export interface ModelRow {
  connectionId: number | null;
  id: number; code: string; displayName: string; kind: ModelKind; protocol: string; provider: string;
  baseUrl: string | null; apiKeyEnv: string | null; modelId: string; acceptsImages: boolean; reasoningEfforts: string | null;
  contextWindow: number | null; maxOutputTokens: number | null; inputTypes: string | null; maxDurationSeconds: number | null;
  supportsCancel: boolean; usageMappingVersion: string | null; enabled: boolean; isDefault: boolean; isDev: boolean; updatedAt: string | null;
}
export interface ModelConnection {
  id: number; displayName: string; baseUrl: string; hasApiKey: boolean; modelCount: number; updatedAt: string | null;
}
export interface ConnectionDraft { id: number; displayName: string; baseUrl: string; apiKey: string }
export function blankConnection(): ModelConnection { return { id: 0, displayName: "", baseUrl: "", hasApiKey: false, modelCount: 0, updatedAt: null }; }
export interface PriceRow {
  id: number; versionNo: number; rateUncachedInput: number | null; rateOutput: number | null; rateCacheRead: number | null;
  rateCacheWrite: number | null; unitPriceMicro: string | null; costEvidence: string; effectiveAt: string; enabled: boolean;
}
export interface ModelView { model: ModelRow; prices: PriceRow[] }
export interface PriceDraft {
  rateUncachedInput: number; rateOutput: number; rateCacheRead: number; rateCacheWrite: number; unitPrice: number; costEvidence: string;
}
export type PriceInput = {
  rateUncachedInput: number; rateOutput: number; rateCacheRead: number; rateCacheWrite: number; costEvidence: string; reason: string;
} | { unitPricePointsDecimal: number; costEvidence: string; reason: string };
export const kindLabels: Record<ModelKind, string> = { TEXT: "文字", IMAGE: "图片", VIDEO: "视频" };
export const protocols: Record<ModelKind, string[]> = {
  TEXT: ["openai-completions", "openai-responses", "anthropic-messages"], IMAGE: ["openai-image", "ark-image", "dev-image"], VIDEO: ["openai-video", "ark-video", "dev-video"],
};
export function blankModel(kind: ModelKind): ModelRow {
  return {
    id: 0, connectionId: null, code: "", displayName: "", kind, protocol: protocols[kind][0] ?? "", provider: "", baseUrl: "", apiKeyEnv: "", modelId: "",
    acceptsImages: false, reasoningEfforts: null, contextWindow: null,
    maxOutputTokens: null, inputTypes: kind === "TEXT" ? "text" : "text,image", maxDurationSeconds: kind === "VIDEO" ? 10 : null,
    supportsCancel: false, usageMappingVersion: null, enabled: false, isDefault: false, isDev: false, updatedAt: null,
  };
}
