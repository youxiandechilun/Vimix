<script setup lang="ts">
import VIcon from "@/components/common/VIcon.vue";
import type { ReplaceMode } from "@/types/content";

/** 参考视频复刻的快捷子模式：人物替换、商品替换、同时替换；再次点击取消。 */
const props = defineProps<{ value: ReplaceMode }>();
const emit = defineEmits<{ change: [mode: ReplaceMode] }>();
const OPTIONS: [ReplaceMode, string, string][] = [["PERSON", "人物替换", "user"], ["PRODUCT", "商品替换", "bag"], ["BOTH", "同时替换", "layers"]];
</script>

<template>
  <div class="bar" role="group" aria-label="替换模式">
    <button v-for="[m, label, icon] in OPTIONS" :key="m" type="button" :class="{ on: props.value === m }" :aria-pressed="props.value === m"
            @click="emit('change', props.value === m ? 'NONE' : m)"><VIcon :name="icon" :size="17" />{{ label }}</button>
    <span class="muted hint">替换会与当前模型能力核对，冲突时在方案中说明</span>
  </div>
</template>

<style scoped>
.bar { display: flex; align-items: center; gap: 10px; }
button { display: inline-flex; align-items: center; gap: 8px; height: 40px; padding: 0 16px; border-radius: 10px; border: 1px solid var(--border); background: #fff; font-size: 14.5px; color: var(--text-2); }
button.on { background: var(--primary-soft); border-color: #8fcaa8; color: var(--primary-text); font-weight: 600; }
.hint { font-size: 13px; margin-left: 6px; }
</style>
