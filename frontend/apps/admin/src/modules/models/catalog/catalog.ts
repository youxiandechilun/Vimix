import { array, boolean, integer, record, text } from "../../settings/contracts";
import { parseConnection, parseModels } from "../contracts";
import { blankModel, protocols } from "../types";
import type { ConnectionDraft, ModelConnection, ModelKind, ModelRow, ModelView } from "../types";
import { protocolCapabilityIssue } from '../protocol-capabilities';
import type { ImportPrice } from './import-pricing';

export interface DiscoveredModel { modelId: string; displayName: string }
export interface DiscoveryResult { models: DiscoveredModel[]; truncated: boolean }
export interface DiscoveryInput { baseUrl: string; apiKey: string; connectionId: number | null; protocol: string }
export interface ImportInput { connection: ConnectionDraft | { id: number }; models: ModelRow[]; prices: ImportPrice[]; reason: string; createOnly?: boolean }
export interface ImportResult { connection: ModelConnection; models: ModelView[]; createdCount: number; enabledCount: number; existingCount: number }
export interface ManualModelAccess { baseUrl: string; apiKey: string }

export function parseDiscovery(value: unknown): DiscoveryResult {
  const row = record(value);
  const models = array(row.models, (item) => {
    const model = record(item);
    const modelId = text(model.modelId);
    if (!modelId.trim() || modelId.length > 200) throw new Error("模型 ID 无效");
    return { modelId, displayName: text(model.displayName) };
  });
  if (new Set(models.map(model => model.modelId)).size !== models.length) throw new Error("模型列表包含重复 ID");
  return { models, truncated: boolean(row.truncated) };
}
export function parseImport(value: unknown): ImportResult {
  const row = record(value);
  return { connection: parseConnection(row.connection), models: parseModels(row.models),
    createdCount: integer(row.createdCount, 0), enabledCount: integer(row.enabledCount, 0), existingCount: integer(row.existingCount, 0) };
}

/** 目录只用于名称和 ID，不从名称猜测用途、协议或能力。 */
export function discoveredModelDraft(row: DiscoveredModel, kind: ModelKind): ModelRow {
  return { ...blankModel(kind), modelId: row.modelId, displayName: (row.displayName.trim() || row.modelId).slice(0, 64),
    inputTypes: kind === 'TEXT' || kind === 'SPEECH' ? 'text' : kind === 'TRANSCRIPTION' ? 'audio' : null, maxDurationSeconds: null };
}

export function configurationIssue(model: ModelRow): string | null {
  if (!model.displayName.trim() || model.displayName.trim().length > 64) return '请填写 1—64 个字的模型名称';
  if (!protocols[model.kind]?.filter(value => !value.startsWith('dev-')).includes(model.protocol)) return '请选择与模型类型对应的调用协议';
  const protocolIssue = protocolCapabilityIssue(model);
  if (protocolIssue) return protocolIssue;
  if (model.kind === 'TEXT') {
    if (model.contextWindow === null || !Number.isInteger(model.contextWindow) || model.contextWindow < 512 || model.contextWindow > 10000000) return '请填写 512—10000000 的上下文窗口';
    if (model.maxOutputTokens === null || !Number.isInteger(model.maxOutputTokens) || model.maxOutputTokens < 64 || model.maxOutputTokens > 1000000 || model.maxOutputTokens > model.contextWindow) return '请填写有效的最大输出，且不能超过上下文窗口';
  } else if (model.kind === 'SPEECH') {
    if (model.inputTypes !== 'text') return '口播配音模型仅接收文字';
  } else if (model.kind === 'TRANSCRIPTION') {
    if (model.maxDurationSeconds === null || !Number.isInteger(model.maxDurationSeconds) || model.maxDurationSeconds < 1 || model.maxDurationSeconds > 900) return '请填写 1—900 秒的音频时长上限';
  } else {
    const inputs = model.inputTypes?.split(',').filter(Boolean) ?? [];
    if (!inputs.length || inputs.some(value => !['text', 'image', 'video', 'audio'].includes(value))) return '请选择模型可接收的内容';
    if (model.kind === 'VIDEO' && (model.maxDurationSeconds === null || !Number.isInteger(model.maxDurationSeconds) || model.maxDurationSeconds < 1)) return '请填写视频时长上限';
  }
  return null;
}

/** 每项使用自己的配置，输出快照与表单草稿不共享对象。 */
export function selectedModels(rows: DiscoveredModel[], selected: Set<string>, configurations: ReadonlyMap<string, ModelRow>): ModelRow[] {
  const chosen = rows.filter(row => selected.has(row.modelId));
  if (!chosen.length || chosen.length > 200 || chosen.length !== selected.size) throw new Error("请勾选当前目录中的 1—200 个模型");
  return chosen.map(row => {
    const configuration = configurations.get(row.modelId);
    if (!configuration) throw new Error(`请配置模型 ${row.modelId}`);
    const issue = configurationIssue(configuration);
    if (issue) throw new Error(`${row.modelId}：${issue}`);
    return { ...configuration, id: 0, code: "", modelId: row.modelId, displayName: configuration.displayName.trim(),
      connectionId: null, enabled: configuration.enabled, isDev: false };
  });
}
