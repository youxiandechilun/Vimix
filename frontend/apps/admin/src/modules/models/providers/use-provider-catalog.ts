import { computed, onScopeDispose, ref, watch } from 'vue';
import { ApiError, errorMessage, getToken, isCancelled } from '@/api';
import { discoverModels } from '../catalog/api';
import type { DiscoveredModel } from '../catalog/catalog';
import type { ModelConnection, ModelView } from '../types';
import { catalogProtocols, normalizeCatalogProtocol, parseProviderModelIds, providerProtocols } from './provider-form';
import type { ModelCatalogProtocol, ProviderCatalogOptions } from './provider-form';

/** 目录只保留候选的 ID 和名称，保存能力与启用状态由独立模型表单负责。 */
export function useProviderCatalog(provider: () => ModelConnection | null, models: () => readonly ModelView[]) {
  const entries = ref<DiscoveredModel[]>([]);
  const catalogProtocol = ref<ModelCatalogProtocol>('openai-models');
  const catalogLoading = ref(false);
  const catalogError = ref<string | null>(null);
  const catalogTraceId = ref('');
  const catalogTruncated = ref(false);
  const candidates = computed(() => {
    const id = provider()?.id;
    const existing = new Set(models().filter(row => row.model.connectionId === id).map(row => row.model.modelId));
    return entries.value.filter(row => !existing.has(row.modelId));
  });
  let request: AbortController | null = null;
  let revision = 0;
  let disposed = false;
  let draftSeed: Pick<ProviderCatalogOptions, 'kind' | 'protocol'> = { kind: 'TEXT', protocol: 'openai-completions' };

  function cancelRead(): void {
    revision++;
    request?.abort(); request = null;
    catalogLoading.value = false;
  }
  watch(catalogProtocol, () => { cancelRead(); catalogError.value = null; catalogTraceId.value = ''; }, { flush: 'sync' });
  function reset(): void {
    cancelRead(); entries.value = []; catalogError.value = null; catalogTraceId.value = ''; catalogTruncated.value = false;
    draftSeed = { kind: 'TEXT', protocol: 'openai-completions' };
  }
  function addCandidate(modelId: string): void {
    const ids = parseProviderModelIds(modelId);
    const id = ids[0];
    if (ids.length !== 1 || id === undefined) throw new Error('请填写一个有效的模型 ID');
    if (models().some(row => row.model.connectionId === provider()?.id && row.model.modelId === id))
      throw new Error('该模型已在当前供应商列表中，请直接编辑已保存的配置');
    if (!entries.value.some(row => row.modelId === id)) entries.value = [...entries.value, { modelId: id, displayName: id }];
  }
  function begin(options?: ProviderCatalogOptions): void {
    reset();
    const owned = models().find(row => row.model.connectionId === provider()?.id && !row.model.isDev);
    const protocol = options?.protocol ?? owned?.model.protocol ?? 'openai-completions';
    const generation = providerProtocols.find(row => row.value === protocol);
    if (generation) draftSeed = { kind: options?.kind ?? owned?.model.kind ?? generation.kind, protocol: generation.value };
    catalogProtocol.value = normalizeCatalogProtocol(draftSeed.protocol);
    for (const id of options?.modelIds ?? []) {
      if (!models().some(row => row.model.connectionId === provider()?.id && row.model.modelId === id)) addCandidate(id);
    }
  }
  function removeCandidate(modelId: string): void { entries.value = entries.value.filter(row => row.modelId !== modelId); }
  function draftOptions(): ProviderCatalogOptions {
    return { ...draftSeed, modelIds: [] };
  }
  async function discover(protocol: string = catalogProtocol.value): Promise<boolean> {
    const connection = provider();
    if (!connection || disposed) return false;
    if (!catalogProtocols.some(row => row.value === protocol) && !providerProtocols.some(row => row.value === protocol)) {
      catalogError.value = '请选择模型列表接口'; catalogTraceId.value = ''; return false;
    }
    const directoryProtocol = normalizeCatalogProtocol(protocol);
    catalogProtocol.value = directoryProtocol;
    cancelRead();
    const current = revision; const token = getToken();
    const controller = new AbortController(); request = controller;
    const isCurrent = (): boolean => !disposed && current === revision && !controller.signal.aborted
      && token === getToken() && connection.id === provider()?.id && connection.baseUrl === provider()?.baseUrl;
    catalogLoading.value = true; catalogError.value = null; catalogTraceId.value = '';
    try {
      const result = await discoverModels({ baseUrl: connection.baseUrl, apiKey: '', connectionId: connection.id, protocol: directoryProtocol }, controller.signal);
      if (!isCurrent()) return false;
      const merged = new Map(entries.value.map(row => [row.modelId, row]));
      for (const row of result.models) merged.set(row.modelId, row);
      entries.value = [...merged.values()]; catalogTruncated.value = result.truncated;
      return true;
    } catch (cause: unknown) {
      if (isCurrent() && !isCancelled(cause)) {
        catalogError.value = cause instanceof ApiError ? cause.message : errorMessage(cause);
        catalogTraceId.value = cause instanceof ApiError ? cause.traceId : '';
      }
    } finally { if (current === revision) { catalogLoading.value = false; request = null; } }
    return false;
  }
  onScopeDispose(() => { disposed = true; reset(); });
  return { candidates, catalogProtocol, catalogLoading, catalogError, catalogTraceId, catalogTruncated,
    begin, reset, cancelRead, discover, addCandidate, removeCandidate, draftOptions };
}
