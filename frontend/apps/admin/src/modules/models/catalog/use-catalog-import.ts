import { computed, onScopeDispose, ref, watch } from 'vue';
import { errorMessage, isCancelled } from '../../../http/errors';
import type { ModelKind, ModelRow } from '../types';
import { discoveredModelDraft } from './catalog';
import type { DiscoveredModel, DiscoveryInput, DiscoveryResult } from './catalog';

type DiscoverModels = (input: DiscoveryInput, signal: AbortSignal) => Promise<DiscoveryResult>;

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
export function useCatalogImport(kind: ModelKind, discover: DiscoverModels) {
  const access = ref({ baseUrl: '', apiKey: '', protocol: 'openai-completions' });
  const result = ref<DiscoveryResult | null>(null);
  const fetching = ref(false);
  const error = ref('');
  const selected = ref(new Set<string>());
  const configurations = ref(new Map<string, ModelRow>());
  const editingId = ref<string | null>(null);
  const configuration = computed(() => editingId.value ? configurations.value.get(editingId.value) : undefined);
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
    editingId.value = null;
    error.value = '';
  }
  watch(() => [access.value.baseUrl, access.value.apiKey, access.value.protocol], invalidate, { flush: 'sync' });

  async function fetchModels(): Promise<void> {
    if (fetching.value || disposed) return;
    invalidate();
    const controller = new AbortController();
    request = controller;
    const current = revision;
    const input: DiscoveryInput = { baseUrl: access.value.baseUrl.trim(), apiKey: access.value.apiKey.trim(), connectionId: null, protocol: access.value.protocol };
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
    const catalog = new Map(result.value?.models.map(row => [row.modelId, row]));
    selected.value = new Set(rows.filter(row => catalog.has(row.modelId)).map(row => row.modelId));
    for (const id of selected.value) {
      const row = catalog.get(id);
      if (row && !configurations.value.has(id)) configurations.value.set(id, discoveredModelDraft(row, kind));
    }
    if (!editingId.value || !selected.value.has(editingId.value)) editingId.value = selected.value.values().next().value ?? null;
  }
  function configure(id: string): void {
    if (selected.value.has(id)) editingId.value = id;
  }
  function setConfiguration(value: ModelRow): void {
    if (editingId.value && selected.value.has(editingId.value)) configurations.value.set(editingId.value, value);
  }
  function clear(): void {
    invalidate();
    access.value.apiKey = '';
  }
  onScopeDispose(() => { disposed = true; clear(); });
  return { access, result, fetching, error, selected, configurations, editingId, configuration, fetchModels, selectionChanged, configure, setConfiguration, clear };
}
