import type { ModelRow } from './types';

export const protocolLabels: Record<string, string> = {
  'openai-completions': 'OpenAI 兼容 · Chat Completions', 'openai-responses': 'OpenAI 兼容 · Responses',
  'anthropic-messages': 'Anthropic · Messages', 'openai-image': 'OpenAI 兼容 · 图片',
  'ark-image': '火山方舟 · 图片', 'openai-video': 'OpenAI 兼容 · 视频',
  'yuanai-video': 'Grok 视频（YuanAI）', 'ark-video': '火山方舟 · 视频',
  'openai-transcription': 'OpenAI 兼容 · 语音转写', 'openai-speech': 'OpenAI 兼容 · 口播配音', 'dev-image': '本机图片模拟', 'dev-video': '本机视频模拟',
};

/** 只有显式选用上游协议才应用该协议能力；不从模型名推断官方 Grok 协议。 */
export function applyProtocolCapabilities<T extends ModelRow>(model: T): T {
  if (model.protocol === 'openai-speech') return { ...model, inputTypes: 'text', acceptsImages: false, supportsCancel: false, maxDurationSeconds: null };
  return model.protocol === 'yuanai-video'
    ? { ...model, inputTypes: 'text,image', maxDurationSeconds: 6, supportsCancel: false }
    : model;
}

export function protocolCapabilityIssue(model: ModelRow): string | null {
  if (model.protocol === 'openai-speech') return model.kind === 'SPEECH' && model.inputTypes === 'text' && !model.acceptsImages && !model.supportsCancel
    ? null : '口播配音接口接收文字，不支持图片输入或取消已提交生成';
  if (model.protocol !== 'yuanai-video') return null;
  if (model.kind !== 'VIDEO' || model.inputTypes !== 'text,image' || model.maxDurationSeconds !== 6 || model.supportsCancel) {
    return '该视频接口仅支持文字和图片输入，最长 6 秒，不支持取消生成';
  }
  return null;
}
