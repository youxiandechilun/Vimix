<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from "vue";
const props = defineProps<{ src: string; poster?: string }>();
const media = ref<HTMLVideoElement | null>(null), visible = ref(false);
let observer: IntersectionObserver | undefined, mounted = false, version = 0;
function observe(): void {
  const current = ++version;
  observer?.disconnect(); observer = undefined;
  if (!mounted || !media.value) return;
  visible.value = false;
  if (typeof IntersectionObserver !== "function") { visible.value = true; return; }
  observer = new IntersectionObserver(entries => {
    if (mounted && current === version && entries.some(entry => entry.isIntersecting)) {
      visible.value = true; observer?.disconnect(); observer = undefined;
    }
  }, { rootMargin: "250px 0px" });
  observer.observe(media.value);
}
watch(() => props.src, () => { media.value?.pause?.(); observe(); }, { flush: "post" });
onMounted(() => { mounted = true; observe(); });
onBeforeUnmount(() => {
  mounted = false; version++; observer?.disconnect();
  if (media.value) { media.value.pause?.(); media.value.removeAttribute?.("src"); media.value.load?.(); }
});
</script>
<template><video ref="media" :src="visible ? src : undefined" :poster="poster" preload="metadata" muted playsinline aria-hidden="true" /></template>
