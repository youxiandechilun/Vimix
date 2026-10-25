<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from "vue";
import ModalDialog from "@/components/common/ModalDialog.vue";
import ReferenceImagePicker from "@/components/creation/ReferenceImagePicker.vue";
import { workbenchApi } from "@/api/modules";
import { errorMessage, getToken, newKey } from "@/api/http";
import { points } from "@/utils/format";
import type { ModelOption } from "@/types/api";
import type { CandidateView, Quote } from "@/types/content";

const props = defineProps<{ open: boolean; candidate: CandidateView | null; mode: "modify" | "optimize";
  projectId: number | null; ownerId: number | null; textModel: ModelOption | null; effort: string | null }>();
const emit = defineEmits<{ close: []; submitted: [] }>();
const prompt = ref("");
const feedback = ref("");
const referenceAssetIds = ref<number[]>([]);
const quote = ref<Quote | null>(null);
const loading = ref(false);
const busy = ref(false);
const error = ref("");
const attempts = new Map<string, string>();
let generation = 0;
let controller: AbortController | null = null;
let loadedToken: string | null = null;
const optimizing = computed(() => props.mode === "optimize");
const modelError = computed(() => !optimizing.value ? "" : !props.textModel?.priceReady ? "请先选择一个可用的文字模型"
  : !props.textModel.acceptsImages ? "当前文字模型不支持看图，请在输入框选择支持图片的文字模型后优化。" : "");
const valid = computed(() => Boolean(prompt.value.trim()) && prompt.value.length <= 4000 && referenceAssetIds.value.length <= 3 && (!optimizing.value || Boolean(feedback.value.trim())));

watch(() => [props.open, props.candidate?.id, props.mode, props.projectId, props.ownerId], async () => {
  const version = ++generation;
  const token = getToken(); loadedToken = token;
  controller?.abort();
  quote.value = null; error.value = ""; busy.value = false; loading.value = false;
  if (!props.open || !props.candidate) return;
  prompt.value = ""; feedback.value = ""; referenceAssetIds.value = [];
  const abort = new AbortController(); controller = abort;
  loading.value = true;
  try {
    const context = await workbenchApi.imageEditContext(props.candidate.id, abort.signal);
    if (version === generation && token === getToken()) prompt.value = context.prompt;
  } catch (cause) { if (version === generation && !abort.signal.aborted) error.value = errorMessage(cause); }
  finally { if (version === generation) loading.value = false; }
}, { immediate: true });
watch([prompt, feedback, referenceAssetIds], () => { quote.value = null; error.value = ""; });
onBeforeUnmount(() => { generation++; controller?.abort(); });

function close(): void { if (!busy.value) emit("close"); }
function keyFor(value: string): string {
  const old = attempts.get(value);
  if (old) return old;
  const key = newKey(); attempts.set(value, key); return key;
}

async function submit(): Promise<void> {
  const candidate = props.candidate;
  const pid = props.projectId;
  if (!candidate || !pid || busy.value || loading.value || !valid.value || modelError.value) return;
  if (loadedToken !== getToken()) { quote.value = null; error.value = "登录身份已变化，请重新打开图片修改窗口"; return; }
  const version = generation;
  const current = () => version === generation && loadedToken === getToken();
  const content = prompt.value.trim();
  busy.value = true; error.value = "";
  try {
    if (optimizing.value) {
      const body = { text: `请优化图片 #${candidate.id} 对应的镜头方案。\n修改意见：${feedback.value.trim()}\n期望画面描述：${content}`,
        textModelId: props.textModel?.id ?? null, reasoningEffort: props.effort, maxPoints: 20, candidateId: candidate.id };
      const identity = JSON.stringify([props.ownerId, pid, "optimize", body]);
      await workbenchApi.send(pid, { ...body, clientMessageId: keyFor(identity) });
      if (!current()) return;
      attempts.delete(identity); emit("submitted"); emit("close");
    } else if (!quote.value) {
      const result = await workbenchApi.imageQuote(candidate.id, content, referenceAssetIds.value);
      if (current()) quote.value = result;
    } else {
      const imageModelId = quote.value.lines.find(line => line.kind === "IMAGE")?.modelId;
      const identity = JSON.stringify([props.ownerId, pid, "modify", candidate.id, content, quote.value.totalMicro, imageModelId, referenceAssetIds.value]);
      await workbenchApi.imageRedo(candidate.id, content, keyFor(identity), quote.value.totalMicro, imageModelId, referenceAssetIds.value);
      if (!current()) return;
      attempts.delete(identity); emit("submitted"); emit("close");
    }
  } catch (cause) { if (current()) error.value = errorMessage(cause); }
  finally { if (current()) busy.value = false; }
}
</script>

<template>
  <ModalDialog :open="open" :title="optimizing ? '优化这张图片的方案' : '修改这张图片'" :width="720" @close="close">
    <div v-if="candidate" class="target">
      <img v-if="candidate.url" :src="candidate.url" :alt="candidate.title" />
      <div><strong>{{ candidate.title }}</strong><p class="muted">镜头 {{ candidate.shotNo ?? '—' }} · 图片 #{{ candidate.id }}</p>
        <p>{{ optimizing ? '根据这张图和你的反馈优化方案，回复会显示在原对话中。' : '以这张图片为输入，仅重绘一张新图，原图会保留。' }}</p></div>
    </div>
    <p v-if="loading" role="status">正在读取这张图片的画面描述…</p>
    <template v-else>
      <label class="field"><span>画面描述</span><textarea v-model="prompt" rows="6" maxlength="4000" :disabled="busy" /></label>
      <ReferenceImagePicker v-if="!optimizing" v-model="referenceAssetIds" :disabled="busy" :max="3" hint="原图和这些参考图一起交给图片模型，总共最多 4 张。" />
      <label v-if="optimizing" class="field"><span>希望优化什么</span><textarea v-model="feedback" rows="3" maxlength="1200" :disabled="busy" placeholder="例如：人物保持不变，把背景换成明亮的室内，调整构图。" /></label>
      <p v-if="optimizing" class="muted">{{ textModel?.displayName ?? '未选择文字模型' }} · 仅优化方案；新图片和视频仍需确认后生成。</p>
    </template>
    <div v-if="quote" class="quote" aria-live="polite">
      <div v-for="line in quote.lines" :key="line.modelId"><strong>{{ line.modelName }}</strong> · {{ line.units }} 张 · {{ points(line.subtotalMicro) }} 积分</div>
      <p>本次预占 {{ points(quote.totalMicro) }} 积分，可用 {{ points(quote.availableMicro) }} 积分。按成功交付结算。</p>
      <p v-for="blocker in quote.blockers" :key="blocker" class="error">{{ blocker }}</p>
    </div>
    <p v-if="error || modelError" class="error" role="alert">{{ error || modelError }}</p>
    <template #footer>
      <button type="button" class="btn" :disabled="busy" @click="close">取消</button>
      <button type="button" class="btn primary" :disabled="busy || loading || !valid || Boolean(modelError) || Boolean(quote?.blockers.length)" @click="submit">
        {{ busy ? '正在提交…' : optimizing ? '提交优化' : quote ? '确认重绘这张图片' : '查看单张重绘报价' }}
      </button>
    </template>
  </ModalDialog>
</template>

<style scoped>
.target { display: flex; align-items: center; gap: 16px; margin-bottom: 18px; }
.target img { width: 112px; max-height: 140px; object-fit: contain; flex: none; }
.target div { min-width: 0; overflow-wrap: anywhere; }
.target p { margin: 6px 0; font-size: 14px; line-height: 1.6; }
.field { display: flex; flex-direction: column; gap: 8px; margin-block: 14px; font-size: 14px; }
textarea { width: 100%; resize: vertical; min-height: 88px; padding: 10px 12px; border: 1px solid var(--border); border-radius: 8px; color: var(--text); background: var(--surface); font: inherit; line-height: 1.6; }
.quote { border-top: 1px solid var(--border); margin-top: 16px; padding-top: 16px; font-size: 14px; line-height: 1.7; }
.error { color: var(--danger); overflow-wrap: anywhere; }
@media (max-width: 520px) { .target { align-items: flex-start; gap: 10px; } .target img { width: 72px; } }
</style>
