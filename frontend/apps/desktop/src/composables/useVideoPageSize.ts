import { computed, ref, type Ref, type WritableComputedRef } from "vue";

export const VIDEO_PAGE_SIZES = [20, 40, 60, 100] as const;
const storageKey = "vimix.videos.pageSize";
let preference: Ref<number> | undefined;

/** 博主作品与参考视频共用每页数量偏好，限制与服务端的 100 条上限一致。 */
export function useVideoPageSize(): WritableComputedRef<number> {
  if (!preference) {
    let initial = 20;
    try {
      const saved = Number(localStorage.getItem(storageKey));
      if (VIDEO_PAGE_SIZES.some(size => size === saved)) initial = saved;
    } catch { /* 本机存储不可用时仍可浏览。 */ }
    preference = ref(initial);
  }
  const value = preference;
  return computed({
    get: () => value.value,
    set: (next: number) => {
      if (!VIDEO_PAGE_SIZES.some(size => size === next)) return;
      value.value = next;
      try { localStorage.setItem(storageKey, String(next)); } catch { /* 保存失败不影响当前分页。 */ }
    },
  });
}
