<script setup lang="ts">
import VIcon from "@/components/common/VIcon.vue";
import type { ReferenceVideo } from "@/types/content";
import { count, dateOnly, duration } from "@/utils/format";

/** 参考视频卡：封面、时长、标题、来源、日期、互动（附获取时间）与分析状态；缺失字段显示未获取。 */
defineProps<{ video: ReferenceVideo; selected: boolean }>();
const emit = defineEmits<{ open: []; toggle: [] }>();
const STATUS: Record<string, string> = { DONE: "已分析", RUNNING: "分析中", FAILED: "分析失败", PARTIAL: "部分分析", NONE: "未分析" };
</script>

<template>
  <article class="vc">
    <button type="button" class="cover" :aria-label="`打开 ${video.title}`" @click="emit('open')">
      <img v-if="video.coverUrl" :src="video.coverUrl" :alt="video.title" />
      <span v-if="video.durationMs" class="dur">{{ duration(video.durationMs) }}</span>
    </button>
    <button type="button" class="sel" :class="{ on: selected }" role="checkbox" :aria-checked="selected" :aria-label="`选择 ${video.title}`" @click="emit('toggle')">
      <VIcon v-if="selected" name="check" :size="14" :stroke="3" /></button>
    <h3 class="t" @click="emit('open')">{{ video.title }}</h3>
    <div class="meta">
      <span class="dy">抖</span><span>抖音</span><span class="sep">|</span><span>{{ dateOnly(video.publishedAt) }}</span><span class="sep">|</span>
      <span :title="video.metricsFetchedAt ? `获取于 ${dateOnly(video.metricsFetchedAt)}` : '未获取'">{{ video.likeCount === null ? "点赞未获取" : `${count(video.likeCount)} 赞` }}</span>
      <span class="grow" />
      <span class="st" :class="video.analysisStatus"><VIcon :name="video.analysisStatus === 'DONE' ? 'check-circle' : 'clock'" :size="15" />{{ STATUS[video.analysisStatus] }}</span>
    </div>
  </article>
</template>

<style scoped>
.vc { position: relative; }
.cover { position: relative; width: 100%; aspect-ratio: 16 / 7.2; border-radius: 10px; overflow: hidden; border: 0; padding: 0; background: #e8eeea; display: block; }
.cover img { width: 100%; height: 100%; object-fit: cover; }
.dur { position: absolute; right: 8px; bottom: 8px; background: rgba(0, 0, 0, .55); color: #fff; font-size: 13px; padding: 1px 7px; border-radius: 5px; }
.sel { position: absolute; top: 10px; right: 10px; width: 24px; height: 24px; border-radius: 50%; border: 1.6px solid #fff; background: rgba(0, 0, 0, .18); color: #fff; display: grid; place-items: center; }
.sel.on { background: var(--primary); border-color: var(--primary); }
.t { margin: 8px 0 6px; font-size: 15.5px; font-weight: 600; line-height: 1.45; cursor: pointer; display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; }
.meta { display: flex; align-items: center; gap: 6px; font-size: 13px; color: var(--muted); }
.sep { color: var(--faint); }
.dy { width: 18px; height: 18px; border-radius: 4px; background: #111; color: #fff; font-size: 10px; display: grid; place-items: center; }
.st { display: inline-flex; align-items: center; gap: 4px; padding: 4px 10px; border-radius: 8px; background: #f0f3f1; }
.st.DONE { background: var(--primary-soft); color: var(--primary-text); font-weight: 600; }
.st.RUNNING { background: var(--info-soft); color: var(--info); }
.st.FAILED { background: var(--danger-soft); color: var(--danger); }
</style>
