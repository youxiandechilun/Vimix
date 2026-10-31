<script setup lang="ts">
import VIcon from "@/components/common/VIcon.vue";
import type { ReplaceMode } from "@/types/content";

/** 参考视频复刻的快捷子模式：人物替换、商品替换、同时替换；再次点击取消。 */
const props = defineProps<{ value: ReplaceMode; compact?: boolean; disabled?: boolean }>();
const emit = defineEmits<{ change: [mode: ReplaceMode] }>();
const OPTIONS: [ReplaceMode, string, string][] = [["PERSON", "人物替换", "user"], ["PRODUCT", "商品替换", "bag"], ["BOTH", "同时替换", "layers"]];
</script>

<template>
  <div class="bar" :class="{ compact }" role="group" aria-label="替换模式">
    <button v-for="[m, label, icon] in OPTIONS" :key="m" type="button" :class="{ on: props.value === m }" :aria-pressed="props.value === m" :disabled="disabled"
            @click="emit('change', props.value === m ? 'NONE' : m)"><VIcon :name="icon" :size="17" />{{ label }}</button>
    <span class="muted hint">替换会与当前模型能力核对，冲突时在方案中说明</span>
  </div>
</template>

<style scoped>
.bar { display: flex; align-items: center; gap: 10px; }
button { display: inline-flex; align-items: center; gap: 8px; height: 40px; padding: 0 16px; border-radius: 10px; border: 1px solid var(--border); background: var(--surface); font-size: 14.5px; font-weight: 500; color: var(--text-2); transition: background-color var(--mode-motion-duration) var(--mode-motion-easing), border-color var(--mode-motion-duration) var(--mode-motion-easing), color var(--mode-motion-duration) var(--mode-motion-easing); }
button:hover { border-color: var(--accent); }
button.on { background: var(--primary-soft); border-color: var(--accent); color: var(--primary-text); }
.hint { font-size: 13px; margin-left: 6px; }
.compact { flex-wrap: wrap; justify-content: center; }
.compact .hint { flex-basis: 100%; margin: 0; font-size: 12px; line-height: 1.7; }
@media (prefers-reduced-motion: reduce) { button { transition: none; } }
</style>
