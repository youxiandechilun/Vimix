<script setup lang="ts">
import { computed } from "vue";
import { readVideoExecution, speechTime } from "@/utils/video-execution";
const props = defineProps<{ value?: string | null }>();
const execution = computed(() => readVideoExecution(props.value));
</script>
<template>
  <div v-if="execution" class="execution-summary">
    <p><strong>{{ execution.transition === 'CONTINUE' ? '末帧续接动作' : '重建本镜首帧' }}</strong><span v-if="execution.scene"> · {{ execution.scene }}</span><span v-if="execution.camera"> · {{ execution.camera }}</span></p>
    <p v-if="execution.firstFramePrompt"><span>首帧：</span>{{ execution.firstFramePrompt }}</p>
    <p v-if="execution.startState"><span>动作起点：</span>{{ execution.startState }}</p>
    <p v-if="execution.endState"><span>动作终点：</span>{{ execution.endState }}</p>
    <p v-for="(cue, i) in execution.speech" :key="`s${i}`"><span>{{ speechTime(cue.startMs) }}—{{ speechTime(cue.endMs) }} · {{ cue.speaker }} · {{ cue.kind === 'DIALOGUE' ? '画内对白' : cue.kind === 'OFFSCREEN_DIALOGUE' ? '画外对白' : '旁白' }} · {{ cue.source === 'SYNTHESIZED' ? '独立配音' : '视频原声' }}：</span>{{ cue.text }}</p>
    <p v-for="(effect, i) in execution.effects" :key="`e${i}`"><span>后期黑白：</span>{{ speechTime(effect.startMs) }}—{{ speechTime(effect.endMs) }}（镜内时码）</p>
    <ul v-if="execution.acceptance.length"><li v-for="check in execution.acceptance" :key="check">验收：{{ check }}</li></ul>
  </div>
</template>
<style scoped>
.execution-summary { margin-top: 8px; padding: 10px 12px; border-radius: 8px; background: var(--surface-soft); font-size: 12px; line-height: 1.7; overflow-wrap: anywhere; }
p { margin: 4px 0; white-space: pre-wrap; }span { color: var(--muted); }ul { padding-left: 18px; margin: 6px 0; }
</style>
