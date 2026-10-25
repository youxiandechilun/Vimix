import type { ModelRow } from "./types";
export function splitOptions(value: string | null): string[] { return value ? value.split(",").map(item => item.trim()).filter(Boolean) : []; }

export type ReasoningMode = 'provider' | 'manual';
/** 未明确配置思考能力时，不向模型指定思考参数。 */
export function configuredReasoning(mode: ReasoningMode, efforts: string | null): string | null {
  return mode === 'manual' ? splitOptions(efforts).join(',') || null : null;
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
/** 单模型编辑只提交其独立配置，供应商归属、凭据、类型和开发标识不允许改变。 */
export function modelEditInput(draft: ModelRow, initial: ModelRow, reasoningMode: ReasoningMode): ModelRow {
  if (!initial.id || draft.id !== initial.id || draft.connectionId !== initial.connectionId
    || draft.kind !== initial.kind || draft.isDev !== initial.isDev
    || draft.provider !== initial.provider || draft.baseUrl !== initial.baseUrl || draft.apiKeyEnv !== initial.apiKeyEnv) {
    throw new Error('不能在模型编辑中改变所属供应商、类型或开发标识');
  }
  return { ...draft, code: initial.code, displayName: draft.displayName.trim(), modelId: draft.modelId.trim(),
    reasoningEfforts: draft.kind === 'TEXT' ? configuredReasoning(reasoningMode, draft.reasoningEfforts) : null };
}
const providerLabels: Record<string, string> = { deepseek: "深度求索", openai: "OpenAI 服务", anthropic: "Claude 服务", "volcengine-ark": "火山方舟", ark: "火山方舟", dev: "本机模拟", "dev-mock": "本机模拟" };
export function providerLabel(row: ModelRow): string {
  return row.isDev ? "本机开发模拟" : row.connectionId ? row.provider : providerLabels[row.provider] ?? row.provider;
}
