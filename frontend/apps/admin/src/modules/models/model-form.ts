import type { ConnectionDraft, ModelRow } from "./types";
import type { DiscoveryInput } from "./catalog/catalog";

export interface ModelCredentials { baseUrl: string; apiKey: string }
export interface ModelDraft extends ModelRow { directBaseUrl: string; directApiKey: string }

export function newModelCode(): string { return `model_${crypto.randomUUID().replaceAll("-", "")}`; }
export function splitOptions(value: string | null): string[] { return value ? value.split(",").map(item => item.trim()).filter(Boolean) : []; }

export type ReasoningMode = 'provider' | 'manual';
/** 未明确配置思考能力时，不向模型指定思考参数。 */
export function configuredReasoning(mode: ReasoningMode, efforts: string | null): string | null {
  return mode === 'manual' ? splitOptions(efforts).join(',') || null : null;
}
export function createModelDraft(initial: ModelRow, credentials?: ModelCredentials): ModelDraft {
  return { ...initial, code: initial.id ? initial.code : newModelCode(),
    directBaseUrl: !initial.id && credentials ? credentials.baseUrl : initial.baseUrl ?? '',
    directApiKey: !initial.id ? credentials?.apiKey ?? '' : '' };
}
/** 与服务端连接地址的比较口径一致，不将旧凭据发送到修改后的地址。 */
export function normalizeServiceUrl(value: string | null): string { return (value ?? '').trim().replace(/\/+$/, ''); }
export function serviceUrlError(value: string): string | null {
  const normalized = normalizeServiceUrl(value);
  try {
    const url = new URL(normalized);
    const loopback = ['localhost', '127.0.0.1', '[::1]', '::1'].includes(url.hostname);
    if (normalized.length > 500 || url.username || url.password || url.search || url.hash
      || !(url.protocol === 'https:' || loopback && url.protocol === 'http:')) {
      return '请填写 HTTPS 服务 URL，本机调试地址可使用 HTTP';
    }
    return null;
  } catch { return '请填写完整的服务 URL'; }
}
export function requiresApiKey(draft: ModelDraft, initial: ModelRow): boolean {
  return !initial.id || normalizeServiceUrl(draft.directBaseUrl) !== normalizeServiceUrl(initial.baseUrl);
}
export function modelDiscoveryInput(draft: ModelDraft, initial: ModelRow, protocol: string): DiscoveryInput {
  const apiKey = draft.directApiKey.trim();
  const connectionId = !apiKey && !requiresApiKey(draft, initial) ? initial.connectionId : null;
  if (!apiKey && !connectionId) throw new Error('请填写 API Key 后获取模型 ID');
  return { baseUrl: normalizeServiceUrl(draft.directBaseUrl), apiKey, connectionId, protocol };
}
/** 修改 URL 或 Key 时为当前模型创建连接，其他共享该连接的模型保持原配置。 */
export function modelSaveInput(draft: ModelDraft, initial: ModelRow, reasoningMode: ReasoningMode): { model: ModelRow; connection?: ConnectionDraft } {
  const { directBaseUrl, directApiKey, ...model } = draft;
  model.displayName = model.displayName.trim();
  model.modelId = model.modelId.trim();
  model.reasoningEfforts = model.kind === 'TEXT' ? configuredReasoning(reasoningMode, model.reasoningEfforts) : null;
  const apiKey = directApiKey.trim();
  if (model.isDev || !requiresApiKey(draft, initial) && !apiKey) return { model };
  const connection = { id: 0, displayName: model.displayName, baseUrl: normalizeServiceUrl(directBaseUrl), apiKey };
  model.connectionId = null;
  model.baseUrl = connection.baseUrl;
  return { model, connection };
}
const providerLabels: Record<string, string> = { deepseek: "深度求索", openai: "OpenAI 服务", anthropic: "Claude 服务", "volcengine-ark": "火山方舟", ark: "火山方舟", dev: "本机模拟", "dev-mock": "本机模拟" };
export function providerLabel(row: ModelRow): string {
  return row.isDev ? "本机开发模拟" : providerLabels[row.provider] ?? row.provider;
}
