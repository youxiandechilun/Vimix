<script setup lang="ts">
import { computed, ref } from "vue";
import type { QuickOutline } from "@/types/content";
const props = defineProps<{ outline: QuickOutline; preparing?: boolean; error?: string; blocked?: boolean }>();
const emit = defineEmits<{ generate: [outline: QuickOutline]; viewTask: [taskId: number] }>();
const expanded = ref(false);
const segments = computed(() => expanded.value ? props.outline.segments : props.outline.segments.slice(0, 3));
const running = computed(() => props.preparing || props.outline.detailStatus === "RUNNING");
function seconds(value: number): string { return Number(value.toFixed(3)).toString(); }
</script>

<template>
  <article class="outline-card" aria-label="总体创作方案">
    <header><div><span class="eyebrow">总体方案</span><h3>{{ outline.title }}</h3></div><span class="outline-spec">{{ seconds(outline.targetDurationSec) }} 秒 · {{ outline.aspectRatio === '16:9' ? '横屏' : '竖屏' }}</span></header>
    <p class="story">{{ outline.summary }}</p>
    <ol class="outline-segments"><li v-for="(segment, index) in segments" :key="index"><div><strong>{{ segment.title }}</strong><span>{{ seconds(segment.startSec) }}–{{ seconds(segment.endSec) }} 秒</span></div><p>{{ segment.content }}</p></li></ol>
    <button v-if="outline.segments.length > 3" type="button" class="link-btn" :aria-expanded="expanded" @click="expanded = !expanded">{{ expanded ? '收起段落' : `查看全部 ${outline.segments.length} 个段落` }}</button>
    <dl v-if="outline.keepNotes || outline.changeNotes" class="strategy"><template v-if="outline.keepNotes"><dt>保留</dt><dd>{{ outline.keepNotes }}</dd></template><template v-if="outline.changeNotes"><dt>替换策略</dt><dd>{{ outline.changeNotes }}</dd></template></dl>
    <details v-if="outline.script" class="script"><summary>查看方案文案</summary><p>{{ outline.script }}</p></details>
    <p v-if="running" class="prepare-status" role="status">系统正在准备详细分镜与声音安排，完成后会显示准确费用供你确认。</p>
    <p v-if="error" class="prepare-error" role="alert">{{ error }}</p>
    <footer><button type="button" class="btn primary" :disabled="running || blocked" @click="emit('generate', outline)">{{ running ? '正在准备视频…' : ['FAILED', 'CANCELLED'].includes(outline.detailStatus) ? '继续准备视频' : '生成视频' }}</button><button v-if="outline.detailTaskId" type="button" class="link-btn" @click="emit('viewTask', outline.detailTaskId)">查看准备进度</button></footer>
  </article>
</template>

<style scoped>
.outline-card { padding: 16px 18px; border: 1px solid var(--border); border-radius: 12px; min-width: 0; background: var(--surface); font-size: 13px; }
header { display: flex; align-items: baseline; justify-content: space-between; flex-wrap: wrap; gap: 8px; } h3 { margin: 4px 0 0; font-size: 16px; }
.eyebrow, .outline-spec { font-size: 11px; color: var(--muted); }.story { line-height: 1.8; white-space: pre-wrap; margin: 12px 0; }
.outline-segments { list-style: none; padding: 0; margin: 0; display: grid; gap: 10px; }.outline-segments li { padding: 10px 12px; border-radius: 8px; background: var(--surface-muted); }.outline-segments li > div { display: flex; flex-wrap: wrap; gap: 8px; justify-content: space-between; }.outline-segments span { font-size: 11px; color: var(--muted); }.outline-segments p { margin: 5px 0 0; color: var(--muted); line-height: 1.7; white-space: pre-wrap; overflow-wrap: anywhere; }
.strategy { display: grid; grid-template-columns: 56px minmax(0, 1fr); margin: 12px 0; gap: 6px 10px; line-height: 1.7; }dt { color: var(--muted); }dd { margin: 0; white-space: pre-wrap; overflow-wrap: anywhere; }
.script { margin-top: 12px; color: var(--muted); }.script summary { cursor: pointer; }.script p { white-space: pre-wrap; line-height: 1.8; }
.prepare-status, .prepare-error { margin: 12px 0 0; font-size: 12px; line-height: 1.7; }.prepare-status { color: var(--muted); }.prepare-error { color: var(--danger); }
footer { display: flex; flex-wrap: wrap; gap: 12px; align-items: center; margin-top: 14px; }
@container conversation (max-width: 640px) { .outline-card { padding: 12px; }.strategy { grid-template-columns: 48px minmax(0, 1fr); } }
</style>
