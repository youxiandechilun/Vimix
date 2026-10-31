<script setup lang="ts">
import { computed, ref } from "vue";
import FrameThumbnail from "@/components/common/FrameThumbnail.vue";
import type { FramePreview } from "@/composables/useFrames";
import type { AnalysisReport } from "@/types/content";
import { duration } from "@/utils/format";
import { analysisShotRows } from "./analysis-presentation";

const props = defineProps<{ report: AnalysisReport; preview: (sec: number | null) => FramePreview; playable: boolean }>();
const emit = defineEmits<{ seek: [seconds: number] }>();
const onlyIncomplete = ref(false);
const rows = computed(() => analysisShotRows(props.report));
const described = computed(() => rows.value.filter(row => row.described).length);
const visible = computed(() => onlyIncomplete.value ? rows.value.filter(row => !row.described) : rows.value);
function seek(sec: number | null): void {
  if (props.playable && sec !== null && Number.isFinite(sec) && sec >= 0) emit("seek", sec);
}
</script>

<template>
  <section class="shot-breakdown" aria-label="逐镜画面与口播拆解">
    <div class="shot-summary">
      <div><strong>{{ rows.length }} 个镜头</strong><span>已描述 {{ described }} / {{ rows.length }}</span>
        <span v-if="report.visualCoverage">画面取证 {{ report.visualCoverage.sampledShots }} / {{ report.visualCoverage.totalShots }}</span>
        <span v-else>旧版未记录逐镜取证范围</span></div>
      <label v-if="described < rows.length"><input v-model="onlyIncomplete" type="checkbox" /> 只看未完成</label>
    </div>
    <p v-if="described < rows.length" class="coverage-note" role="status">{{ rows.length - described }} 个镜头尚无画面描述，可重新分析补全。下方口播按实际转写时间匹配。</p>
    <p v-if="!rows.length" class="coverage-note">本版报告没有镜头拆解。</p>
    <article v-for="row in visible" :key="row.index" class="shot-card" :class="{ incomplete: !row.described }">
      <header>
        <span class="shot-number">{{ String(row.index + 1).padStart(2, '0') }}</span>
        <button type="button" class="shot-time" :disabled="!playable || row.shot.startSec === null"
          :aria-label="`定位到镜头 ${row.index + 1}`" @click="seek(row.shot.startSec)">
          {{ row.shot.startSec === null ? '时间未提供' : duration(row.shot.startSec * 1000) }}–{{ row.shot.endSec === null ? '时间未提供' : duration(row.shot.endSec * 1000) }}
        </button>
        <small v-if="row.shot.startSec !== null && row.shot.endSec !== null">{{ Math.max(0, row.shot.endSec - row.shot.startSec).toFixed(1) }} 秒</small>
        <span class="shot-state">{{ row.described ? row.evidenceAt === null ? '已有描述 · 取证时刻未记录' : '画面已拆解' : '待补全画面' }}</span>
      </header>
      <div class="shot-body">
        <div v-if="playable && row.previewAt !== null" class="shot-image">
          <FrameThumbnail :frame="preview(row.previewAt)" :label="`镜头 ${row.index + 1} 预览`" />
          <span>{{ row.evidenceAt === null ? '视频预览' : '分析证据帧' }}</span>
        </div>
        <div class="shot-content">
          <dl v-if="row.fields.length" class="visual-fields"><div v-for="[label, value] in row.fields" :key="label"><dt>{{ label }}</dt><dd>{{ value }}</dd></div></dl>
          <p v-if="!row.described" class="missing-visual">本版仅记录了镜头时间，尚未完成画面拆解。</p>
          <div v-if="row.shot.subtitle" class="shot-copy"><small>{{ row.evidenceAt === null ? '原报告文字（来源未标注）' : '画面字幕' }}</small><p>{{ row.shot.subtitle }}</p></div>
          <div class="shot-copy transcript"><small>对应口播 · 语音转写</small><p>{{ row.transcript || '该时段暂无可匹配的转写文字' }}</p></div>
        </div>
      </div>
    </article>
  </section>
</template>

<style scoped>
.shot-summary { display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap; margin-bottom: 12px; }
.shot-summary > div { display: flex; flex-wrap: wrap; gap: 8px 16px; align-items: baseline; }
.shot-summary span, .shot-summary label { color: var(--muted); font-size: 12px; }
.shot-summary label { display: flex; align-items: center; gap: 5px; white-space: nowrap; cursor: pointer; }
.shot-summary input { accent-color: var(--primary); }
.coverage-note { color: var(--muted); font-size: 13px; line-height: 1.7; margin: 0 0 14px; }
.shot-card { border: 1px solid var(--border); border-radius: 10px; margin: 0 0 14px; overflow: hidden; }
.shot-card header { display: flex; align-items: center; flex-wrap: wrap; gap: 9px; padding: 10px 12px; border-bottom: 1px solid var(--border); background: var(--surface-muted); }
.shot-number { font-size: 12px; font-variant-numeric: tabular-nums; color: var(--muted); }
.shot-time { padding: 0; color: var(--text); background: none; border: none; font-size: 13px; font-weight: 600; font-variant-numeric: tabular-nums; }
.shot-time:not(:disabled):hover { text-decoration: underline; }
.shot-time:disabled { cursor: default; opacity: 1; }
.shot-time:focus-visible { outline: 2px solid var(--primary); outline-offset: 3px; }
header > small { color: var(--muted); font-size: 12px; }
.shot-state { margin-left: auto; font-size: 11px; color: var(--muted); }
.incomplete .shot-state { color: var(--warning); }
.shot-body { display: flex; align-items: flex-start; gap: 12px; padding: 12px; }
.shot-image { position: relative; width: 124px; height: 92px; flex: none; overflow: hidden; border-radius: 6px; background: var(--surface-muted); }
.shot-image > span { position: absolute; bottom: 3px; left: 4px; padding: 1px 5px; border-radius: 3px; color: #fff; background: #000a; font-size: 10px; pointer-events: none; }
.shot-content { flex: 1; min-width: 0; }
.visual-fields { margin: 0; display: grid; gap: 8px; }
.visual-fields > div { display: grid; grid-template-columns: 72px minmax(0, 1fr); gap: 8px; }
dt, .shot-copy small { font-size: 12px; color: var(--muted); }
dd, .shot-copy p { margin: 0; font-size: 13px; line-height: 1.7; color: var(--text-2); overflow-wrap: anywhere; white-space: pre-wrap; }
.missing-visual { color: var(--muted); font-size: 13px; margin: 0; line-height: 1.7; }
.shot-copy { margin-top: 10px; }
.shot-copy p { margin-top: 3px; }
.transcript { padding-top: 8px; border-top: 1px solid var(--border); }
@media (max-width: 1250px) { .shot-body { flex-direction: column; } .shot-image { width: 150px; height: 100px; } .shot-content { width: 100%; } }
</style>
