import { onActivated } from "vue";

/**
 * 被缓存（KeepAlive）的页面再次显示时静默刷新数据：先展示上次的内容，不出现骨架屏闪烁。
 * 首次挂载由页面自己的 onMounted 加载，这里跳过第一次激活。
 */
export function useReturnRefresh(refresh: () => unknown): void {
  let first = true;
  onActivated(() => {
    if (first) {
      first = false;
      return;
    }
    void Promise.resolve().then(refresh).catch(() => undefined);
  });
}
