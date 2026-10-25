<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from "vue";
import ModalDialog from "@/components/common/ModalDialog.vue";
import ReferenceImagePicker from "./ReferenceImagePicker.vue";
import { creativeApi } from "@/api/creative";
import { errorMessage, getToken } from "@/api/http";
import type { ImageDesign, ImageDesignReanalysis } from "@/types/creative";
const props = defineProps<{ design: ImageDesign | null }>();
const emit = defineEmits<{ close: []; saved: [design: ImageDesign]; reanalyze: [request: ImageDesignReanalysis] }>();
const title = ref(""); const headline = ref(""); const body = ref(""); const prompt = ref(""); const busy = ref(false); const error = ref(""); let version = 0;
let loadedToken: string | null = null;
const aspectRatio = ref<ImageDesign["aspectRatio"]>("1:1");
const sourceAssetIds = ref<number[]>([]);
const sourcesChanged = computed(() => props.design !== null && (sourceAssetIds.value.length !== props.design.sourceAssetIds.length || sourceAssetIds.value.some(id => !props.design?.sourceAssetIds.includes(id))));
const valid = computed(() => Boolean(title.value.trim()) && title.value.length <= 100 && headline.value.length <= 300 && body.value.length <= 1000 && Boolean(prompt.value.trim()) && prompt.value.length <= 2400 && sourceAssetIds.value.length <= 4 && (!sourcesChanged.value || sourceAssetIds.value.length > 0));
watch(() => props.design, design => { version++; loadedToken = getToken(); busy.value = false; error.value = ""; title.value = design?.title ?? ""; headline.value = design?.headline ?? ""; body.value = design?.body ?? ""; prompt.value = design?.prompt ?? ""; aspectRatio.value = design?.aspectRatio ?? "1:1"; sourceAssetIds.value = [...(design?.sourceAssetIds ?? [])]; }, { immediate: true });
onBeforeUnmount(() => { version++; });
async function save(): Promise<void> {
  const design = props.design; if (!design || busy.value || !valid.value) return;
  if (sourceAssetIds.value.length > 4) { error.value = "图片设计最多使用 4 张参考图，请移除多余参考图后再保存。"; return; }
  if (loadedToken !== getToken()) { error.value = "登录身份已变化，请重新打开图片设计"; return; }
  if (sourcesChanged.value) {
    emit("reanalyze", { sourceAssetIds: [...sourceAssetIds.value], text: `请重新分析本轮明确引用的图片，并重新设计${design.outputKind === "POSTER" ? "海报" : "商品宣传图"}。参考图已更换，旧设计中的可见特征、原图文字和推测不再作为新图的观察依据，请实际看新图重新判断。\n设计名称：${title.value.trim()}\n比例：${aspectRatio.value}\n希望保留的标题：${headline.value.trim()}\n希望保留的文案（仍需核对新商品事实）：${body.value.trim()}\n设计要求：${prompt.value.trim()}\n请先给出新的图片分析和可编辑设计，标记不确定信息，不直接生成图片或视频。` });
    emit("close"); return;
  }
  const expected = version; busy.value = true; error.value = "";
  try { const result = await creativeApi.saveDesign(design.id, { title: title.value.trim(), aspectRatio: aspectRatio.value, sourceAssetIds: sourceAssetIds.value, visibleElements: design.visibleElements, colorPalette: design.colorPalette, composition: design.composition, visibleText: design.visibleText, uncertainties: design.uncertainties, headline: headline.value.trim(), body: body.value.trim(), prompt: prompt.value.trim(), expectedPlanVersionId: design.planVersionId }); if (expected === version && loadedToken === getToken()) { emit("saved", result); emit("close"); } }
  catch (cause) { if (expected === version && loadedToken === getToken()) error.value = errorMessage(cause); } finally { if (expected === version) busy.value = false; }
}
</script>
<template>
  <ModalDialog :open="design !== null" title="编辑图片设计" :width="700" @close="!busy && emit('close')">
    <div class="form"><label>设计名称<input v-model="title" maxlength="100" :disabled="busy" /></label><label>画面比例<select v-model="aspectRatio" :disabled="busy"><option value="1:1">1:1 方图</option><option value="9:16">9:16 竖版</option><option value="16:9">16:9 横版</option></select></label><label>海报标题<input v-model="headline" maxlength="300" :disabled="busy" /></label><label>宣传文案<textarea v-model="body" rows="3" maxlength="1000" :disabled="busy" /></label><label>生成要求<textarea v-model="prompt" rows="6" maxlength="2400" :disabled="busy" /></label><details v-if="design"><summary>查看原图分析</summary><p><strong>可见特征：</strong>{{ design.visibleElements.join('；') }}</p><p><strong>原图文字：</strong>{{ design.visibleText.join('；') }}</p><p><strong>构图：</strong>{{ design.composition }}</p><p><strong>不确定信息：</strong>{{ design.uncertainties.join('；') || '无补充' }}</p></details></div>
    <ReferenceImagePicker v-model="sourceAssetIds" :disabled="busy" :max="4" hint="更换后需要重新分析图片，将回到对话准备草稿，由你点击发送后才调用模型。" />
    <p v-if="sourcesChanged" class="muted" role="status">参考图已更换。下一步会把新图和当前设计要求带入对话，不保存旧图分析，也不自动调用模型。</p>
    <p v-if="error" class="error" role="alert">{{ error }}</p><template #footer><button type="button" class="btn" :disabled="busy" @click="emit('close')">取消</button><button type="button" class="btn primary" :disabled="busy || !valid" @click="save">{{ busy ? '保存中…' : sourcesChanged ? '重新分析并设计' : '保存新一版设计' }}</button></template>
  </ModalDialog>
</template>
<style scoped>
.form, label { display: flex; flex-direction: column; gap: 8px; }.form { gap: 16px; }label { font-size: 14px; }input, textarea { width: 100%; padding: 10px; border: 1px solid var(--border); border-radius: 8px; background: var(--surface); color: var(--text); font: inherit; line-height: 1.6; }textarea { resize: vertical; }details { font-size: 13px; line-height: 1.6; }summary { cursor: pointer; }.error { color: var(--danger); }
</style>
