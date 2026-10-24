<script setup lang="ts">
import { useReturnRefresh } from "@/composables/useReturnRefresh";
import { useTextModelSelect, type TextModelSelectOptions } from "./use-text-model-select";

const props = defineProps<TextModelSelectOptions>();
const emit = defineEmits<{ "update:modelValue": [value: number | null] }>();
const { options, selectedId, unavailable, unavailableName, loading, saving, error, locked, change, refresh } =
  useTextModelSelect(props, value => emit("update:modelValue", value));
useReturnRefresh(refresh);
</script>

<template>
  <div class="text-model-select">
    <label>文本模型
      <select class="input" :value="selectedId ?? ''" :disabled="loading || saving || disabled || locked" @change="change">
        <option value="" disabled>{{ loading ? '正在读取模型…' : '请选择文本模型' }}</option>
        <option v-if="unavailable" :value="selectedId" disabled>{{ unavailableName }}不可用{{ requiresImages ? '或不支持看图' : '' }}{{ locked ? '（本次提交模型）' : '，请重新选择' }}</option>
        <option v-for="model in options" :key="model.id" :value="model.id" :disabled="!model.priceReady">
          {{ model.displayName }}{{ model.priceReady ? '' : ' · 价格未配置' }}
        </option>
      </select>
    </label>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <p v-else-if="!loading && !options.length" class="muted">暂无{{ requiresImages ? '支持看图的' : '' }}可用文本模型，请联系管理员配置。</p>
  </div>
</template>

<style scoped>
.text-model-select { margin: 12px 0; }
label { display: flex; align-items: center; flex-wrap: wrap; gap: 12px; }
select { flex: 1; min-width: 160px; max-width: 420px; }
p { margin: 8px 0 0; font-size: 13px; }
.error { color: var(--danger); }
</style>
