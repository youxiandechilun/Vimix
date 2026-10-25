import { computed, onScopeDispose, ref, shallowRef } from 'vue';
import { errorMessage, getToken, isCancelled } from '@/api';
import type { AdminDialogHandle } from '@/components/admin-dialog';
import type { ModelConnection } from '../types';
import { getProviders } from './api';

type ProviderDialog = { kind: 'select' } | { kind: 'form'; provider: ModelConnection | null }
  | { kind: 'catalog'; provider: ModelConnection };
type CloseDialog = AdminDialogHandle['close'];
type LoadProviders = (signal: AbortSignal) => Promise<ModelConnection[]>;

/** 单一弹窗状态；关闭选择弹窗后才打开配置或模型目录，迟到读取不能恢复已关闭的流程。 */
export function useModelProviderActions(loadProviders: LoadProviders = getProviders) {
  const dialog = shallowRef<ProviderDialog | null>(null);
  const providers = shallowRef<ModelConnection[] | null>(null);
  const selectedId = ref<number | null>(null);
  const selected = computed(() => providers.value?.find(row => row.id === selectedId.value) ?? null);
  const loading = ref(false);
  const error = ref<string | null>(null);
  const closing = ref(false);
  let request: AbortController | null = null;
  let version = 0;
  let disposed = false;
  let workflowToken: string | null = null;

  function cancelRead(): void { version++; request?.abort(); request = null; loading.value = false; }
  function dismiss(): void {
    cancelRead(); dialog.value = null; providers.value = null; selectedId.value = null; error.value = null; closing.value = false;
  }
  function openCreate(): void {
    if (disposed || dialog.value !== null) return;
    workflowToken = getToken();
    dialog.value = { kind: 'form', provider: null };
  }
  async function reload(): Promise<void> {
    if (disposed || dialog.value?.kind !== 'select' || closing.value) return;
    cancelRead();
    const current = version;
    const controller = new AbortController(); request = controller;
    loading.value = true; error.value = null;
    const isCurrent = () => !disposed && current === version && !controller.signal.aborted && workflowToken === getToken();
    try {
      const result = await loadProviders(controller.signal);
      if (!isCurrent()) return;
      providers.value = result;
      if (!result.some(row => row.id === selectedId.value)) selectedId.value = null;
    } catch (cause) {
      if (isCurrent() && !isCancelled(cause)) error.value = errorMessage(cause);
    } finally {
      if (current === version) { loading.value = false; request = null; }
    }
  }
  async function openPicker(): Promise<void> {
    if (disposed || dialog.value !== null) return;
    workflowToken = getToken();
    dialog.value = { kind: 'select' };
    await reload();
  }
  async function leavePicker(next: ProviderDialog | null, close: CloseDialog): Promise<void> {
    if (disposed || closing.value || dialog.value?.kind !== 'select') return;
    cancelRead();
    const current = version;
    closing.value = true;
    try {
      await close(() => {
        if (disposed || current !== version || workflowToken !== getToken()) return;
        dialog.value = next;
        providers.value = null; selectedId.value = null; error.value = null;
      });
    } finally { if (current === version) closing.value = false; }
  }
  async function choose(edit: boolean, close: CloseDialog): Promise<void> {
    const provider = selected.value;
    if (!provider || loading.value || error.value || (!edit && !provider.hasApiKey)) return;
    await leavePicker(edit ? { kind: 'form', provider } : { kind: 'catalog', provider }, close);
  }
  async function createFromPicker(close: CloseDialog): Promise<void> {
    await leavePicker({ kind: 'form', provider: null }, close);
  }
  async function closePicker(close: CloseDialog): Promise<void> { await leavePicker(null, close); }
  function providerSaved(provider: ModelConnection, discover: boolean): boolean {
    if (disposed || dialog.value?.kind !== 'form' || workflowToken !== getToken()) return false;
    dialog.value = discover ? { kind: 'catalog', provider } : null;
    return true;
  }
  onScopeDispose(() => { disposed = true; dismiss(); });
  return { dialog, providers, selectedId, selected, loading, error, closing, openCreate, openPicker, reload,
    choose, createFromPicker, closePicker, providerSaved, dismiss };
}
