import type { ModelRow } from "./types";

export function newModelCode(): string { return `model_${crypto.randomUUID().replaceAll("-", "")}`; }
export function splitOptions(value: string | null): string[] { return value ? value.split(",").map(item => item.trim()).filter(Boolean) : []; }
/** 只带入连接与能力，不覆盖新模型的身份、名称、销售状态和默认项。 */
export function applyConnection(target: ModelRow, source: ModelRow): void {
  Object.assign(target, { protocol: source.protocol, provider: source.provider, baseUrl: source.baseUrl, apiKeyEnv: source.apiKeyEnv,
    modelId: source.modelId, isDev: source.isDev, usageMappingVersion: source.usageMappingVersion,
    acceptsImages: source.acceptsImages, reasoningEfforts: source.reasoningEfforts, contextWindow: source.contextWindow,
    maxOutputTokens: source.maxOutputTokens, inputTypes: source.inputTypes, maxDurationSeconds: source.maxDurationSeconds,
    supportsCancel: source.supportsCancel });
}
const providerLabels: Record<string, string> = { deepseek: "深度求索", openai: "OpenAI 服务", anthropic: "Claude 服务", "volcengine-ark": "火山方舟", ark: "火山方舟", dev: "本机模拟", "dev-mock": "本机模拟" };
export function providerLabel(row: ModelRow): string { return row.isDev ? "本机开发模拟" : providerLabels[row.provider] ?? "已配置服务"; }
export function connectionLabel(row: ModelRow): string { return `${row.displayName} · ${providerLabel(row)}`; }
