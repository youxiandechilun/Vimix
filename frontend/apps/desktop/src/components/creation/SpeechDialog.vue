<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from "vue";
import ModalDialog from "@/components/common/ModalDialog.vue";
import { projectAudioApi } from "@/api/project-audio";
import { modelApi } from "@/api/modules";
import { errorMessage, getToken, newKey } from "@/api/http";
import { points } from "@/utils/format";
import type { SpeechOptions, SpeechQuote, SpeechRequest } from "@/types/project-audio";

const props = defineProps<{ open: boolean; projectId: number; initialText?: string }>();
const emit = defineEmits<{ close: []; submitted: [] }>();
const options = ref<SpeechOptions | null>(null);
const text = ref(""); const modelId = ref<number | null>(null); const voice = ref("alloy"); const speed = ref(1);
const quote = ref<SpeechQuote | null>(null); const error = ref(""); const busy = ref(false); const loading = ref(false);
let version = 0; let key = newKey(); let loadedToken: string | null = null;
const valid = computed(() => options.value !== null && options.value.models.some(model => model.id === modelId.value && model.priceReady) && Boolean(text.value.trim()) && text.value.length <= (options.value?.maxCharacters ?? 4096)
  && Boolean(voice.value.trim()) && speed.value >= .25 && speed.value <= 4);
watch(() => [props.open, props.projectId], async () => {
  const expected = ++version; options.value = null; modelId.value = null; error.value = ""; quote.value = null; busy.value = false; loading.value = false;
  const token = getToken(); loadedToken = token;
  if (!props.open) return;
  text.value = props.initialText ?? ""; key = newKey(); loading.value = true;
  try { const [result, preferences] = await Promise.all([projectAudioApi.speechOptions(props.projectId), modelApi.preferences()]); if (expected === version && token === getToken()) { options.value = result; const selected = preferences.find(item => item.kind === "SPEECH")?.selectedModelId; modelId.value = result.models.some(item => item.id === selected && item.priceReady) ? selected ?? null : null; } }
  catch (cause) { if (expected === version && token === getToken()) error.value = errorMessage(cause); }
  finally { if (expected === version) loading.value = false; }
}, { immediate: true });
watch([text, modelId, voice, speed], () => { quote.value = null; key = newKey(); });
onBeforeUnmount(() => { version++; });
async function submit(): Promise<void> {
  if (!valid.value || busy.value || modelId.value === null) return;
  if (loadedToken !== getToken()) { quote.value = null; error.value = "登录身份已变化，请重新打开配音窗口"; return; }
  const expected = version; const body: SpeechRequest = { modelId: modelId.value, text: text.value.trim(), voice: voice.value.trim(), speed: speed.value };
  busy.value = true; error.value = "";
  try {
    if (!quote.value) { const result = await projectAudioApi.speechQuote(props.projectId, body); if (expected === version && loadedToken === getToken()) quote.value = result; }
    else { await projectAudioApi.speech(props.projectId, { ...body, quote: quote.value, idempotencyKey: key }); if (expected === version && loadedToken === getToken()) { emit("submitted"); emit("close"); } }
  } catch (cause) { if (expected === version && loadedToken === getToken()) error.value = errorMessage(cause); }
  finally { if (expected === version) busy.value = false; }
}
</script>

<template>
  <ModalDialog :open="open" title="生成口播配音" :width="640" @close="!busy && emit('close')">
    <p v-if="loading" role="status">正在读取可用配音模型…</p>
    <div v-else class="speech-form">
      <label>口播文案<textarea v-model="text" rows="6" :maxlength="options?.maxCharacters ?? 4096" :disabled="busy" placeholder="输入已经确认的口播文案" /></label>
      <label>配音模型<select v-model="modelId" :disabled="busy"><option :value="null">请选择模型</option><option v-for="model in options?.models ?? []" :key="model.id" :value="model.id" :disabled="!model.priceReady">{{ model.displayName }}{{ model.priceReady ? '' : '（暂不可用）' }}</option></select></label>
      <div class="row"><label>音色<input v-model="voice" list="speech-voices" maxlength="80" :disabled="busy" /><datalist id="speech-voices"><option v-for="item in options?.voices ?? []" :key="item" :value="item" /></datalist></label><label>语速<input v-model.number="speed" type="number" min="0.25" max="4" step="0.05" :disabled="busy" /></label></div>
      <p v-if="!options?.models.length && !error" class="muted">暂无可用的口播配音模型，请联系管理员启用。</p>
      <p v-if="quote" class="quote" aria-live="polite">{{ quote.displayName }} · {{ quote.characters }} 字符 · 本次最多 {{ points(quote.maxMicro) }} 积分。生成完成后可试听，再加入口播音轨。</p>
    </div>
    <p v-if="error" class="error" role="alert">{{ error }}</p>
    <template #footer><button type="button" class="btn" :disabled="busy" @click="emit('close')">取消</button><button type="button" class="btn primary" :disabled="!valid || busy || loading" @click="submit">{{ busy ? '提交中…' : quote ? '确认费用并生成配音' : '查看配音费用' }}</button></template>
  </ModalDialog>
</template>

<style scoped>
.speech-form, label { display: flex; flex-direction: column; gap: 8px; }
.speech-form { gap: 16px; } label { min-width: 0; font-size: 14px; }
textarea, input, select { width: 100%; border: 1px solid var(--border); border-radius: 8px; padding: 10px; color: var(--text); background: var(--surface); font: inherit; }
textarea { resize: vertical; line-height: 1.6; } .row { display: grid; grid-template-columns: 1fr 1fr; gap: 12px; }
.quote { line-height: 1.6; padding-block: 12px; border-top: 1px solid var(--border); } .error { color: var(--danger); }
</style>
