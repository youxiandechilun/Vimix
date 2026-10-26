<script setup lang="ts">
import { computed, ref, watch } from "vue";
import type { Shot } from "@/types/content";
import { generationMethodLabel, planTime, planTimeline } from "@/utils/plan-timeline";
import ShotExecutionSummary from "./ShotExecutionSummary.vue";

const props = withDefaults(defineProps<{ shots: Shot[]; initialLimit?: number }>(), { initialLimit: 3 });
const expanded = ref(false);
const timeline = computed(() => planTimeline(props.shots));
const visible = computed(() => expanded.value ? timeline.value : timeline.value.slice(0, props.initialLimit));
watch(() => props.shots, () => { expanded.value = false; });
</script>

<template>
  <div class="plan-timeline">
    <ol aria-label="方案分段时间轴">
      <li v-for="{ shot, startMs, endMs } in visible" :key="shot.id">
        <div class="segment-meta"><strong>第 {{ shot.shotNo }} 段</strong><time>{{ planTime(startMs) }} – {{ planTime(endMs) }}</time><span>{{ generationMethodLabel(shot.generationMethod) }}</span></div>
        <p class="visual">{{ shot.visual }}</p>
        <p v-if="shot.copyText"><span class="muted">口播／文案：</span>{{ shot.copyText }}</p>
        <p v-if="shot.subtitle"><span class="muted">字幕：</span>{{ shot.subtitle }}</p>
        <details><summary>生成提示词与声音安排</summary><p>{{ shot.prompt }}</p><p v-if="shot.audioNote"><span class="muted">声音：</span>{{ shot.audioNote }}</p><ShotExecutionSummary :value="shot.executionJson" /></details>
      </li>
    </ol>
    <button v-if="shots.length > initialLimit" type="button" class="link-btn more" :aria-expanded="expanded" @click="expanded = !expanded">{{ expanded ? '收起时间轴' : `展开全部 ${shots.length} 段` }}</button>
  </div>
</template>

<style scoped>
/* 时间轴随聊天一起滚动，展开分镜和提示词时不再形成吞掉滚轮的内层滚动区。 */
ol { list-style: none; padding: 0; margin: 0; }
li { padding: 12px 0; border-top: 1px solid var(--border); }
.segment-meta { display: flex; flex-wrap: wrap; align-items: center; gap: 8px 12px; font-size: 12px; color: var(--muted); }
.segment-meta strong { color: var(--text); }.segment-meta time { font-variant-numeric: tabular-nums; }
p { margin: 6px 0 0; font-size: 13px; line-height: 1.65; white-space: pre-wrap; overflow-wrap: anywhere; }
.visual { color: var(--text); }summary { cursor: pointer; margin-top: 7px; font-size: 12px; color: var(--text-2); }.more { margin-top: 8px; font-size: 13px; }
</style>
