import { onScopeDispose, ref, shallowRef, watch } from 'vue';
import { ElMessage } from 'element-plus';
import { ApiError, errorMessage, getToken, isCancelled } from '@/api';
import { useResource } from '@/composables/use-resource';
import { deleteModel, getModels, setModelEnabled } from '../api';
import type { ImportResult } from '../catalog/catalog';
import type { LocalModel } from '../local/api';
import type { ModelConnection, ModelKind, ModelRow, ModelView } from '../types';
import { deleteProvider, getProviders } from './api';
import { initialProviderModelsState, providerModels, retainProviderSelection } from './provider-model-list';
import type { ProviderSnapshot } from './provider-model-list';
import type { ProviderCatalogOptions } from './provider-form';

type Dialog = { kind: 'models'; provider: ModelConnection }
  | { kind: 'provider'; provider: ModelConnection | null }
  | { kind: 'catalog'; provider: ModelConnection; modelKind: ModelKind; options: ProviderCatalogOptions }
  | { kind: 'edit'; model: ModelRow }
  | { kind: 'price' | 'deleteModel'; model: ModelView }
  | { kind: 'deleteProvider'; provider: ModelConnection }
  | { kind: 'local'; model: LocalModel };

export function useProviderModelWorkflow(pageKind: () => ModelKind | '', sessionToken: () => string | null) {
  const resource = useResource<ProviderSnapshot>(async signal => {
    const token = getToken();
    const [providers, models] = await Promise.all([getProviders(signal), getModels(signal)]);
    if (token !== getToken()) throw new ApiError('CANCELLED', '账号已切换');
    return { providers, models };
  });
  const dialog = shallowRef<Dialog | null>(null);
  const listState = ref(initialProviderModelsState(pageKind()));
  const pending = ref<string | null>(null);
  let providerId: number | null = null;
  let version = 0;
  let disposed = false;
  let read: AbortController | null = null;
  watch(resource.data, snapshot => {
    if (!snapshot || providerId === null) return;
    const models = providerModels(snapshot.models, providerId);
    const selectedIds = retainProviderSelection(models, listState.value.selectedIds);
    if (selectedIds.length !== listState.value.selectedIds.length) listState.value = { ...listState.value, selectedIds };
    if (dialog.value?.kind === 'models') {
      const provider = snapshot.providers.find(row => row.id === providerId);
      dialog.value = provider ? { kind: 'models', provider } : null;
    }
  });
  function reset(): void {
    version++; read?.abort(); read = null;
    dialog.value = null; pending.value = null; providerId = null;
    listState.value = initialProviderModelsState(pageKind());
  }
  watch(pageKind, reset, { flush: 'sync' });
  watch(sessionToken, () => { reset(); resource.data.value = null; if (sessionToken()) void resource.reload(); }, { flush: 'sync' });
  onScopeDispose(() => { disposed = true; reset(); });
  function currentGuard(): () => boolean {
    const started = version; const token = getToken();
    return () => !disposed && started === version && token === getToken();
  }
  function currentProvider(): ModelConnection | null {
    return resource.data.value?.providers.find(row => row.id === providerId) ?? null;
  }
  function returnModels(): void {
    const provider = currentProvider();
    dialog.value = provider ? { kind: 'models', provider } : null;
  }
  function openModels(provider: ModelConnection): void {
    if (pending.value || dialog.value) return;
    providerId = provider.id;
    listState.value = initialProviderModelsState(pageKind());
    dialog.value = { kind: 'models', provider };
  }
  function openProvider(provider: ModelConnection | null = null): void {
    if (!pending.value && !dialog.value) dialog.value = { kind: 'provider', provider };
  }
  function openLocal(model: LocalModel): void {
    if (!pending.value && !dialog.value) dialog.value = { kind: 'local', model };
  }
  function openCatalog(): void {
    const provider = currentProvider();
    if (provider && !pending.value) dialog.value = { kind: 'catalog', provider, modelKind: 'TEXT', options: { kind: 'TEXT', protocol: 'openai-completions', modelIds: [] } };
  }
  async function finishChild(): Promise<void> {
    returnModels();
    await resource.reload();
  }
  async function providerSaved(provider: ModelConnection, discover: boolean,
    options: ProviderCatalogOptions = { kind: 'TEXT', protocol: 'openai-completions', modelIds: [] }): Promise<void> {
    if (dialog.value?.kind !== 'provider') return;
    const snapshot = resource.data.value;
    if (snapshot) resource.data.value = { ...snapshot, providers: snapshot.providers.some(row => row.id === provider.id)
      ? snapshot.providers.map(row => row.id === provider.id ? provider : row) : [...snapshot.providers, provider] };
    if (discover) {
      providerId = provider.id;
      listState.value = initialProviderModelsState(pageKind());
      dialog.value = { kind: 'catalog', provider, modelKind: options.kind, options };
    } else dialog.value = null;
    await resource.reload();
  }
  async function catalogSaved(result: ImportResult): Promise<void> {
    if (dialog.value?.kind !== 'catalog' || dialog.value.provider.id !== result.connection.id) return;
    await finishChild();
  }
  async function openModel(id: number, action: 'edit' | 'price' | 'deleteModel'): Promise<void> {
    if (pending.value || providerId === null) return;
    dialog.value = null;
    pending.value = `${action}:${id}`;
    const isCurrent = currentGuard();
    read?.abort(); read = new AbortController();
    try {
      const models = await getModels(read.signal);
      if (!isCurrent()) return;
      if (resource.data.value) resource.data.value = { ...resource.data.value, models };
      const selected = models.find(row => row.model.id === id && row.model.connectionId === providerId);
      if (!selected) { ElMessage.warning('该供应商下的模型已不存在，请刷新后重试'); returnModels(); return; }
      dialog.value = action === 'edit' ? { kind: 'edit', model: { ...selected.model } }
        : { kind: action, model: selected };
    } catch (cause: unknown) {
      if (isCurrent() && !isCancelled(cause)) { ElMessage.error(errorMessage(cause)); returnModels(); }
    } finally { if (isCurrent()) { pending.value = null; read = null; } }
  }
  async function modelSaved(next: ModelView): Promise<void> {
    const active = dialog.value;
    if ((active?.kind !== 'edit' && active?.kind !== 'price') || next.model.connectionId !== providerId) return;
    const id = active.kind === 'edit' ? active.model.id : active.model.model.id;
    if (id !== next.model.id) return;
    const snapshot = resource.data.value;
    if (snapshot) resource.data.value = { ...snapshot, models: snapshot.models.map(row => row.model.id === id ? next : row) };
    await finishChild();
  }
  async function changeModels(ids: number[], enabled: boolean): Promise<void> {
    if (pending.value || dialog.value?.kind !== 'models' || providerId === null) return;
    const models = providerModels(resource.data.value?.models ?? [], providerId);
    const selected = retainProviderSelection(models, ids).map(id => models.find(row => row.model.id === id))
      .filter((row): row is ModelView => row !== undefined && row.model.enabled !== enabled);
    if (!selected.length) return;
    pending.value = 'status';
    const isCurrent = currentGuard();
    const failures: string[] = []; let completed = 0;
    try {
      for (const row of selected) {
        if (!isCurrent()) return;
        try {
          const next = await setModelEnabled(row.model.id, enabled, `管理后台${enabled ? '启用' : '停用'}模型`);
          if (!isCurrent()) return;
          completed++;
          const snapshot = resource.data.value;
          if (snapshot) resource.data.value = { ...snapshot, models: snapshot.models.map(item => item.model.id === next.model.id ? next : item) };
        } catch (cause: unknown) { if (isCurrent()) failures.push(`${row.model.displayName}：${errorMessage(cause)}`); }
      }
      if (!isCurrent()) return;
      if (failures.length) ElMessage.error({ message: `已更新 ${completed} 个，失败 ${failures.length} 个。${failures.join('；')}`, duration: 8000 });
      else ElMessage.success(`已${enabled ? '启用' : '停用'} ${completed} 个模型`);
      await resource.reload();
    } finally { if (isCurrent()) pending.value = null; }
  }
  function requestDeleteProvider(provider: ModelConnection): void {
    if (pending.value || dialog.value || provider.modelCount > 0
      || providerModels(resource.data.value?.models ?? [], provider.id).length) return;
    dialog.value = { kind: 'deleteProvider', provider };
  }
  async function removeProvider(reason: string): Promise<void> {
    if (dialog.value?.kind !== 'deleteProvider') throw new ApiError('CANCELLED', '操作已关闭');
    await deleteProvider(dialog.value.provider.id, reason);
  }
  async function removeModel(reason: string): Promise<void> {
    if (dialog.value?.kind !== 'deleteModel' || dialog.value.model.model.connectionId !== providerId)
      throw new ApiError('CANCELLED', '操作已关闭');
    await deleteModel(dialog.value.model.model.id, reason);
  }
  async function providerDeleted(): Promise<void> { dialog.value = null; await resource.reload(); }
  return { ...resource, dialog, listState, pending, openModels, openProvider, openLocal, openCatalog, finishChild,
    providerSaved, catalogSaved, openModel, modelSaved, changeModels, requestDeleteProvider,
    removeProvider, removeModel, providerDeleted, reset };
}
