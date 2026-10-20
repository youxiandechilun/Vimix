<script setup lang="ts">
import { Handle, Position } from "@vue-flow/core";

/** 镜头时间轴上的一镜：证据帧、序号与时间段；元素的连线指向它出现的镜头。 */
defineProps<{ data: { no: number; start: number; end: number; thumb: string | null; caption: string | null } }>();

const sec = (v: number) => `${Math.floor(v / 60)}:${String(Math.floor(v % 60)).padStart(2, "0")}`;
</script>

<template>
  <div class="shot">
    <img v-if="data.thumb" :src="data.thumb" alt="" />
    <div v-else class="ph" />
    <div class="meta"><strong>镜头 {{ data.no }}</strong><span>{{ sec(data.start) }}–{{ sec(data.end) }}</span></div>
    <p v-if="data.caption" class="cap">{{ data.caption }}</p>
    <Handle id="bottom" type="target" :position="Position.Bottom" class="hd" />
  </div>
</template>

<style scoped>
.shot { width: 150px; background: var(--surface); border: 1px solid var(--border-strong); border-radius: var(--radius); padding: 6px; box-shadow: var(--shadow); font-size: 12px; }
img, .ph { width: 100%; height: 200px; object-fit: cover; border-radius: 6px; display: block; background: var(--bg-mint); }
.meta { display: flex; justify-content: space-between; margin-top: 6px; }
.meta span { color: var(--muted); }
.cap { margin: 4px 0 0; color: var(--muted); line-height: 1.4; display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; }
.hd { opacity: 0; pointer-events: none; }
</style>
