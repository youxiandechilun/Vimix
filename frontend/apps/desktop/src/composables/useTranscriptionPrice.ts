import { computed, ref, watch, type Ref } from "vue";
import { useReturnRefresh } from "@/composables/useReturnRefresh";
import { modelApi } from "@/api/modules";
import { errorMessage } from "@/api/http";
import type { KindPreference } from "@/types/api";
import { points } from "@/utils/format";

/** 在确实涉及音频时读取当前转写选择；关闭界面或更换范围会取消旧请求。 */
export function useTranscriptionPrice(enabled: Ref<boolean>) {
  const preference = ref<KindPreference | null>(null);
  const loading = ref(false);
  const error = ref("");
  const refreshVersion = ref(0);
  useReturnRefresh(() => { refreshVersion.value++; });
  watch([enabled, refreshVersion], async ([active], _previous, onCleanup) => {
    if (!active) return;
    const controller = new AbortController();
    onCleanup(() => controller.abort());
    loading.value = true;
    error.value = "";
    try {
      const preferences = await modelApi.preferences(controller.signal);
      if (!controller.signal.aborted) preference.value = preferences.find(row => row.kind === "TRANSCRIPTION") ?? null;
    } catch (cause) {
      if (!controller.signal.aborted) error.value = errorMessage(cause);
    } finally {
      if (!controller.signal.aborted) loading.value = false;
    }
  }, { immediate: true });
  const notice = computed(() => {
    if (loading.value) return "正在读取语音转写价格…";
    if (error.value) return `暂未取得语音转写价格：${error.value}。语音转写另按当前模型价格计费。`;
    if (preference.value?.status === "UNAVAILABLE") return "所选语音转写模型已不可用，请在设置中重新选择。";
    const model = preference.value?.effective;
    if (preference.value?.status === "LOCAL") return "已选择本机 Whisper；本机转写不扣积分，结果以实际识别为准。";
    if (!model) return "请先在设置中选择语音转写模型或本机 Whisper。";
    if (!model.priceReady || model.unitPriceMicro === null) return `语音转写模型「${model.displayName}」尚未配置价格，暂不可用。`;
    return `语音转写另按「${model.displayName}」每次成功 ${points(model.unitPriceMicro, 6)} 积分计费；缓存复用不重复计费。`;
  });
  const unitPriceMicro = computed(() => {
    if (loading.value || error.value || preference.value?.status === "UNAVAILABLE") return null;
    const model = preference.value?.effective;
    if (preference.value?.status === "LOCAL") return 0n;
    if (!model) return null;
    return model.priceReady && model.unitPriceMicro !== null ? BigInt(model.unitPriceMicro) : null;
  });
  return { notice, unitPriceMicro };
}
