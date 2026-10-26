import { normalizeServiceUrl, serviceUrlError } from '../model-form';
import type { ConnectionDraft, ModelConnection, ModelKind } from '../types';

export interface ProviderCatalogOptions { kind: ModelKind; protocol: string; modelIds: string[] }
export type ModelCatalogProtocol = 'openai-models' | 'anthropic-models';
export const catalogProtocols = [
  { value: 'openai-models', label: 'OpenAI 兼容模型列表' },
  { value: 'anthropic-models', label: 'Anthropic 模型列表' },
] as const;
export function normalizeCatalogProtocol(protocol: string): ModelCatalogProtocol {
  return protocol === 'anthropic-models' || protocol === 'anthropic-messages' ? 'anthropic-models' : 'openai-models';
}
export const providerProtocols = [
  { value: 'openai-completions', label: 'OpenAI 对话接口', kind: 'TEXT' },
  { value: 'openai-responses', label: 'OpenAI Responses', kind: 'TEXT' },
  { value: 'anthropic-messages', label: 'Anthropic 接口', kind: 'TEXT' },
  { value: 'yuanai-video', label: 'Grok 视频（YuanAI）', kind: 'VIDEO' },
  { value: 'openai-image', label: 'OpenAI 图片接口', kind: 'IMAGE' },
  { value: 'openai-video', label: 'OpenAI 视频接口', kind: 'VIDEO' },
  { value: 'openai-transcription', label: 'OpenAI 语音转写', kind: 'TRANSCRIPTION' },
  { value: 'openai-speech', label: 'OpenAI 兼容口播配音', kind: 'SPEECH' },
  { value: 'ark-image', label: '火山方舟图片', kind: 'IMAGE' },
  { value: 'ark-video', label: '火山方舟视频', kind: 'VIDEO' },
] as const;
export const providerPresets = [
  { name: 'OpenAI', baseUrl: 'https://api.openai.com/v1', protocol: 'openai-completions' },
  { name: 'Anthropic', baseUrl: 'https://api.anthropic.com', protocol: 'anthropic-messages' },
  { name: 'DeepSeek', baseUrl: 'https://api.deepseek.com/v1', protocol: 'openai-completions' },
] as const;
export function parseProviderModelIds(value: string): string[] {
  const ids = [...new Set(value.split(/[,，\r\n]+/).map(id => id.trim()).filter(Boolean))];
  if (ids.length > 200) throw new Error('每次最多指定 200 个模型');
  if (ids.some(id => id.length > 200 || /[\u0000-\u001f\u007f]/.test(id))) throw new Error('模型 ID 需为 1—200 个有效字符');
  return ids;
}

export const providerUnconfirmedMessage = '提交结果未确认，请关闭后刷新供应商列表，核对供应商及其模型列表，避免重复保存';
export function providerDraft(initial: ModelConnection | null): ConnectionDraft {
  return { id: initial?.id ?? 0, displayName: initial?.displayName ?? '', baseUrl: initial?.baseUrl ?? '', apiKey: '' };
}
export function providerRequiresKey(draft: ConnectionDraft, initial: ModelConnection | null): boolean {
  return !initial || !initial.hasApiKey || normalizeServiceUrl(draft.baseUrl) !== normalizeServiceUrl(initial.baseUrl);
}
export function providerIssue(draft: ConnectionDraft, initial: ModelConnection | null): string | null {
  if (!draft.displayName.trim() || draft.displayName.trim().length > 64) return '请填写 1—64 个字的供应商名称';
  const urlIssue = serviceUrlError(draft.baseUrl);
  if (urlIssue) return urlIssue;
  const key = draft.apiKey.trim();
  if (!key && providerRequiresKey(draft, initial)) return initial ? '请填写该地址的 API Key' : '请填写 API Key';
  if (key.length > 4096 || /[^\x21-\x7e]/.test(key)) return 'API Key 格式无效';
  return null;
}
export function providerSaveInput(draft: ConnectionDraft): ConnectionDraft {
  return { id: draft.id, displayName: draft.displayName.trim(), baseUrl: normalizeServiceUrl(draft.baseUrl), apiKey: draft.apiKey.trim() };
}
