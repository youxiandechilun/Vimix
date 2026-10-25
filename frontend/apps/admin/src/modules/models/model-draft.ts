import type { DiscoveredModel } from './catalog/catalog';
import { configurationIssue } from './catalog/catalog';
import { configuredReasoning } from './model-form';
import type { ReasoningMode } from './model-form';
import { applyProtocolCapabilities } from './protocol-capabilities';
import type { ProviderCatalogOptions } from './providers/provider-form';
import { blankModel, protocols } from './types';
import type { ModelKind, ModelRow } from './types';

/** 尚未保存的能力草稿不携带持久化身份或凭据。 */
export type NewModelDraft = Pick<ModelRow, 'modelId' | 'displayName' | 'kind' | 'protocol' | 'acceptsImages'
  | 'reasoningEfforts' | 'contextWindow' | 'maxOutputTokens' | 'inputTypes' | 'maxDurationSeconds'
  | 'supportsCancel' | 'usageMappingVersion'>;

export function editableModelDraft(model: NewModelDraft): NewModelDraft {
  return { modelId: model.modelId, displayName: model.displayName, kind: model.kind, protocol: model.protocol,
    acceptsImages: model.acceptsImages, reasoningEfforts: model.reasoningEfforts, contextWindow: model.contextWindow,
    maxOutputTokens: model.maxOutputTokens, inputTypes: model.inputTypes, maxDurationSeconds: model.maxDurationSeconds,
    supportsCancel: model.supportsCancel, usageMappingVersion: model.usageMappingVersion };
}

export function newModelDraft(row: DiscoveredModel, options: ProviderCatalogOptions): NewModelDraft {
  const defaults = blankModel(options.kind);
  return editableModelDraft(applyProtocolCapabilities({ ...defaults, modelId: row.modelId,
    displayName: row.displayName === row.modelId ? '' : row.displayName.slice(0, 64),
    protocol: protocols[options.kind].includes(options.protocol) ? options.protocol : defaults.protocol,
    inputTypes: options.kind === 'TEXT' || options.kind === 'SPEECH' ? 'text' : options.kind === 'TRANSCRIPTION' ? 'audio' : null,
    maxDurationSeconds: null }));
}

export function changeDraftKind(draft: NewModelDraft, kind: ModelKind): NewModelDraft {
  return newModelDraft({ modelId: draft.modelId, displayName: draft.displayName }, { kind, protocol: protocols[kind][0] ?? '', modelIds: [] });
}

/** id=0 仅出现在批量导入的写入边界，不进入既有模型的编辑接口。 */
export function modelDraftImportRow(draft: NewModelDraft, reasoningMode: ReasoningMode): ModelRow {
  const row: ModelRow = { ...blankModel(draft.kind), ...editableModelDraft(draft),
    displayName: draft.displayName.trim() || draft.modelId.slice(0, 64),
    reasoningEfforts: draft.kind === 'TEXT' ? configuredReasoning(reasoningMode, draft.reasoningEfforts) : null,
    enabled: false, isDev: false };
  const issue = configurationIssue(row);
  if (issue) throw new Error(issue);
  return row;
}

/** Element Plus 的自定义选项会返回字符串，在表单边界转换成真实整数容量。 */
export function parseModelCapacity(value: number | string | null): number | null {
  if (typeof value === 'number') return Number.isInteger(value) ? value : null;
  if (value === null) return null;
  const match = /^(\d+)\s*([kK])?$/.exec(value.trim());
  if (!match) return null;
  const number = Number(match[1]) * (match[2] ? 1024 : 1);
  return Number.isSafeInteger(number) ? number : null;
}
