<script setup lang="ts">
import { ref, watch } from 'vue';
import ModalDialog from '@/components/common/ModalDialog.vue';
import { referenceApi } from '@/api/modules';
import { errorMessage } from '@/api/http';
import type { CreatorTranscript } from '@/types/content';
import { asrTranscriptText } from './transcript-text';

const props = defineProps<{ transcript: CreatorTranscript | null }>();
defineEmits<{ close: [] }>();
const text = ref('');
const loading = ref(false);
const error = ref('');
watch(() => props.transcript, async (transcript, _previous, onCleanup) => {
  let active = true;
  onCleanup(() => { active = false; });
  text.value = transcript?.text ?? '';
  error.value = '';
  loading.value = Boolean(transcript?.truncated);
  if (!transcript?.truncated) return;
  try {
    const detail = await referenceApi.analysis(transcript.analysisId);
    if (!active) return;
    if (detail.row.id !== transcript.analysisId || detail.row.referenceVideoId !== transcript.referenceVideoId) throw new Error('分析版本与该视频不匹配，请重新打开');
    const fullText = asrTranscriptText(detail.report);
    if (!fullText) throw new Error('该分析版本没有可用的语音转写文字');
    text.value = fullText;
  } catch (cause: unknown) {
    if (active) error.value = errorMessage(cause);
  } finally { if (active) loading.value = false; }
}, { immediate: true });
</script>

<template>
  <ModalDialog :open="transcript !== null" title="视频文案" :width="680" @close="$emit('close')">
    <template v-if="transcript">
      <p class="source"><strong>{{ transcript.title || '未命名视频' }}</strong><span>分析 v{{ transcript.versionNo }}</span></p>
      <p v-if="loading" class="muted" role="status">正在读取完整转写…</p>
      <p v-if="error" class="failure" role="alert">{{ error }}，当前仅展示已取得的部分文案。</p>
      <p class="transcript-body">{{ text }}</p>
    </template>
    <template #footer>
      <RouterLink v-if="transcript" class="btn" :to="{ path: `/references/${transcript.referenceVideoId}/analysis`, query: { version: transcript.analysisId } }">查看分析报告</RouterLink>
      <button type="button" class="btn primary" @click="$emit('close')">关闭</button>
    </template>
  </ModalDialog>
</template>

<style scoped>
.source { display: flex; align-items: baseline; flex-wrap: wrap; gap: 8px 12px; margin: 0 0 18px; }
.source strong { font-size: 15px; font-weight: 500; overflow-wrap: anywhere; }
.source span { color: var(--muted); font-size: 13px; }
.transcript-body { margin: 0; font-size: 15px; line-height: 1.8; white-space: pre-wrap; overflow-wrap: anywhere; }
.failure { color: var(--danger); font-size: 13px; }
</style>
