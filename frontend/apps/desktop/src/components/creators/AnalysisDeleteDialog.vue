<script setup lang="ts">
import ModalDialog from "@/components/common/ModalDialog.vue";
import VIcon from "@/components/common/VIcon.vue";
import type { AnalysisDeleteTarget } from "./use-analysis-deletion";

const props = defineProps<{ target: AnalysisDeleteTarget | null; busy: boolean; error: string | null }>();
const emit = defineEmits<{ close: []; confirm: [] }>();
function close(): void { if (!props.busy) emit("close"); }
</script>

<template>
  <ModalDialog :open="target !== null" :title="target?.version ? '删除这个分析版本？' : '删除视频分析报告？'" :width="480" @close="close">
    <div v-if="target" class="delete-report" :aria-busy="busy">
      <div class="report-object"><span class="report-icon"><VIcon name="file" :size="20" /></span><div><strong>{{ target.title }}</strong><span>{{ target.version ? `分析版本 v${target.version.number}` : '该视频的全部分析版本' }}</span></div></div>
      <p>{{ target.version ? '删除后，这个版本将从分析报告中移除，其他版本保留。' : '删除后，该视频的分析报告和文案将从资料库中移除，可以重新发起分析。' }}</p>
      <p class="muted">原视频、历史任务与账单保留；已有创作和规则使用的分析依据不受影响。</p>
      <p v-if="error" class="delete-error" role="alert"><VIcon name="alert" :size="16" />{{ error }}</p>
    </div>
    <template #footer>
      <button type="button" class="btn" :disabled="busy" @click="close">取消</button>
      <button type="button" class="btn danger" :disabled="busy || !target" @click="!busy && emit('confirm')">{{ busy ? '删除中…' : '确认删除' }}</button>
    </template>
  </ModalDialog>
</template>

<style scoped>
.delete-report { color: var(--text-2); font-size: 14px; line-height: 1.7; }
.report-object { display: flex; align-items: flex-start; gap: 12px; padding: 12px; margin-bottom: 16px; background: var(--surface-muted); border-radius: 10px; }
.report-icon { display: grid; place-items: center; width: 36px; height: 36px; flex: none; border-radius: 8px; background: var(--surface); color: var(--muted); }
.report-object strong { display: -webkit-box; -webkit-line-clamp: 3; -webkit-box-orient: vertical; overflow: hidden; overflow-wrap: anywhere; color: var(--text); font-weight: 500; }
.report-object span:not(.report-icon) { display: block; margin-top: 4px; color: var(--muted); font-size: 12px; }
.delete-report p { margin: 10px 0 0; }
.delete-error { display: flex; align-items: flex-start; gap: 8px; color: var(--danger); }
.delete-error :deep(svg) { flex: none; margin-top: 4px; }
</style>
