import { computed, ref, type Ref, type WritableComputedRef } from "vue";

export type CollectionLayout = "cards" | "list" | "compact";
export const COLLECTION_LAYOUTS = [["cards", "宫格", "grid"], ["list", "列表", "list"], ["compact", "紧凑", "rows"]] as const;
const layouts = new Map<string, Ref<CollectionLayout>>();

/** 同一类内容在不同页面共用排列偏好；切换布局不影响筛选、选中项与业务数据。 */
export function useCollectionLayout(key: string): WritableComputedRef<CollectionLayout> {
  let state = layouts.get(key);
  if (!state) {
    let initial: CollectionLayout = "cards";
    try {
      const saved = localStorage.getItem(key);
      if (saved === "list" || saved === "compact") initial = saved;
    } catch { /* 本机偏好不可读取时仍可正常浏览。 */ }
    state = ref(initial);
    layouts.set(key, state);
  }
  const value = state;
  return computed({
    get: () => value.value,
    set: (next: CollectionLayout) => {
      value.value = next;
      try { localStorage.setItem(key, next); } catch { /* 保存失败不影响当前排列。 */ }
    },
  });
}
