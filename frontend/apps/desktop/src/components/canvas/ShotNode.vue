<script setup lang="ts">
import { Handle, Position } from "@vue-flow/core";
import { RouterLink } from "vue-router";
import FrameThumbnail from "@/components/common/FrameThumbnail.vue";
import VIcon from "@/components/common/VIcon.vue";
import type { FramePreview } from "@/composables/useFrames";
import type { Shot, VideoAspectRatio } from "@/types/content";
import { generationMethodLabel, planTime, videoAspectLabel } from "@/utils/plan-timeline";

/** 镜头时间轴上的一镜：证据帧、序号与时间段；元素的连线指向它出现的镜头。 */
defineProps<{ data: { no: number; start: number; end: number; frame: FramePreview | null; previewUrl: string | null; caption: string | null;
  planShot?: Shot; aspectRatio?: VideoAspectRatio; editTo?: string } }>();
</script>

<template>
  <div class="shot" :class="{ creation: data.planShot }">
    <FrameThumbnail v-if="data.frame" class="cover" :frame="data.frame" :label="`镜头 ${data.no} 封面`" />
    <img v-else-if="data.previewUrl" class="cover" :src="data.previewUrl" :alt="`镜头 ${data.no} 素材`" />
    <div v-else class="cover placeholder"><VIcon name="image" :size="26" /><span>暂无画面预览</span></div>
    <div class="meta"><strong>镜头 {{ data.no }}</strong><span>{{ planTime(data.start * 1000) }}–{{ planTime(data.end * 1000) }}</span></div>
    <p v-if="data.caption" class="cap">{{ data.caption }}</p>
    <template v-if="data.planShot">
      <p class="method">{{ videoAspectLabel(data.aspectRatio) }} · {{ generationMethodLabel(data.planShot.generationMethod) }}</p>
      <p class="cap">口播：{{ data.planShot.copyText || '未安排' }}</p>
      <p class="cap">字幕：{{ data.planShot.subtitle || '不添加' }}</p>
      <details class="nodrag nopan" @click.stop><summary>提示词</summary><p>{{ data.planShot.prompt }}</p></details>
      <RouterLink v-if="data.editTo" class="edit nodrag nopan" :to="data.editTo" @click.stop>编辑此段方案</RouterLink>
    </template>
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
.shot.creation { width: 220px; }.creation .cover { height: 110px; object-fit: contain; }.creation .cap { color: var(--text-2); }
.method { font-size: 11px; color: var(--muted); margin: 6px 0; }.creation details { margin-top: 6px; }.creation summary { cursor: pointer; color: var(--muted); }
.creation details p { max-height: 72px; overflow: auto; white-space: pre-wrap; line-height: 1.5; }.edit { display: inline-block; margin-top: 8px; color: var(--text); font-size: 12px; }
</style>
