<script setup lang="ts">
withDefaults(defineProps<{ appear?: boolean }>(), { appear: false });
/** 新旧页面交叠过渡；保持离场页的尺寸与位置，让 KeepAlive 内的滚动容器保持稳定。 */
const leaving = new WeakMap<HTMLElement, { wasInert: boolean; ariaHidden: string | null }>();
const scrollPositions = new WeakMap<HTMLElement, { element: HTMLElement; top: number; left: number }[]>();
const properties = ["--route-leave-left", "--route-leave-top", "--route-leave-width", "--route-leave-height"];

function restore(element: Element): void {
  if (!(element instanceof HTMLElement)) return;
  const state = leaving.get(element);
  if (!state) return;
  element.toggleAttribute("inert", state.wasInert);
  if (state.ariaHidden === null) element.removeAttribute("aria-hidden");
  else element.setAttribute("aria-hidden", state.ariaHidden);
  for (const property of properties) element.style.removeProperty(property);
  leaving.delete(element);
}

function pinLeavingPage(element: Element): void {
  if (!(element instanceof HTMLElement)) return;
  restore(element);
  // 离场节点移入 KeepAlive 的隐藏容器后，浏览器可能将内部滚动位置归零。
  scrollPositions.set(element, [element, ...element.querySelectorAll<HTMLElement>("*")]
    .filter(node => node.scrollTop !== 0 || node.scrollLeft !== 0)
    .map(node => ({ element: node, top: node.scrollTop, left: node.scrollLeft })));
  const parent = element.parentElement;
  if (!parent) return;
  const bounds = element.getBoundingClientRect();
  const parentBounds = parent.getBoundingClientRect();
  leaving.set(element, { wasInert: element.hasAttribute("inert"), ariaHidden: element.getAttribute("aria-hidden") });
  element.setAttribute("inert", "");
  element.setAttribute("aria-hidden", "true");
  element.style.setProperty("--route-leave-left", `${bounds.left - parentBounds.left - parent.clientLeft + parent.scrollLeft}px`);
  element.style.setProperty("--route-leave-top", `${bounds.top - parentBounds.top - parent.clientTop + parent.scrollTop}px`);
  element.style.setProperty("--route-leave-width", `${bounds.width}px`);
  element.style.setProperty("--route-leave-height", `${bounds.height}px`);
}

function restoreScroll(element: Element): void {
  if (!(element instanceof HTMLElement)) return;
  const positions = scrollPositions.get(element);
  if (!positions) return;
  // enter 时节点已插回正常布局，在首帧绘制前恢复，避免返回列表后跳到顶部。
  for (const position of positions) {
    position.element.scrollTop = position.top;
    position.element.scrollLeft = position.left;
  }
  scrollPositions.delete(element);
}
</script>

<template>
  <Transition name="route-motion" :appear="appear" @before-enter="restore" @enter="restoreScroll" @before-leave="pinLeavingPage" @after-leave="restore" @leave-cancelled="restore"><slot /></Transition>
</template>

<style>
.route-motion-enter-active {
  transition: opacity 220ms ease, transform 220ms cubic-bezier(.22, 1, .36, 1);
  will-change: opacity, transform;
}
.route-motion-leave-active {
  position: absolute !important;
  left: var(--route-leave-left) !important;
  top: var(--route-leave-top) !important;
  width: var(--route-leave-width) !important;
  height: var(--route-leave-height) !important;
  z-index: 2;
  pointer-events: none;
  transition: opacity 180ms ease, transform 180ms ease;
  will-change: opacity, transform;
}
.route-motion-enter-from { opacity: 0; transform: translateY(8px); }
.route-motion-leave-to { opacity: 0; transform: translateY(-4px); }
/* 整页进入时由外层统一过渡，避免内容区与路由同时淡入而叠加闪烁。 */
.route-motion-enter-active .route-motion-enter-active { transition-duration: 0s; }
@media (prefers-reduced-motion: reduce) {
  .route-motion-enter-active, .route-motion-leave-active { transition: none; will-change: auto; }
  .route-motion-enter-from, .route-motion-leave-to { opacity: 1; transform: none; }
}
</style>
