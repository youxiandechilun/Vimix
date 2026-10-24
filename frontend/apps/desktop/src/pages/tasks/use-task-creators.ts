import { computed, onScopeDispose, ref, watch, type Ref } from "vue";
import { creatorApi } from "@/api/modules";
import { errorMessage } from "@/api/http";
import type { Creator } from "@/types/content";

/** 博主筛选只使用当前身份成功加载的数据，拒绝旧账号的迟到结果。 */
export function useTaskCreators(identity: Ref<number | null>) {
  const records = ref<Creator[]>([]);
  const owner = ref<number | null>(null);
  const loading = ref(false);
  const error = ref<string | null>(null);
  let generation = 0;
  let disposed = false;
  const creators = computed(() => owner.value !== null && owner.value === identity.value ? records.value : []);

  async function refresh(): Promise<void> {
    const userId = identity.value;
    const current = ++generation;
    records.value = [];
    owner.value = null;
    error.value = null;
    loading.value = userId !== null;
    if (userId === null || disposed) return;
    try {
      const result = await creatorApi.list();
      if (disposed || current !== generation || identity.value !== userId) return;
      records.value = result;
      owner.value = userId;
    } catch (cause) {
      if (!disposed && current === generation && identity.value === userId) error.value = errorMessage(cause);
    } finally {
      if (!disposed && current === generation) loading.value = false;
    }
  }
  watch(identity, () => { void refresh(); }, { immediate: true, flush: "sync" });
  onScopeDispose(() => { disposed = true; generation++; });
  return { creators, loading, error, refresh };
}
