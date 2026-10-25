<script setup lang="ts">
import { ref, watch } from 'vue';
import type { CreatorTranscript, Selection } from '@/types/content';
import TranscriptPreviewDialog from './TranscriptPreviewDialog.vue';

const props = defineProps<{ transcripts: CreatorTranscript[]; selections: Selection[]; busy?: boolean }>();
const emit = defineEmits<{ toggle: [analysisId: number, selected: boolean] }>();
const preview = ref<CreatorTranscript | null>(null);
const selected = (id: number): boolean => props.selections.some(row => row.itemType === 'ANALYSIS' && row.itemId === id);
function toggle(id: number): void { if (!props.busy) emit('toggle', id, !selected(id)); }
watch(() => props.transcripts, () => { preview.value = null; });
</script>

<template>
  <div v-if="!transcripts.length" class="empty transcript-empty">暂无已转写的视频文案</div>
  <article v-for="row in transcripts" :key="row.analysisId" class="transcript-item">
    <div class="source"><h3>{{ row.title || '未命名视频' }}</h3><span>分析 v{{ row.versionNo }}</span></div>
    <p class="excerpt">{{ row.text }}</p>
    <div class="actions">
      <button type="button" class="link-btn" @click="preview = row">查看全文</button>
      <button type="button" class="add" :class="{ on: selected(row.analysisId) }" :disabled="busy" :aria-pressed="selected(row.analysisId)" :aria-label="`${selected(row.analysisId) ? '移除' : '选用'}视频文案：${row.title || '未命名视频'}`" @click="toggle(row.analysisId)">{{ selected(row.analysisId) ? '移除' : '选用' }}</button>
    </div>
  </article>
  <TranscriptPreviewDialog :transcript="preview" @close="preview = null" />
</template>

<style scoped>
.transcript-item { padding: 12px 0; border-bottom: 1px solid var(--border); }
.transcript-item:last-of-type { border-bottom: 0; }
.source { display: flex; align-items: baseline; gap: 8px; }
.source h3 { flex: 1; min-width: 0; margin: 0; font-size: 13.5px; line-height: 1.5; font-weight: 500; overflow-wrap: anywhere; }
.source span { flex: none; color: var(--muted); font-size: 12px; }
.excerpt { margin: 6px 0 10px; font-size: 14px; line-height: 1.7; color: var(--text-2); white-space: pre-line; overflow-wrap: anywhere; display: -webkit-box; -webkit-line-clamp: 3; -webkit-box-orient: vertical; overflow: hidden; }
.actions { display: flex; align-items: center; justify-content: space-between; gap: 10px; font-size: 13px; }
.add { height: 32px; padding: 0 12px; border-radius: 8px; border: 1px solid var(--border); background: var(--surface); font-size: 13px; }
.add.on { background: var(--primary-soft); border-color: var(--primary-soft); color: var(--primary-text); }
.transcript-empty { padding: 24px 8px; font-size: 13.5px; }
</style>
