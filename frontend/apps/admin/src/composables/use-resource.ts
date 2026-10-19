import { onScopeDispose, shallowRef, ref } from "vue";

/** 保留刷新前的内容，仅允许最近一次请求提交结果。 */
export function useResource<T>(loader: (signal: AbortSignal) => Promise<T>) {
  const data = shallowRef<T | null>(null);
  const loading = ref(false);
  const error = ref<string | null>(null);
  let controller: AbortController | null = null;
  let version = 0;
  let disposed = false;

  async function reload(): Promise<void> {
    if (disposed) return;
    controller?.abort();
    const current = ++version;
    const request = new AbortController();
    controller = request;
    loading.value = true;
    error.value = null;
    try {
      const result = await loader(request.signal);
      if (current === version && !request.signal.aborted) data.value = result;
    } catch (cause: unknown) {
      if (current === version && !request.signal.aborted) {
        error.value = cause instanceof Error ? cause.message : "加载失败，请稍后重试";
      }
    } finally {
      if (current === version) loading.value = false;
    }
  }

  onScopeDispose(() => {
    disposed = true;
    version++;
    controller?.abort();
  });

  return { data, loading, error, reload };
}
