import { computed, ref, type Ref, type WritableComputedRef } from "vue";

export const PAGE_SIZES = [10, 20, 50, 100] as const;
const preferences = new Map<string, Ref<number>>();

/** 各类分页独立保存数量偏好，选项与服务端的 100 条上限一致。 */
export function usePageSize(storageKey: string): WritableComputedRef<number> {
  let preference = preferences.get(storageKey);
  if (!preference) {
    let initial = 20;
    try {
      const saved = Number(localStorage.getItem(storageKey));
      if (PAGE_SIZES.some(size => size === saved)) initial = saved;
    } catch { /* 本机存储不可用时仍可浏览。 */ }
    preference = ref(initial);
    preferences.set(storageKey, preference);
  }
  const value = preference;
  return computed({
    get: () => value.value,
    set: (next: number) => {
      if (!PAGE_SIZES.some(size => size === next)) return;
      value.value = next;
      try { localStorage.setItem(storageKey, String(next)); } catch { /* 保存失败不影响当前分页。 */ }
    },
  });
}
