<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { useReturnRefresh } from "@/composables/useReturnRefresh";
import { modelApi } from "@/api/modules";
import { errorMessage } from "@/api/http";
import type { KindPreference } from "@/types/api";

const props = defineProps<{ active: boolean; requiresImages?: boolean; disabled?: boolean; modelValue: number | null }>();
const emit = defineEmits<{ "update:modelValue": [value: number | null] }>();
const preference = ref<KindPreference | null>(null);
const loading = ref(false);
const saving = ref(false);
const error = ref("");
const options = computed(() => (preference.value?.options ?? []).filter(model => !props.requiresImages || model.acceptsImages));
const selectedId = computed(() => preference.value?.selectedModelId ?? null);
const selected = computed(() => options.value.find(model => model.id === selectedId.value));
const unavailable = computed(() => selectedId.value !== null && !selected.value);
const refreshVersion = ref(0);
useReturnRefresh(() => { refreshVersion.value++; });
watch([() => props.active, refreshVersion], async ([active], _previous, onCleanup) => {
  if (!active) return;
  const controller = new AbortController();
  onCleanup(() => controller.abort());
  loading.value = true;
  error.value = "";
  emit("update:modelValue", null);
  try {
    const preferences = await modelApi.preferences(controller.signal);
    if (controller.signal.aborted) return;
    preference.value = preferences.find(pref => pref.kind === "TEXT") ?? null;
    emit("update:modelValue", selected.value?.priceReady ? selected.value.id : null);
  } catch (cause) {
    if (!controller.signal.aborted) error.value = errorMessage(cause);
  } finally { if (!controller.signal.aborted) loading.value = false; }
}, { immediate: true });
async function change(event: Event): Promise<void> {
  const id = Number((event.target as HTMLSelectElement).value);
  const model = options.value.find(option => option.id === id && option.priceReady);
  if (!model || saving.value) return;
  saving.value = true;
  error.value = "";
  emit("update:modelValue", null);
  try {
    const effort = preference.value?.reasoningEffort;
    preference.value = await modelApi.update("TEXT", id, effort && model.reasoningEfforts.includes(effort) ? effort : null);
    emit("update:modelValue", id);
  } catch (cause) { error.value = errorMessage(cause); }
  finally { saving.value = false; }
}
</script>

<template>
  <div class="text-model-select">
    <label>文本模型
      <select class="input" :value="selectedId ?? ''" :disabled="loading || saving || disabled" @change="change">
        <option value="" disabled>{{ loading ? '正在读取模型…' : '请选择文本模型' }}</option>
        <option v-if="unavailable" :value="selectedId" disabled>原模型不可用{{ requiresImages ? '或不支持看图' : '' }}，请重新选择</option>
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
