<script setup lang="ts">
import type { AudioTrackInput } from "@/types/project-audio";
const props = defineProps<{ track: AudioTrackInput; disabled: boolean }>();
const emit = defineEmits<{ update: [value: AudioTrackInput]; remove: [] }>();
const labels = { VOICE: "口播", MUSIC: "背景音乐", SFX: "音效" };
function change(field: keyof AudioTrackInput, event: Event, seconds = false): void {
  const input = event.target as HTMLInputElement;
  const value = input.type === "checkbox" ? input.checked : input.type === "number" ? Number(input.value) * (seconds ? 1000 : 1) : input.value;
  emit("update", { ...props.track, [field]: value });
}
</script>
<template>
  <details class="track">
    <summary><span>{{ labels[track.kind] }}</span><strong>{{ track.label }}</strong><span class="timing">{{ (track.projectStartMs / 1000).toFixed(1) }}—{{ (track.projectEndMs / 1000).toFixed(1) }} 秒{{ track.muted ? ' · 静音' : '' }}</span></summary>
    <div class="fields">
      <label class="wide">音轨名称<input :value="track.label" maxlength="120" :disabled="disabled" @input="change('label', $event)" /></label>
      <label>源文件开始（秒）<input type="number" min="0" step="0.1" :value="track.sourceStartMs / 1000" :disabled="disabled" @input="change('sourceStartMs', $event, true)" /></label>
      <label>源文件结束（秒）<input type="number" min="0" step="0.1" :value="track.sourceEndMs / 1000" :disabled="disabled" @input="change('sourceEndMs', $event, true)" /></label>
      <label>成片开始（秒）<input type="number" min="0" step="0.1" :value="track.projectStartMs / 1000" :disabled="disabled" @input="change('projectStartMs', $event, true)" /></label>
      <label>成片结束（秒）<input type="number" min="0" step="0.1" :value="track.projectEndMs / 1000" :disabled="disabled" @input="change('projectEndMs', $event, true)" /></label>
      <label>音量<input type="number" min="0" max="2" step="0.05" :value="track.volume" :disabled="disabled" @input="change('volume', $event)" /></label>
      <label>淡入（秒）<input type="number" min="0" step="0.1" :value="track.fadeInMs / 1000" :disabled="disabled" @input="change('fadeInMs', $event, true)" /></label>
      <label>淡出（秒）<input type="number" min="0" step="0.1" :value="track.fadeOutMs / 1000" :disabled="disabled" @input="change('fadeOutMs', $event, true)" /></label>
      <div class="checks wide"><label><input type="checkbox" :checked="track.loop" :disabled="disabled" @change="change('loop', $event)" />循环</label><label><input type="checkbox" :checked="track.muted" :disabled="disabled" @change="change('muted', $event)" />静音</label><label v-if="track.kind === 'VOICE'"><input type="checkbox" :checked="track.subtitles" :disabled="disabled" @change="change('subtitles', $event)" />生成字幕</label><button type="button" class="btn ghost sm danger" :disabled="disabled" @click="emit('remove')">移除音轨</button></div>
      <p v-if="track.kind === 'VOICE'" class="wide subtitle-note">完整配音可按整段文案显示字幕；录音或裁切后的配音需先转写。关闭字幕时，该口播区间也不会沿用旧口播文案。</p>
    </div>
  </details>
</template>
<style scoped>
.subtitle-note { margin: 0; color: var(--muted); line-height: 1.6; font-size: 12px; }
.track { border-block-start: 1px solid var(--border); padding-block: 12px; } summary { display: flex; align-items: center; gap: 8px; cursor: pointer; flex-wrap: wrap; font-size: 13px; } summary > span:first-child { color: var(--muted); } summary strong { min-width: 0; overflow-wrap: anywhere; } .timing { margin-inline-start: auto; color: var(--muted); font-variant-numeric: tabular-nums; }
.fields { margin-top: 14px; display: grid; grid-template-columns: 1fr 1fr; gap: 12px; } label { display: flex; flex-direction: column; gap: 6px; min-width: 0; font-size: 12px; } input:not([type=checkbox]) { width: 100%; border: 1px solid var(--border); border-radius: 7px; padding: 8px; color: var(--text); background: var(--surface); } .wide { grid-column: 1 / -1; } .checks { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; } .checks label { flex-direction: row; align-items: center; } .checks button { margin-inline-start: auto; }
</style>
