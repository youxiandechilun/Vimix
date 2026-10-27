<script setup lang="ts">
import { computed, nextTick, ref } from "vue";
import VIcon from "@/components/common/VIcon.vue";
import type { VisualPreset } from "@/creation/visual-presets";

const props = withDefaults(defineProps<{
  modelValue: string;
  presets: readonly VisualPreset[];
  label?: string;
  disabled?: boolean;
}>(), { label: "视觉风格", disabled: false });
const emit = defineEmits<{ "update:modelValue": [value: string] }>();
const controls = ref<HTMLButtonElement[]>([]);
const selected = computed(() => props.presets.findIndex(preset => preset.value === props.modelValue));

function choose(index: number): void {
  const preset = props.presets[index];
  if (!props.disabled && preset) emit("update:modelValue", preset.value);
}

async function move(event: KeyboardEvent, index: number): Promise<void> {
  if (props.disabled || !props.presets.length) return;
  let next: number;
  if (event.key === "Home") next = 0;
  else if (event.key === "End") next = props.presets.length - 1;
  else if (["ArrowRight", "ArrowDown"].includes(event.key)) next = (index + 1) % props.presets.length;
  else if (["ArrowLeft", "ArrowUp"].includes(event.key)) next = (index - 1 + props.presets.length) % props.presets.length;
  else return;
  event.preventDefault();
  choose(next);
  await nextTick();
  controls.value[next]?.focus();
}
</script>

<template>
  <div class="style-picker">
    <div class="style-picker-heading"><span>{{ label }}</span><small>示例预览</small></div>
    <div class="style-cards" role="radiogroup" :aria-label="label">
      <button v-for="(preset,index) in presets" :key="preset.key" ref="controls" type="button" role="radio"
        :aria-label="preset.label" :aria-checked="modelValue === preset.value"
        :tabindex="selected === index || selected < 0 && index === 0 ? 0 : -1" :disabled="disabled"
        :class="{ selected: modelValue === preset.value }" @click="choose(index)" @keydown="move($event,index)">
        <img :src="preset.cover" alt="" aria-hidden="true" loading="lazy" decoding="async" />
        <span class="style-name">{{ preset.label }}<VIcon v-if="modelValue === preset.value" name="check-circle" :size="14" /></span>
      </button>
    </div>
    <p v-if="selected < 0 && modelValue" class="custom-style">当前自定义风格：{{ modelValue }}</p>
  </div>
</template>

<style scoped>
.style-picker{min-width:0}.style-picker-heading{display:flex;align-items:center;justify-content:space-between;gap:10px;font-size:12px;color:var(--muted);margin-bottom:10px}.style-picker-heading small{font-size:11px;color:var(--faint)}.style-cards{display:grid;grid-template-columns:repeat(2,minmax(0,1fr));gap:9px}.style-cards button{position:relative;min-width:0;padding:3px;border:1px solid var(--border);border-radius:9px;background:var(--surface);color:var(--text-2);text-align:left;overflow:hidden;transition:border-color .15s,box-shadow .15s}.style-cards button:hover:not(:disabled){border-color:var(--border-strong)}.style-cards button.selected{border-color:var(--primary);box-shadow:0 0 0 1px var(--primary)}.style-cards button:disabled{cursor:not-allowed}.style-cards button:disabled .style-name{color:var(--faint)}.style-cards img{display:block;width:100%;aspect-ratio:16/10;object-fit:cover;border-radius:5px;background:var(--bg-mint)}.style-name{display:flex;align-items:center;justify-content:space-between;gap:5px;padding:8px 5px 5px;font-size:12px;line-height:1.4}.style-name svg{flex:none}.custom-style{font-size:11px;line-height:1.7;color:var(--muted);margin:10px 0 0}@media(prefers-reduced-motion:reduce){.style-cards button{transition:none}}
</style>
