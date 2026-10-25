export type ModelKind = "TEXT" | "IMAGE" | "VIDEO" | "TRANSCRIPTION" | "SPEECH";
export interface ModelRow {
  connectionId: number | null;
  id: number; code: string; displayName: string; kind: ModelKind; protocol: string; provider: string;
  baseUrl: string | null; apiKeyEnv: string | null; modelId: string; acceptsImages: boolean; reasoningEfforts: string | null;
  contextWindow: number | null; maxOutputTokens: number | null; inputTypes: string | null; maxDurationSeconds: number | null;
  supportsCancel: boolean; usageMappingVersion: string | null; enabled: boolean; isDev: boolean; updatedAt: string | null;
}
export interface ModelConnection {
  id: number; displayName: string; baseUrl: string; hasApiKey: boolean; modelCount: number; updatedAt: string | null;
}
export interface ConnectionDraft { id: number; displayName: string; baseUrl: string; apiKey: string }
export interface PriceRow {
  id: number; versionNo: number; rateUncachedInput: number | null; rateOutput: number | null; rateCacheRead: number | null;
  rateCacheWrite: number | null; unitPriceMicro: string | null; costEvidence: string | null; effectiveAt: string; enabled: boolean;
}
export interface ModelView { model: ModelRow; prices: PriceRow[] }
export interface PriceDraft {
  rateUncachedInput: number; rateOutput: number; rateCacheRead: number; rateCacheWrite: number; unitPrice: number;
}
export type PriceInput = {
  rateUncachedInput: number; rateOutput: number; rateCacheRead: number; rateCacheWrite: number; reason: string;
} | { unitPricePointsDecimal: number; reason: string };
export const kindLabels: Record<ModelKind, string> = { TEXT: "文本", IMAGE: "图片", VIDEO: "视频", TRANSCRIPTION: "语音转文字", SPEECH: "口播配音" };
export const modelPriceUnits: Record<ModelKind, string> = { TEXT: "百万 Token", IMAGE: "张", VIDEO: "条", TRANSCRIPTION: "次成功转写", SPEECH: "段成功配音" };
export const protocols: Record<ModelKind, string[]> = {
  TEXT: ["openai-completions", "openai-responses", "anthropic-messages"], IMAGE: ["openai-image", "ark-image", "dev-image"], VIDEO: ["openai-video", "yuanai-video", "ark-video", "dev-video"],
  TRANSCRIPTION: ["openai-transcription"],
  SPEECH: ["openai-speech"],
};
export function blankModel(kind: ModelKind): ModelRow {
  return {
    id: 0, connectionId: null, code: "", displayName: "", kind, protocol: protocols[kind][0] ?? "", provider: "", baseUrl: "", apiKeyEnv: "", modelId: "",
    acceptsImages: false, reasoningEfforts: null, contextWindow: null,
    maxOutputTokens: null, inputTypes: kind === "TEXT" || kind === "SPEECH" ? "text" : kind === "TRANSCRIPTION" ? "audio" : "text,image",
    maxDurationSeconds: kind === "VIDEO" ? 10 : kind === "TRANSCRIPTION" ? 600 : null,
    supportsCancel: false, usageMappingVersion: null, enabled: false, isDev: false, updatedAt: null,
  };
}
