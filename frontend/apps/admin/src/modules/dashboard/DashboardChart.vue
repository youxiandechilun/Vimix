<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, useId, watch } from "vue";
import type { ECharts } from "echarts/core";
import type { EChartsOption } from "echarts";
import { loadChartEngine } from "./chart-engine";
import ChartDataDialog from "./ChartDataDialog.vue";

interface AccessibleRow { label: string; value: string }
const props = withDefaults(defineProps<{
  title: string;
  option: EChartsOption;
  empty?: boolean;
  emptyText?: string;
  description?: string;
  accessibleRows?: readonly AccessibleRow[];
}>(), { empty: false, emptyText: "当前范围暂无数据", description: "", accessibleRows: () => [] });

const panelId = useId();
const host = ref<HTMLDivElement | null>(null);
const isLoading = ref(false);
const hasError = ref(false);
const isDataDialogOpen = ref(false);
const accessibleDescription = computed(() => {
  const summary = props.accessibleRows.slice(0, 3).map((row) => `${row.label}：${row.value}`).join("；");
  return [props.title, props.description, summary, props.accessibleRows.length ? "可通过查看数据明细按钮打开完整数据。" : ""].filter(Boolean).join("。");
});
let chart: ECharts | null = null;
let resizeObserver: ResizeObserver | null = null;
let motionPreference: MediaQueryList | null = null;
let isActive = false;
let isInitializing = false;
let resizeFrame = 0;

function currentOption(): EChartsOption {
  return { ...props.option, animation: !motionPreference?.matches };
}

function releaseChart(): void {
  if (resizeFrame) cancelAnimationFrame(resizeFrame);
  resizeFrame = 0;
  resizeObserver?.disconnect();
  resizeObserver = null;
  chart?.dispose();
  chart = null;
}

function failChart(): void {
  releaseChart();
  hasError.value = true;
}

function scheduleResize(): void {
  if (resizeFrame) cancelAnimationFrame(resizeFrame);
  resizeFrame = requestAnimationFrame(() => {
    resizeFrame = 0;
    if (!isActive || props.empty || !host.value?.clientWidth || !chart) return;
    try { chart.resize(); } catch { failChart(); }
  });
}

function applyOption(): void {
  if (!chart || !isActive || props.empty) return;
  try { chart.setOption(currentOption(), { notMerge: true, lazyUpdate: false }); }
  catch { failChart(); }
}

async function renderChart(): Promise<void> {
  if (!isActive || props.empty || isInitializing) return;
  hasError.value = false;
  if (chart) { applyOption(); scheduleResize(); return; }
  isInitializing = true;
  isLoading.value = true;
  try {
    const engine = await loadChartEngine();
    await nextTick();
    if (!isActive || props.empty || !host.value) return;
    chart = engine.create(host.value);
    resizeObserver = new ResizeObserver(scheduleResize);
    resizeObserver.observe(host.value);
    applyOption();
    scheduleResize();
  } catch {
    if (isActive) failChart();
  } finally {
    isInitializing = false;
    if (isActive) isLoading.value = false;
  }
}

watch(() => props.option, () => { if (chart) applyOption(); else if (!hasError.value) void renderChart(); });
watch(() => props.empty, (isEmpty) => { if (!isEmpty) void nextTick(renderChart); });
onMounted(() => {
  isActive = true;
  motionPreference = window.matchMedia("(prefers-reduced-motion: reduce)");
  motionPreference.addEventListener("change", applyOption);
  void renderChart();
});
onBeforeUnmount(() => {
  isActive = false;
  motionPreference?.removeEventListener("change", applyOption);
  motionPreference = null;
  releaseChart();
});
</script>

<template>
  <section class="dashboard-chart" :aria-labelledby="`${panelId}-title`">
    <header class="dashboard-chart__head">
      <h3 :id="`${panelId}-title`">{{ title }}</h3>
      <p v-if="description">{{ description }}</p>
    </header>
    <div class="dashboard-chart__body" :aria-busy="isLoading">
      <div ref="host" v-show="!empty && !hasError" class="dashboard-chart__canvas" aria-hidden="true" />
      <el-empty v-if="empty" :description="emptyText" :image-size="64" />
      <div v-else-if="hasError" class="dashboard-chart__feedback" role="status">
        <p>图表加载失败，数据明细仍可查看</p>
        <el-button type="primary" plain size="small" @click="renderChart">重新加载图表</el-button>
      </div>
      <div v-else-if="isLoading" class="dashboard-chart__feedback" role="status"><p>图表加载中…</p></div>
    </div>
    <p class="dashboard-chart__sr-only">{{ empty ? emptyText : accessibleDescription }}</p>
    <div v-if="accessibleRows.length" class="dashboard-chart__details">
      <el-button link type="primary" :aria-label="`${title}：查看数据明细`" aria-haspopup="dialog" @click="isDataDialogOpen = true">查看数据明细</el-button>
      <span>（{{ accessibleRows.length }} 项）</span>
    </div>
    <ChartDataDialog v-if="isDataDialogOpen" :title="title" :description="description" :rows="accessibleRows" @close="isDataDialogOpen = false" />
  </section>
</template>

<style scoped>
.dashboard-chart { min-width: 0; padding: 18px 20px 12px; border: 1px solid var(--vx-border); border-radius: 4px; background: #fff; }
.dashboard-chart__head { min-height: 32px; }
.dashboard-chart__head h3 { margin: 0; color: #303133; font-size: 15px; line-height: 24px; font-weight: 600; }
.dashboard-chart__head p { margin: 4px 0 0; color: #606266; font-size: 12px; line-height: 20px; }
.dashboard-chart__body { position: relative; height: 320px; margin-top: 4px; }
.dashboard-chart__canvas { width: 100%; height: 100%; }
.dashboard-chart__body :deep(.el-empty) { height: 100%; padding: 20px 0; }
.dashboard-chart__feedback { position: absolute; inset: 0; display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 10px; color: #606266; background: #fff; text-align: center; }
.dashboard-chart__feedback p { margin: 0; }
.dashboard-chart__details { display: flex; align-items: center; gap: 2px; margin-top: 12px; padding-top: 9px; border-top: 1px solid #ebeef5; color: #606266; font-size: 12px; }
.dashboard-chart__details .el-button { font-size: 12px; }
.dashboard-chart__sr-only { position: absolute; width: 1px; height: 1px; padding: 0; overflow: hidden; clip: rect(0, 0, 0, 0); white-space: nowrap; border: 0; }
@media (max-width: 560px) {
  .dashboard-chart { padding: 14px 12px 10px; }
  .dashboard-chart__body { height: 280px; }
}
</style>
