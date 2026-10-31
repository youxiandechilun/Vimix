import { onBeforeUnmount, onMounted, type Ref } from "vue";
import type { Router } from "vue-router";

type Loader = () => unknown;
const warmed = new WeakMap<Loader, Promise<void>>();
/** Code loading only: never navigate or invoke a business action. Failed hints may be retried. */
export function warmRouteComponent(loader: Loader): Promise<void> {
  const existing = warmed.get(loader);
  if (existing) return existing;
  const operation = Promise.resolve().then(loader).then(() => undefined, () => { warmed.delete(loader); });
  warmed.set(loader, operation);
  return operation;
}
const initial = [() => import("@/pages/creators/CreatorsPage.vue"), () => import("@/pages/assets/AssetsPage.vue")];

export function useRoutePrefetch(root: Ref<HTMLElement | null>, router: Router): void {
  let disposed = false, warmTimer: ReturnType<typeof setTimeout> | undefined, hoverTimer: ReturnType<typeof setTimeout> | undefined;
  let idle: number | undefined;
  const anchor = (event: Event) => (event.target as Element | null)?.closest?.("a") as HTMLAnchorElement | null;
  function prefetch(link: HTMLAnchorElement): void {
    if (disposed || link.hasAttribute("download") || link.target === "_blank") return;
    const href = link.getAttribute("href");
    if (!href || !/^#?\//.test(href)) return;
    const target = router.resolve(href.startsWith("#") ? href.slice(1) : href);
    if (!target.matched.length || target.matched.some(record => record.path.includes(":pathMatch"))) return;
    for (const record of target.matched) {
      const component = record.components?.default;
      if (typeof component === "function") void warmRouteComponent(component as Loader);
    }
  }
  function intent(event: Event): void {
    const link = anchor(event); if (!link) return;
    clearTimeout(hoverTimer);
    if (event.type === "focusin") prefetch(link);
    else hoverTimer = setTimeout(() => prefetch(link), 120);
  }
  function leave(event: Event): void {
    const link = anchor(event);
    if (link && !link.contains((event as PointerEvent).relatedTarget as Node | null)) clearTimeout(hoverTimer);
  }
  onMounted(() => {
    const warm = () => {
      if (!disposed && document.visibilityState !== "hidden") for (const loader of initial) void warmRouteComponent(loader);
    };
    if (window.requestIdleCallback) idle = window.requestIdleCallback(warm, { timeout: 2500 });
    else warmTimer = setTimeout(warm, 1500);
    root.value?.addEventListener("pointerover", intent);
    root.value?.addEventListener("focusin", intent);
    root.value?.addEventListener("pointerout", leave);
  });
  onBeforeUnmount(() => {
    disposed = true; clearTimeout(warmTimer); clearTimeout(hoverTimer);
    if (idle !== undefined) window.cancelIdleCallback?.(idle);
    root.value?.removeEventListener("pointerover", intent);
    root.value?.removeEventListener("focusin", intent);
    root.value?.removeEventListener("pointerout", leave);
  });
}
