<script setup lang="ts">
import { Handle, Position } from "@vue-flow/core";
import FrameThumbnail from "@/components/common/FrameThumbnail.vue";
import VIcon from "@/components/common/VIcon.vue";
import type { FramePreview } from "@/composables/useFrames";

/** 镜头时间轴上的一镜：证据帧、序号与时间段；元素的连线指向它出现的镜头。 */
defineProps<{ data: { no: number; start: number; end: number; frame: FramePreview | null; previewUrl: string | null; caption: string | null } }>();

const sec = (v: number) => `${Math.floor(v / 60)}:${String(Math.floor(v % 60)).padStart(2, "0")}`;
</script>

<template>
  <div class="shot">
    <FrameThumbnail v-if="data.frame" class="cover" :frame="data.frame" :label="`镜头 ${data.no} 封面`" />
    <img v-else-if="data.previewUrl" class="cover" :src="data.previewUrl" :alt="`镜头 ${data.no} 素材`" />
    <div v-else class="cover placeholder"><VIcon name="image" :size="26" /><span>暂无画面预览</span></div>
    <div class="meta"><strong>镜头 {{ data.no }}</strong><span>{{ sec(data.start) }}–{{ sec(data.end) }}</span></div>
    <p v-if="data.caption" class="cap">{{ data.caption }}</p>
    <Handle id="bottom" type="target" :position="Position.Bottom" class="hd" />
  </div>
</template>

<style scoped>
.shot { width: 150px; background: var(--surface); border: 1px solid var(--border-strong); border-radius: var(--radius); padding: 6px; box-shadow: var(--shadow); font-size: 12px; }
.cover { width: 100%; height: 200px; border-radius: 6px; object-fit: cover; }
.placeholder { display: flex; flex-direction: column; justify-content: center; align-items: center; gap: 8px; background: var(--surface-muted); color: var(--muted); }
.meta { display: flex; justify-content: space-between; margin-top: 6px; }
.meta span { color: var(--muted); }
.cap { margin: 4px 0 0; color: var(--muted); line-height: 1.4; display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; }
.hd { opacity: 0; pointer-events: none; }
</style>
