<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { Refresh } from "@element-plus/icons-vue";
import { time } from "@/api";
import PageState from "@/components/PageState.vue";
import { useResource } from "@/composables/use-resource";
import DashboardChart from "@/modules/dashboard/DashboardChart.vue";
import { getDashboard } from "@/modules/dashboard/api";
import { dashboardCharts, dashboardMetrics } from "@/modules/dashboard/presentation";
import type { DashboardDays } from "@/modules/dashboard/types";

const days = ref<DashboardDays>(14);
const includeDev = ref(true);
const { data, loading, error, reload } = useResource((signal) => getDashboard(days.value, includeDev.value, signal));
const metrics = computed(() => data.value ? dashboardMetrics(data.value) : []);
const charts = computed(() => data.value ? dashboardCharts(data.value) : []);
const outdated = computed(() => Boolean(data.value && (data.value.meta.days !== days.value || data.value.meta.includeDev !== includeDev.value)));
watch([days, includeDev], reload, { immediate: true });
</script>

<template>
  <div class="page dashboard-page">
    <section class="dashboard-controls">
      <div class="page-head">
        <h2>首页</h2>
        <el-button :icon="Refresh" :loading="loading" @click="reload">刷新数据</el-button>
      </div>
      <div class="dashboard-filters">
        <label for="dashboard-days">统计周期</label>
        <el-select id="dashboard-days" v-model="days" aria-label="统计周期" class="period-select">
          <el-option v-for="period in [7, 14, 30]" :key="period" :label="`近 ${period} 天`" :value="period" />
        </el-select>
        <el-switch v-model="includeDev" aria-label="包含开发数据" active-text="包含开发数据" />
      </div>
      <p v-if="data" class="dashboard-range" aria-live="polite">
        {{ data.meta.startDate }} 至 {{ data.meta.endDate }}（北京时间）
        <span> · {{ data.meta.includeDev ? '包含开发数据' : '已排除开发数据' }}</span>
        <span> · 更新于 {{ time(data.meta.generatedAt) }}</span>
      </p>
      <p v-else class="dashboard-range">按北京时间自然日统计，包含今日。可切换是否计入开发数据。</p>
    </section>
    <PageState :loading="loading && !data" :error="error" @retry="reload">
      <el-skeleton v-if="!data && loading" :rows="8" animated class="dashboard-placeholder" />
      <template v-if="data">
        <p v-if="outdated" class="dashboard-pending" role="status">{{ loading ? '正在更新统计，暂时保留上一次结果。' : '当前显示上一次统计结果，请重试以应用所选条件。' }}</p>
        <el-empty v-if="!metrics.length" description="当前账号暂无可查看的统计，请联系管理员授权" :image-size="88" class="dashboard-placeholder" />
        <template v-else>
          <section class="dashboard-metrics" aria-label="统计指标" :aria-busy="loading">
            <article v-for="metric in metrics" :key="metric.label" class="dashboard-metric">
              <h3>{{ metric.label }}</h3><p>{{ metric.value }}</p><span>{{ metric.detail }}</span>
            </article>
          </section>
          <section class="dashboard-charts" aria-label="数据图表" :aria-busy="loading">
            <DashboardChart v-for="chart in charts" :key="chart.title" v-bind="chart" />
          </section>
          <aside class="dashboard-notes" aria-label="统计口径">
            <strong>统计口径</strong>
            <p>用户总数、正常账号和模型配置为当前总量，其余指标按所选周期统计。隐藏无权限的数据分区。</p>
            <p v-if="data.commerce">到账金额仅统计人民币、状态为“已到账”的订单，按到账时间计入；订单数量按创建时间计入。</p>
            <p v-if="data.tasks">任务成功率＝已完成 ÷（已完成＋失败＋部分完成＋已取消）；结果待确认等状态不计入分母，无确定终态时显示“—”。任务按创建日期归入周期。</p>
          </aside>
        </template>
      </template>
    </PageState>
  </div>
</template>

<style scoped>
.dashboard-page { padding: 0; background: transparent; }
.dashboard-controls, .dashboard-placeholder { background: #fff; padding: 20px; border: 1px solid var(--vx-border); border-radius: 4px; }
.dashboard-controls { margin-bottom: 16px; }
.page-head { margin-bottom: 16px; padding-bottom: 12px; }
.dashboard-filters { display: flex; flex-wrap: wrap; align-items: center; gap: 12px; }
.dashboard-filters label { color: #4b4d52; }
.period-select { width: 140px; }
.dashboard-filters .el-switch { margin-left: 12px; }
.dashboard-range { margin: 12px 0 0; color: #606266; font-size: 12px; line-height: 22px; overflow-wrap: anywhere; }
.dashboard-metrics { display: grid; grid-template-columns: repeat(auto-fit, minmax(170px, 1fr)); gap: 16px; margin-bottom: 16px; }
.dashboard-metric { min-width: 0; background: #fff; border: 1px solid var(--vx-border); border-radius: 4px; padding: 16px 20px; }
.dashboard-metric h3 { margin: 0; font-size: 14px; color: #606266; font-weight: 400; }
.dashboard-metric p { margin: 8px 0; font-size: 28px; font-weight: 600; line-height: 1.3; font-variant-numeric: tabular-nums; overflow-wrap: anywhere; }
.dashboard-metric span { font-size: 12px; color: #606266; }
.dashboard-charts { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 16px; }
.dashboard-notes { margin-top: 16px; padding: 16px 20px; background: #fff; border: 1px solid var(--vx-border); border-radius: 4px; color: #606266; font-size: 12px; }
.dashboard-notes strong { color: #4b4d52; font-weight: 600; }
.dashboard-notes p { margin: 6px 0 0; }
.dashboard-pending { padding: 10px 16px; background: #fff7e6; color: #805900; font-size: 13px; }
@media (max-width: 1100px) { .dashboard-metrics { grid-template-columns: repeat(3, minmax(0, 1fr)); } }
@media (max-width: 760px) { .dashboard-charts { grid-template-columns: minmax(0, 1fr); } .dashboard-metrics { grid-template-columns: repeat(2, minmax(0, 1fr)); } }
@media (max-width: 560px) {
  .dashboard-controls, .dashboard-placeholder { padding: 16px; }
  .dashboard-metrics { gap: 12px; }
  .dashboard-metric { padding: 14px 12px; }
  .dashboard-metric p { font-size: 24px; }
  .dashboard-filters { gap: 8px; }
  .dashboard-filters .el-switch { margin-left: 0; }
  .dashboard-range span { display: block; }
}
</style>
