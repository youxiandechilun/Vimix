<script setup lang="ts">
import { onMounted, ref } from "vue";
import { api, points, run, time, type PageResult } from "@/api";

/** 每个计费单元（一次对话轮次、分析、提炼或生成任务）的授权上限、已结算与待核项；以及积分流水按类型汇总。 */
interface CostRow { authorizationId: number; userId: number; purpose: string; modelCode: string; status: string; maxMicro: string; settledTextMicro: string;
  settledMediaMicro: string; usageCalls: number; pendingUsage: number; mediaUnits: number; unknownMedia: number; isDev: boolean; createdAt: string }
interface Stat { entryType: string; amountMicro: string; count: number }
const PURPOSE: Record<string, string> = { CHAT: "对话", ANALYSIS: "视频分析", DISTILL: "规则提炼", GENERATION: "生成", COMPOSE: "合成" };
const STATE: Record<string, string> = { RESERVED: "已预占", RUNNING: "进行中", AWAITING_USAGE: "等待用量", RECONCILING: "待对账", SETTLED: "已结算", RELEASED: "已释放" };
const page = ref(1);
const data = ref<PageResult<CostRow> | null>(null);
const stats = ref<Stat[]>([]);

async function load(): Promise<void> {
  data.value = await run(() => api.get<PageResult<CostRow>>(`/costs?page=${page.value}&pageSize=20`));
  stats.value = (await run(() => api.get<Stat[]>("/credit-stats"))) ?? [];
}
onMounted(load);
</script>

<template>
  <div class="page">
    <div class="page-head"><h2>成本与积分</h2><el-button @click="load">刷新</el-button></div>
    <h4>积分流水汇总</h4>
    <el-table :data="stats" border size="small" style="max-width: 560px; margin-bottom: 18px">
      <el-table-column prop="entryType" label="类型" />
      <el-table-column label="合计积分"><template #default="{ row }">{{ points(row.amountMicro, 6) }}</template></el-table-column>
      <el-table-column prop="count" label="笔数" width="90" />
    </el-table>
    <h4>计费单元</h4>
    <el-table :data="data?.list ?? []" border size="small">
      <el-table-column prop="authorizationId" label="单元" width="70" />
      <el-table-column prop="userId" label="用户" width="70" />
      <el-table-column label="用途" width="90"><template #default="{ row }">{{ PURPOSE[row.purpose] ?? row.purpose }}<el-tag v-if="row.isDev" size="small" type="warning" class="dev-tag">开发</el-tag></template></el-table-column>
      <el-table-column prop="modelCode" label="模型" width="120" />
      <el-table-column label="状态" width="90"><template #default="{ row }"><el-tag :type="row.status === 'RECONCILING' ? 'danger' : row.status === 'SETTLED' ? 'success' : 'info'" size="small">{{ STATE[row.status] ?? row.status }}</el-tag></template></el-table-column>
      <el-table-column label="上限" width="90"><template #default="{ row }">{{ points(row.maxMicro, 2) }}</template></el-table-column>
      <el-table-column label="文本已结算" width="110"><template #default="{ row }">{{ points(row.settledTextMicro) }}</template></el-table-column>
      <el-table-column label="媒体已结算" width="100"><template #default="{ row }">{{ points(row.settledMediaMicro) }}</template></el-table-column>
      <el-table-column label="请求／待核" width="100"><template #default="{ row }">{{ row.usageCalls }} / <b :style="{ color: row.pendingUsage ? '#c0392b' : undefined }">{{ row.pendingUsage }}</b></template></el-table-column>
      <el-table-column label="媒体／未知" width="100"><template #default="{ row }">{{ row.mediaUnits }} / <b :style="{ color: row.unknownMedia ? '#c0392b' : undefined }">{{ row.unknownMedia }}</b></template></el-table-column>
      <el-table-column label="时间" min-width="150"><template #default="{ row }">{{ time(row.createdAt) }}</template></el-table-column>
    </el-table>
    <div class="pager"><el-pagination v-model:current-page="page" layout="total, prev, pager, next" :total="data?.total ?? 0" :page-size="20" @current-change="load" /></div>
  </div>
</template>
