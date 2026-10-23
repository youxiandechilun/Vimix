import type { ModelConnection, ModelRow } from "./types";

export function newModelCode(): string { return `model_${crypto.randomUUID().replaceAll("-", "")}`; }
export function splitOptions(value: string | null): string[] { return value ? value.split(",").map(item => item.trim()).filter(Boolean) : []; }

export type ReasoningMode = 'provider' | 'manual';
/** 未明确配置思考能力时，不向模型指定思考参数。 */
export function configuredReasoning(mode: ReasoningMode, efforts: string | null): string | null {
  return mode === 'manual' ? splitOptions(efforts).join(',') || null : null;
}
/** 切换共享连接时，模型 ID、协议和全部能力保持不变。 */
export function applyConnection(target: ModelRow, source: ModelConnection): void {
  Object.assign(target, { connectionId: source.id, provider: source.displayName, baseUrl: source.baseUrl, apiKeyEnv: null });
}
const providerLabels: Record<string, string> = { deepseek: "深度求索", openai: "OpenAI 服务", anthropic: "Claude 服务", "volcengine-ark": "火山方舟", ark: "火山方舟", dev: "本机模拟", "dev-mock": "本机模拟" };
export function providerLabel(row: ModelRow, connections: ModelConnection[] = []): string {
  return row.isDev ? "本机开发模拟" : connections.find(item => item.id === row.connectionId)?.displayName ?? providerLabels[row.provider] ?? row.provider;
}
export function connectionLabel(row: ModelConnection): string { return `${row.displayName} · ${row.baseUrl}`; }
