import type { ModelRow } from './types';

/** 与后端保持一致：只接受明确的本机 HTTP 地址，不让 URL 归一化扩大免费范围。 */
export function isLocalSpeechUrl(value: string | null | undefined): boolean {
  if (!value || /[\s\\<>"{}|^]|%(?![\da-fA-F]{2})/.test(value)) return false;
  const match = /^http:\/\/(localhost|127\.0\.0\.1|\[::1\])(?::([0-9]*))?(?:\/[^?#]*)?$/.exec(value);
  if (!match) return false;
  return !match[2] || (Number(match[2]) > 0 && Number(match[2]) <= 65535);
}

/** 已保存模型的 baseUrl 来自服务端绑定的供应商；导入草稿应显式传入实际供应商地址。 */
export function allowsFreeLocalSpeech(model: ModelRow, providerBaseUrl = model.baseUrl): boolean {
  return model.kind === 'SPEECH' && model.protocol === 'openai-speech' && !model.isDev
    && isLocalSpeechUrl(providerBaseUrl);
}

export function unitPriceIssue(model: ModelRow, value: number | null | undefined, providerBaseUrl = model.baseUrl): string | null {
  if (value !== null && value !== undefined && Number.isFinite(value)
    && (value >= 0.000001 || (value === 0 && allowsFreeLocalSpeech(model, providerBaseUrl)))) return null;
  return allowsFreeLocalSpeech(model, providerBaseUrl)
    ? '本机配音可为 0 积分；收费时每成功单位积分至少为 0.000001'
    : '每成功单位积分至少为 0.000001';
}
