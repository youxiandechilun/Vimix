import { onActivated, onBeforeUnmount, onDeactivated, watch } from "vue";

/** 可见页面自动刷新同步进度；完成后短暂跟进异步头像、封面，离开或销毁时停止。 */
export function useSyncPolling(pending: () => boolean, refresh: () => Promise<unknown>): void {
  let active = true, inFlight = false;
  let trailingRefreshes = 0;
  let timer: ReturnType<typeof setTimeout> | null = null;
  function stop(): void { if (timer) clearTimeout(timer); timer = null; }
  function schedule(): void {
    stop();
    if (!active || inFlight || (!pending() && trailingRefreshes <= 0)) return;
    timer = setTimeout(async () => {
      if (!active || inFlight) return;
      inFlight = true;
      if (!pending()) trailingRefreshes--;
      try { await refresh(); } catch { /* 暂时失败保留内容，下次重试。 */ }
      finally { inFlight = false; schedule(); }
    }, 2000);
  }
  watch(pending, (syncing) => { if (syncing) trailingRefreshes = 6; schedule(); }, { immediate: true });
  onActivated(() => { active = true; schedule(); });
  onDeactivated(() => { active = false; stop(); });
  onBeforeUnmount(() => { active = false; stop(); });
}
