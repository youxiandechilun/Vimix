import { normalizeServiceUrl, serviceUrlError } from '../model-form';
import type { ConnectionDraft, ModelConnection } from '../types';

export const providerUnconfirmedMessage = '提交结果未确认，请关闭后点击模型页的“获取模型”，在供应商选择处核对，避免重复保存';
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
