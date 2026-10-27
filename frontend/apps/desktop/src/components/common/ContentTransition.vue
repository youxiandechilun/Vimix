<script setup lang="ts">
import { computed, onBeforeUnmount, onBeforeUpdate, ref, watch } from "vue";
import PageTransition from "./PageTransition.vue";

/** 页内分类、标签与异步内容切换；只替换展示层，表单和筛选状态仍保存在所属页面。 */
const props = withDefaults(defineProps<{ viewKey: string | number; pending?: boolean; preserve?: boolean; fill?: boolean }>(), { pending: false, preserve: false, fill: false });
const key = computed(() => JSON.stringify([props.viewKey, props.pending]));
const surface = ref<HTMLElement | null>(null);
let animation: Animation | null = null;
let previousKey = key.value;
let ghost: HTMLElement | null = null;
let ghostAnimation: Animation | null = null;
const canAnimate = () => Boolean(surface.value?.isConnected) && !surface.value?.closest(".route-motion-enter-active")
  && !window.matchMedia("(prefers-reduced-motion: reduce)").matches;
function clearGhost(): void {
  ghostAnimation?.cancel();
  ghostAnimation = null;
  ghost?.remove();
  ghost = null;
}
function freezeMedia(original: HTMLElement, copy: HTMLElement): void {
  const sources = original.querySelectorAll<HTMLMediaElement | HTMLIFrameElement>("video, audio, iframe");
  const copies = copy.querySelectorAll<HTMLElement>("video, audio, iframe");
  sources.forEach((source, index) => {
    const target = copies[index];
    if (!target) return;
    // 淡出的副本只保留静态画面，不创建第二个播放器或再次请求媒体。
    const still = document.createElement("canvas");
    still.className = target.className;
    const style = getComputedStyle(source);
    Object.assign(still.style, { width: `${source.offsetWidth}px`, height: `${source.offsetHeight}px`,
      objectFit: style.objectFit, objectPosition: style.objectPosition, background: style.backgroundColor });
    if (source instanceof HTMLVideoElement && source.readyState >= 2 && source.videoWidth && source.videoHeight) {
      still.width = source.videoWidth; still.height = source.videoHeight;
      try { still.getContext("2d")?.drawImage(source, 0, 0); } catch { /* 尚不可绘制的视频保持原区域背景。 */ }
    }
    target.replaceWith(still);
  });
}
// 表单用不可交互的视觉副本淡出；真实实例始终保留，输入和倒计时不会重建。
onBeforeUpdate(() => {
  if (previousKey === key.value) return;
  previousKey = key.value;
  clearGhost();
  const element = surface.value;
  if (!props.preserve || !element || !canAnimate()) return;
  const previousStyle = getComputedStyle(element);
  ghost = element.cloneNode(true) as HTMLElement;
  freezeMedia(element, ghost);
  ghost.classList.add("content-transition-ghost");
  ghost.setAttribute("aria-hidden", "true");
  ghost.setAttribute("inert", "");
  for (const node of [ghost, ...ghost.querySelectorAll("[id]")]) node.removeAttribute("id");
  // 副本仍在同一坐标系内；使用布局尺寸，避免登录画布缩放后再次缩小副本。
  Object.assign(ghost.style, { left: `${element.offsetLeft}px`, top: `${element.offsetTop}px`, width: `${element.offsetWidth}px`, height: `${element.offsetHeight}px` });
  element.parentElement?.append(ghost);
  const currentGhost = ghost;
  ghostAnimation = ghost.animate([{ opacity: previousStyle.opacity }, { opacity: 0 }], { duration: 160, easing: "ease" });
  ghostAnimation.onfinish = () => { if (ghost === currentGhost) clearGhost(); };
});
watch(key, () => {
  if (!props.preserve || !surface.value || !canAnimate()) return;
  animation?.cancel();
  animation = surface.value.animate([{ opacity: 0 }, { opacity: 1 }], { duration: 200, easing: "ease" });
}, { flush: "post" });
onBeforeUnmount(() => { animation?.cancel(); clearGhost(); });
</script>

<template>
  <div class="content-transition" :class="{ fill }">
    <div v-if="preserve" ref="surface" class="content-transition-view"><slot /></div>
    <PageTransition v-else appear><div :key="key" class="content-transition-view"><slot /></div></PageTransition>
  </div>
</template>

<style scoped>
.content-transition { position: relative; min-width: 0; min-height: 0; isolation: isolate; }
.content-transition-view { min-width: 0; min-height: 0; }
.content-transition.fill { display: flex; flex-direction: column; flex: 1; }
.content-transition.fill > .content-transition-view { display: flex; flex-direction: column; flex: 1; }
.content-transition-ghost { position: absolute; z-index: 2; overflow: hidden; pointer-events: none; }
</style>
