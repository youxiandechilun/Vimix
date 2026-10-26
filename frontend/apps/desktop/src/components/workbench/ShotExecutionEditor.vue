<script setup lang="ts">
import { computed } from "vue";
import type { VideoExecution } from "@/types/content";
import { newVideoExecution } from "@/utils/video-execution";
const props = defineProps<{ modelValue: VideoExecution | null; durationMs: number; copy: string; readonly?: boolean }>();
const emit = defineEmits<{ 'update:modelValue': [value: VideoExecution]; 'update:copy': [text: string] }>();
const value = computed(() => props.modelValue);
function change(update: (draft: VideoExecution) => void): void {
  if (props.readonly) return;
  const draft = JSON.parse(JSON.stringify(props.modelValue ?? newVideoExecution())) as VideoExecution;
  update(draft); emit('update:modelValue', draft);
}
function field(key: 'scene' | 'camera' | 'firstFramePrompt' | 'startState' | 'endState', event: Event): void {
  change(d => { d[key] = (event.target as HTMLInputElement).value; });
}
function cue(index: number, key: keyof VideoExecution['speech'][number], event: Event): void {
  const text = (event.target as HTMLInputElement).value;
  change(d => { Object.assign(d.speech[index]!, { [key]: key === 'speed' ? Number(text) : key === 'startMs' || key === 'endMs' ? Math.round(Number(text) * 1000) : text });
    if (key === 'text') emit('update:copy', d.speech.map(s => s.text).join('')); });
}
function addSpeech(): void {
  change(d => { d.speech.push({ speaker: '旁白', voice: 'alloy', text: d.speech.length ? '' : props.copy,
    startMs: d.speech.at(-1)?.endMs ?? 0, endMs: props.durationMs, source: 'SYNTHESIZED', kind: 'NARRATION' }); });
}
</script>
<template>
  <section class="execution-editor" aria-label="镜头执行设置">
    <h3>镜头执行</h3>
    <p v-if="!value" class="muted">旧方案未设置动作边界和精确声音时码。可补充后保存为新版本。</p>
    <button v-if="!value && !readonly" type="button" class="btn sm" @click="change(() => {})">添加镜头执行设置</button>
    <template v-if="value">
      <div class="pair"><label>与前镜衔接<select :value="value.transition" :disabled="readonly" @change="change(d => d.transition = ($event.target as HTMLSelectElement).value as VideoExecution['transition'])"><option value="REBUILD">重建本镜首帧</option><option value="CONTINUE">同机位末帧续接</option></select></label>
        <label class="check"><input type="checkbox" :checked="value.motionRequired" :disabled="readonly" @change="change(d => d.motionRequired = ($event.target as HTMLInputElement).checked)" />必须有明确动作</label></div>
      <div class="pair"><label>场景<input :value="value.scene" :readonly="readonly" maxlength="160" @input="field('scene', $event)" /></label><label>机位<input :value="value.camera" :readonly="readonly" maxlength="160" @input="field('camera', $event)" /></label></div>
      <label>首帧静态画面<textarea :value="value.firstFramePrompt" :readonly="readonly" rows="3" maxlength="2000" @input="field('firstFramePrompt', $event)" /></label>
      <label>开始姿态与运动方向<textarea :value="value.startState" :readonly="readonly" rows="2" maxlength="600" @input="field('startState', $event)" /></label>
      <label>结束姿态与动作结果<textarea :value="value.endState" :readonly="readonly" rows="2" maxlength="600" @input="field('endState', $event)" /></label>
      <h4>配音与对白 · 镜内时码</h4>
      <p class="muted">独立配音按原文生成并在指定时间混入，原片对应时段静音。角色对白的精确口型仍需验收。</p>
      <div v-for="(item, i) in value.speech" :key="i" class="cue">
        <div class="pair"><label>说话人<input :value="item.speaker" :readonly="readonly" maxlength="80" @input="cue(i, 'speaker', $event)" /></label>
          <label>声音来源<select :value="item.source" :disabled="readonly" @change="cue(i, 'source', $event)"><option value="SYNTHESIZED">独立配音</option><option value="NATIVE">视频原声</option></select></label></div>
        <div class="pair"><label>声音类型<select :value="item.kind" :disabled="readonly" @change="cue(i, 'kind', $event)"><option value="NARRATION">旁白</option><option value="DIALOGUE">角色对白</option></select></label>
          <label v-if="item.source === 'SYNTHESIZED'">音色 ID<input :value="item.voice" :readonly="readonly" maxlength="80" @input="cue(i, 'voice', $event)" /></label></div>
        <label v-if="item.source === 'SYNTHESIZED'">配音语速<input type="number" min="0.25" max="4" step="0.05" :value="item.speed ?? 1" :readonly="readonly" @input="cue(i, 'speed', $event)" /></label>
        <label>本句原文<textarea :value="item.text" :readonly="readonly" rows="2" maxlength="1000" @input="cue(i, 'text', $event)" /></label>
        <div class="pair"><label>开始（秒）<input type="number" min="0" :max="durationMs / 1000" step="0.1" :value="item.startMs / 1000" :readonly="readonly" @input="cue(i, 'startMs', $event)" /></label>
          <label>结束（秒）<input type="number" min="0" :max="durationMs / 1000" step="0.1" :value="item.endMs / 1000" :readonly="readonly" @input="cue(i, 'endMs', $event)" /></label></div>
        <button v-if="!readonly" type="button" class="link-btn" @click="change(d => { d.speech.splice(i, 1); emit('update:copy', d.speech.map(s => s.text).join('')); })">移除此句</button>
      </div>
      <button v-if="!readonly && value.speech.length < 8" type="button" class="btn sm" @click="addSpeech">添加配音条目</button>
      <h4>后期黑白 · 镜内时码</h4>
      <div v-for="(effect, i) in value.effects" :key="i" class="pair">
        <label>开始（秒）<input type="number" min="0" :max="durationMs / 1000" step="0.1" :value="effect.startMs / 1000" :readonly="readonly" @input="change(d => d.effects[i]!.startMs = Math.round(Number(($event.target as HTMLInputElement).value) * 1000))" /></label>
        <label>结束（秒）<input type="number" min="0" :max="durationMs / 1000" step="0.1" :value="effect.endMs / 1000" :readonly="readonly" @input="change(d => d.effects[i]!.endMs = Math.round(Number(($event.target as HTMLInputElement).value) * 1000))" /></label>
        <button v-if="!readonly" type="button" class="link-btn" @click="change(d => { d.effects.splice(i, 1); })">移除黑白</button>
      </div>
      <button v-if="!readonly && value.effects.length < 16" type="button" class="btn sm" @click="change(d => { d.effects.push({ type: 'MONOCHROME', startMs: 0, endMs: durationMs }); })">添加黑白区间</button>
      <label>具体内容验收点（每行一条）<textarea :value="value.acceptance.join('\n')" :readonly="readonly" rows="3" @input="change(d => d.acceptance = ($event.target as HTMLTextAreaElement).value.split('\n').filter(s => s.trim()))" /></label>
    </template>
  </section>
</template>
<style scoped>
.execution-editor { margin-top: 18px; border-top: 1px solid var(--border); padding-top: 12px; display: flex; flex-direction: column; gap: 10px; font-size: 12px; }
h3, h4, p { margin: 0; }p { line-height: 1.6; }h4 { margin-top: 10px; }label { display: flex; flex-direction: column; gap: 6px; min-width: 0; color: var(--text-2); }
input:not([type=checkbox]), textarea, select { border: 1px solid var(--border); border-radius: 8px; padding: 8px; background: var(--surface); width: 100%; min-width: 0; }textarea { resize: vertical; line-height: 1.6; }
.pair { display: flex; flex-wrap: wrap; gap: 10px; }.pair > label { flex: 1; min-width: 120px; }.check { flex-direction: row; align-items: center; }.cue { padding: 10px; border: 1px solid var(--border); border-radius: 8px; display: flex; flex-direction: column; gap: 10px; }
</style>
