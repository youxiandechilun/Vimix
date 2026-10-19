import { type WritableComputedRef } from "vue";
import { usePageSize } from "./usePageSize";

/** 博主作品与参考视频共用每页数量偏好，限制与服务端的 100 条上限一致。 */
export function useVideoPageSize(): WritableComputedRef<number> {
  return usePageSize("vimix.videos.pageSize");
}
