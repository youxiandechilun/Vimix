<script setup lang="ts">
import type { TaskView } from "@/types/content";
defineProps<{ repair?: TaskView["audioTimingRepair"] }>();
function seconds(ms: number): string { return Number((ms / 1000).toFixed(3)).toString(); }
function rate(value: number): string { return Number(value.toFixed(2)).toString(); }
</script>

<template>
  <section class="audio-repair-note" aria-label="配音时长修复说明">
    <template v-if="repair">
      <strong>原任务镜头 {{ repair.shotNo }} 的配音需调整</strong>
      <p>{{ repair.actualDurationMs === null ? '实际配音时长尚未核实' : `实际配音 ${seconds(repair.actualDurationMs)} 秒` }}，镜内配音窗口 {{ seconds(repair.startMs) }}–{{ seconds(repair.endMs) }} 秒（{{ seconds(repair.windowDurationMs) }} 秒）<template v-if="repair.shotDurationMs !== null">，镜头时长 {{ seconds(repair.shotDurationMs) }} 秒</template>。</p>
      <p>原语速 {{ rate(repair.speed) }} 倍<template v-if="repair.suggestedSpeed !== null">，建议语速约 {{ rate(repair.suggestedSpeed) }} 倍</template>；实际生成后仍需重新校验时长。</p>
    </template>
    <p v-else>配音时长不符合镜内窗口，请调整配音时码或语速，保存新方案后重新核对。</p>
    <p>如延长配音窗口，需同时调整镜头时长和配音结束时码，并核对整片总时长。</p>
  </section>
</template>

<style scoped>
.audio-repair-note { margin: 0 18px 14px; padding: 10px 12px; border: 1px solid var(--border); border-radius: 8px; font-size: 12px; line-height: 1.7; }
strong { font-size: 12px; } p { margin: 4px 0 0; color: var(--muted); }
</style>
