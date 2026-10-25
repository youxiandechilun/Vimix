<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from "vue";
import ModalDialog from "@/components/common/ModalDialog.vue";
import CandidateTile from "@/components/workbench/CandidateTile.vue";
import ImageDesignCard from "./ImageDesignCard.vue";
import { creativeApi } from "@/api/creative";
import { canvasCandidate } from "@/components/canvas/creative-resources";
import { errorMessage, getToken } from "@/api/http";
import type { CreativeHistory, CreativeHistoryKind, ImageDesign } from "@/types/creative";
import type { CandidateView } from "@/types/content";
const props = withDefaults(defineProps<{ open: boolean; projectId: number; busyIds?: number[] }>(), { busyIds: () => [] });
const emit = defineEmits<{ close: []; candidate: [candidate: CandidateView]; copy: [value: { content: string }]; modify: [candidate: CandidateView]; design: [design: ImageDesign]; referenceDesign: [design: ImageDesign]; generate: [planId: number]; save: [candidate: CandidateView]; discard: [candidate: CandidateView]; addAudio: [candidate: CandidateView] }>();
const kind = ref<CreativeHistoryKind>("CANDIDATE"); const page = ref(1); const history = ref<CreativeHistory | null>(null); const loading = ref(false); const error = ref(""); const retry = ref(0);
let version = 0; let controller: AbortController | null = null;
const kinds: { value: CreativeHistoryKind; label: string }[] = [{ value: "CANDIDATE", label: "生成结果" }, { value: "COPY", label: "对话文本" }, { value: "DESIGN", label: "图片设计" }];
watch([() => props.open, () => props.projectId, kind, page, retry], async () => {
  const expected = ++version; controller?.abort(); history.value = null; error.value = ""; loading.value = false;
  if (!props.open) return;
  const abort = new AbortController(); controller = abort; const token = getToken(); loading.value = true;
  try { const result = await creativeApi.history(props.projectId, kind.value, page.value, abort.signal); if (expected === version && token === getToken()) history.value = result; }
  catch (cause) { if (expected === version && !abort.signal.aborted && token === getToken()) error.value = errorMessage(cause); }
  finally { if (expected === version) loading.value = false; }
}, { immediate: true });
function changeKind(event: Event): void { const value = (event.target as HTMLSelectElement).value; if (value === "CANDIDATE" || value === "COPY" || value === "DESIGN") { kind.value = value; page.value = 1; } }
onBeforeUnmount(() => { version++; controller?.abort(); });
defineExpose({ reload: () => { retry.value++; } });
</script>
<template>
  <ModalDialog :open="open" title="全部创作记录" :width="840" @close="emit('close')">
    <label class="kind">记录类型<select :value="kind" @change="changeKind"><option v-for="item in kinds" :key="item.value" :value="item.value">{{ item.label }}</option></select></label>
    <p v-if="loading" role="status">正在读取创作记录…</p><p v-if="error" class="error" role="alert">{{ error }}<button type="button" class="btn ghost sm" @click="retry++">重试</button></p>
    <div v-if="history" class="records">
      <CandidateTile v-for="row in history.candidates" :key="row.candidateId" :candidate="canvasCandidate(row)" :busy="busyIds.includes(row.candidateId)" :allow-video-select="false" @reference="emit('candidate', canvasCandidate(row))" @modify="emit('modify', canvasCandidate(row))" @optimize="emit('candidate', canvasCandidate(row))" @save="emit('save', canvasCandidate(row))" @discard="emit('discard', canvasCandidate(row))" @add-audio="emit('addAudio', canvasCandidate(row))" />
      <article v-for="copy in history.copyBlocks" :key="copy.messageId" class="copy"><strong>{{ copy.title }}</strong><p>{{ copy.text }}</p><button type="button" class="btn ghost sm" @click="emit('copy', { content: copy.text })">引用到对话</button></article>
      <ImageDesignCard v-for="design in history.designs" :key="design.id" :design="design" @edit="emit('design', design)" @generate="emit('generate', design.planVersionId)" @reference="emit('referenceDesign', design)" />
      <p v-if="!history.total" class="muted">还没有这类创作记录。</p>
    </div>
    <template #footer><span v-if="history" class="count">共 {{ history.total }} 条 · 第 {{ page }} / {{ Math.max(1, Math.ceil(history.total / history.pageSize)) }} 页</span><button type="button" class="btn" :disabled="loading || page <= 1" @click="page--">上一页</button><button type="button" class="btn" :disabled="loading || !history || page * history.pageSize >= history.total" @click="page++">下一页</button></template>
  </ModalDialog>
</template>
<style scoped>
.kind { display: flex; gap: 12px; align-items: center; font-size: 14px; margin-bottom: 16px; }select { padding: 8px; background: var(--surface); border: 1px solid var(--border); border-radius: 7px; color: var(--text); }.records { display: flex; gap: 14px; flex-wrap: wrap; align-items: flex-start; }.copy, .records :deep(.design-card) { width: 100%; border: 1px solid var(--border); border-radius: 10px; padding: 14px; }.copy p { white-space: pre-wrap; line-height: 1.6; font-size: 14px; max-height: 300px; overflow: auto; overscroll-behavior: contain; }.count { margin-inline-end: auto; font-size: 12px; color: var(--muted); align-self: center; }.error { color: var(--danger); }
</style>
