import { computed, ref, watch } from "vue";
import { modelApi } from "@/api/modules";
import { errorMessage } from "@/api/http";
import type { KindPreference } from "@/types/api";

export interface TextModelSelectOptions {
  active: boolean;
  requiresImages?: boolean;
  disabled?: boolean;
  modelValue: number | null;
  /** 未确认提交的模型快照；读取当前偏好时不得覆盖。 */
  lockedValue?: number | null;
}

export function useTextModelSelect(props: TextModelSelectOptions, update: (value: number | null) => void) {
  const preference = ref<KindPreference | null>(null);
  const loading = ref(false);
  const saving = ref(false);
  const error = ref("");
  const locked = computed(() => props.lockedValue !== undefined && props.lockedValue !== null);
  const options = computed(() => (preference.value?.options ?? []).filter(model => !props.requiresImages || model.acceptsImages));
  const selectedId = computed(() => locked.value ? props.lockedValue ?? null : preference.value?.selectedModelId ?? null);
  const selected = computed(() => options.value.find(model => model.id === selectedId.value));
  const unavailable = computed(() => selectedId.value !== null && !selected.value);
  const unavailableName = computed(() => preference.value?.options.find(model => model.id === selectedId.value)?.displayName ?? "原模型");
  const refreshVersion = ref(0);
  watch([() => props.active, refreshVersion, () => props.lockedValue], async ([active], _previous, onCleanup) => {
    if (!active) return;
    const controller = new AbortController();
    onCleanup(() => controller.abort());
    loading.value = true;
    error.value = "";
    if (!locked.value) update(null);
    try {
      const preferences = await modelApi.preferences(controller.signal);
      if (controller.signal.aborted) return;
      preference.value = preferences.find(pref => pref.kind === "TEXT") ?? null;
      if (!locked.value) update(selected.value?.priceReady ? selected.value.id : null);
    } catch (cause) {
      if (!controller.signal.aborted) error.value = errorMessage(cause);
    } finally { if (!controller.signal.aborted) loading.value = false; }
  }, { immediate: true });

  async function change(event: Event): Promise<void> {
    if (locked.value || props.disabled) return;
    const id = Number((event.target as HTMLSelectElement).value);
    const model = options.value.find(option => option.id === id && option.priceReady);
    if (!model || saving.value) return;
    saving.value = true;
    error.value = "";
    update(null);
    try {
      const effort = preference.value?.reasoningEffort;
      preference.value = await modelApi.update("TEXT", id, effort && model.reasoningEfforts.includes(effort) ? effort : null);
      if (!locked.value) update(id);
    } catch (cause) { error.value = errorMessage(cause); }
    finally { saving.value = false; }
  }

  return { options, selectedId, selected, unavailable, unavailableName, loading, saving, error, locked, change,
    refresh: () => { refreshVersion.value++; } };
}
