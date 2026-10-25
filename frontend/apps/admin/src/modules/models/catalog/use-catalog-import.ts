import { computed, onScopeDispose, ref, watch } from 'vue';
import { ApiError, errorMessage, isCancelled } from '../../../http/errors';
import { protocols } from '../types';
import type { ModelConnection, ModelKind, ModelRow, ModelView } from '../types';
import { applyProtocolCapabilities } from '../protocol-capabilities';
import { normalizeServiceUrl } from '../model-form';
import { discoveredModelDraft } from './catalog';
import type { DiscoveredModel, DiscoveryInput, DiscoveryResult } from './catalog';
import { blankImportPrice, retainedImportPrice } from './import-pricing';
import type { ImportPriceDraft } from './import-pricing';

type DiscoverModels = (input: DiscoveryInput, signal: AbortSignal) => Promise<DiscoveryResult>;

export const importUnconfirmedMessage = '提交结果未确认，请关闭并刷新模型列表核对，避免重复保存';

/** 未确认的写请求不能凭相同草稿重发；只有明确的 4xx 拒绝允许修改后再次提交。 */
export function createCatalogSubmissionGuard() {
  const unconfirmed = ref(false);
  function recordFailure(cause: unknown): void {
    const rejected = cause instanceof ApiError && cause.httpStatus !== undefined
      && cause.httpStatus >= 400 && cause.httpStatus < 500
      && !['NETWORK', 'TIMEOUT', 'BAD_RESPONSE', 'CANCELLED'].includes(cause.code);
    if (!rejected) unconfirmed.value = true;
  }
  return { unconfirmed, recordFailure, canEdit: () => !unconfirmed.value };
}

/** 表单异步校验也属于一次操作；关闭或输入变更后不能继续发出请求。 */
export function createCatalogValidationGuard() {
  let active = true;
  let validating = false;
  let revision = 0;
  async function validate(check: () => Promise<boolean>): Promise<boolean> {
    if (!active || validating) return false;
    validating = true;
    const current = revision;
    try { return await check() && active && current === revision; }
    finally { validating = false; }
  }
  function invalidate(): void { revision++; }
  function close(): void { active = false; invalidate(); }
  return { validate, invalidate, close, isActive: () => active };
}

/** 发现结果与当前 URL、Key、目录协议绑定，过期响应不能恢复旧目录。 */
export function useCatalogImport(kind: ModelKind, discover: DiscoverModels, canEdit: () => boolean = () => true, provider?: ModelConnection,
  existingModels: () => readonly ModelView[] = () => [], initialProtocol?: string) {
  const access = ref({ baseUrl: provider?.baseUrl ?? '', apiKey: '', protocol: initialProtocol ?? 'openai-completions' });
  const result = ref<DiscoveryResult | null>(null);
  const fetching = ref(false);
  const error = ref('');
  const selected = ref(new Set<string>());
  const configurations = ref(new Map<string, ModelRow>());
  const prices = ref(new Map<string, ImportPriceDraft>());
  const editingId = ref<string | null>(null);
  const configuration = computed(() => editingId.value ? configurations.value.get(editingId.value) : undefined);
  const price = computed(() => editingId.value ? prices.value.get(editingId.value) : undefined);
  const storedModels = computed(() => provider ? existingModels().filter(row => row.model.connectionId === provider.id) : []);
  const ambiguousIds = computed(() => {
    const seen = new Set<string>();
    const repeated = new Set<string>();
    for (const row of storedModels.value) { if (seen.has(row.model.modelId)) repeated.add(row.model.modelId); else seen.add(row.model.modelId); }
    return repeated;
  });
  let request: AbortController | null = null;
  let revision = 0;
  let disposed = false;

  function invalidate(): void {
    revision++;
    request?.abort();
    request = null;
    fetching.value = false;
    result.value = null;
    selected.value = new Set();
    configurations.value = new Map();
    prices.value = new Map();
    editingId.value = null;
    error.value = '';
  }
  watch(() => [access.value.baseUrl, access.value.apiKey, access.value.protocol], invalidate, { flush: 'sync' });

  async function fetchModels(): Promise<void> {
    if (fetching.value || disposed || !canEdit()) return;
    invalidate();
    const controller = new AbortController();
    request = controller;
    const current = revision;
    const connectionId = provider && normalizeServiceUrl(provider.baseUrl) === normalizeServiceUrl(access.value.baseUrl) ? provider.id : null;
    const input: DiscoveryInput = { baseUrl: access.value.baseUrl.trim(), apiKey: access.value.apiKey.trim(), connectionId, protocol: access.value.protocol };
    fetching.value = true;
    try {
      const next = await discover(input, controller.signal);
      if (!disposed && current === revision) result.value = next;
    } catch (cause: unknown) {
      if (!disposed && current === revision && !isCancelled(cause)) error.value = errorMessage(cause);
    } finally {
      if (current === revision) { fetching.value = false; request = null; }
    }
  }

  function selectionChanged(rows: DiscoveredModel[]): void {
    if (!canEdit()) return;
    const catalog = new Map(result.value?.models.map(row => [row.modelId, row]));
    selected.value = new Set(rows.filter(row => catalog.has(row.modelId) && !ambiguousIds.value.has(row.modelId)).map(row => row.modelId));
    for (const id of selected.value) {
      const row = catalog.get(id);
      const stored = storedModels.value.find(item => item.model.modelId === id);
      if (row && !configurations.value.has(id)) {
        const draft = discoveredModelDraft(row, kind);
        if (protocols[kind].includes(access.value.protocol)) draft.protocol = access.value.protocol;
        configurations.value.set(id, stored ? { ...stored.model } : applyProtocolCapabilities(draft));
      }
      if (row && !prices.value.has(id)) prices.value.set(id, stored ? retainedImportPrice(stored) : blankImportPrice());
    }
    if (!editingId.value || !selected.value.has(editingId.value)) editingId.value = selected.value.values().next().value ?? null;
  }
  function configure(id: string): void {
    if (!canEdit()) return;
    if (selected.value.has(id)) editingId.value = id;
  }
  function setConfiguration(value: ModelRow): void {
    if (!canEdit()) return;
    if (editingId.value && selected.value.has(editingId.value)) {
      if (configurations.value.get(editingId.value)?.id) return;
      if (configurations.value.get(editingId.value)?.kind !== value.kind) prices.value.set(editingId.value, blankImportPrice());
      configurations.value.set(editingId.value, value);
    }
  }
  function setPrice(value: ImportPriceDraft): void {
    if (!canEdit()) return;
    if (editingId.value && selected.value.has(editingId.value)) prices.value.set(editingId.value, value);
  }
  function addManualModel(modelId: string): DiscoveredModel {
    if (!canEdit()) throw new Error(importUnconfirmedMessage);
    const id = modelId.trim();
    if (!id || id.length > 200 || /[\u0000-\u001f\u007f]/.test(id)) throw new Error('请填写 1—200 个字符的有效模型 ID');
    if (ambiguousIds.value.has(id)) throw new Error('此模型 ID 已有多个配置，请到当前模型列表分别编辑');
    const existing = result.value?.models.find(row => row.modelId === id);
    const row = existing ?? { modelId: id, displayName: id };
    if (!existing) result.value = { models: [...(result.value?.models ?? []), row], truncated: result.value?.truncated ?? false };
    selectionChanged((result.value?.models ?? []).filter(item => selected.value.has(item.modelId) || item.modelId === id));
    configure(id);
    return row;
  }
  function clear(): void {
    invalidate();
    access.value.apiKey = '';
  }
  onScopeDispose(() => { disposed = true; clear(); });
  return { access, result, fetching, error, selected, configurations, prices, editingId, configuration, price, ambiguousIds,
    fetchModels, selectionChanged, configure, setConfiguration, setPrice, addManualModel, clear };
}
