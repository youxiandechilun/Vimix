<script setup lang="ts">
import VIcon from "./VIcon.vue";
import type { FramePreview } from "@/composables/useFrames";

withDefaults(defineProps<{ frame: FramePreview; label?: string }>(), { label: "视频封面" });
</script>

<template>
  <span class="frame-thumbnail" :aria-busy="frame.status === 'loading'">
    <img v-if="frame.url && frame.status !== 'failed'" :key="frame.url" :src="frame.url" :alt="label" loading="lazy"
         :onLoad="frame.loaded" :onError="frame.failed" />
    <button v-else-if="frame.status === 'failed'" type="button" class="retry nodrag nopan" :disabled="frame.retryDisabled"
            :aria-label="`重试${label}`" title="重试封面" @click.stop="frame.retry"><VIcon name="refresh" :size="18" /></button>
    <VIcon v-else name="image" :size="20" class="placeholder" aria-hidden="true" />
  </span>
</template>

<style scoped>
.frame-thumbnail { width: 100%; height: 100%; display: grid; place-items: center; position: relative; overflow: hidden; background: var(--surface-muted); border-radius: inherit; }
img { width: 100%; height: 100%; object-fit: cover; display: block; grid-area: 1 / 1; }
.placeholder { color: var(--faint); }
.retry { width: 100%; height: 100%; border: 0; background: transparent; display: grid; place-items: center; color: var(--muted); cursor: pointer; }
.retry:hover { color: var(--text); background: var(--surface-soft); }
.retry:focus-visible { outline: 2px solid var(--primary); outline-offset: -3px; }
.retry:disabled { opacity: .5; cursor: wait; }
</style>
