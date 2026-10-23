export type ModelKind = "TEXT" | "IMAGE" | "VIDEO" | "TRANSCRIPTION";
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
export const kindLabels: Record<ModelKind, string> = { TEXT: "文字", IMAGE: "图片", VIDEO: "视频", TRANSCRIPTION: "语音转写" };
export const modelPriceUnits: Record<ModelKind, string> = { TEXT: "百万 Token", IMAGE: "张", VIDEO: "条", TRANSCRIPTION: "次成功转写" };
export const unitPriceLabels: Record<Exclude<ModelKind, "TEXT">, string> = {
  IMAGE: "每成功生成一张图片的积分", VIDEO: "每成功生成一条视频的积分", TRANSCRIPTION: "每成功转写一次的积分",
};
export const protocols: Record<ModelKind, string[]> = {
  TEXT: ["openai-completions", "openai-responses", "anthropic-messages"], IMAGE: ["openai-image", "ark-image", "dev-image"], VIDEO: ["openai-video", "ark-video", "dev-video"],
  TRANSCRIPTION: ["openai-transcription"],
};
export function blankModel(kind: ModelKind): ModelRow {
  return {
    id: 0, connectionId: null, code: "", displayName: "", kind, protocol: protocols[kind][0] ?? "", provider: "", baseUrl: "", apiKeyEnv: "", modelId: "",
    acceptsImages: false, reasoningEfforts: null, contextWindow: null,
    maxOutputTokens: null, inputTypes: kind === "TEXT" ? "text" : kind === "TRANSCRIPTION" ? "audio" : "text,image",
    maxDurationSeconds: kind === "VIDEO" ? 10 : kind === "TRANSCRIPTION" ? 600 : null,
    supportsCancel: false, usageMappingVersion: null, enabled: false, isDefault: false, isDev: false, updatedAt: null,
  };
}
