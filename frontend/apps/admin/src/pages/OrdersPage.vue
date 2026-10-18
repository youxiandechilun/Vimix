<script setup lang="ts">
import { onMounted, ref } from "vue";
import { api, money, points, query, run, time, type PageResult } from "@/api";

interface Order { id: number; orderNo: string; userId: number; orderType: string; skuName: string; amountMinor: number; currency: string; creditMicro: string;
  channel: string; providerTxId: string | null; status: string; isDev: boolean; expiresAt: string; paidAt: string | null; creditedAt: string | null; createdAt: string }
const STATUS: Record<string, string> = { CREATED: "已创建", PAYING: "支付中", PAID_PENDING_CREDIT: "已付待到账", CREDITED: "已到账", FAILED: "失败", CLOSED: "已关闭",
  REFUNDING: "退款中", REFUNDED: "已退款", RECONCILING: "对账中" };
const status = ref("");
const userId = ref<number | undefined>();
const page = ref(1);
const data = ref<PageResult<Order> | null>(null);

async function load(): Promise<void> {
  data.value = await run(() => api.get<PageResult<Order>>(`/orders${query({ status: status.value, userId: userId.value, page: page.value, pageSize: 20 })}`));
}
onMounted(load);
</script>

<template>
  <div class="page">
    <div class="page-head"><h2>订单</h2>
      <div class="toolbar"><el-input-number v-model="userId" :min="1" placeholder="用户 ID" controls-position="right" />
        <el-select v-model="status" clearable placeholder="全部状态" style="width: 150px"><el-option v-for="(v, k) in STATUS" :key="k" :value="k" :label="v" /></el-select>
        <el-button type="primary" @click="page = 1; load()">查询</el-button></div></div>
    <el-table :data="data?.list ?? []" border size="small">
      <el-table-column label="订单号" min-width="190"><template #default="{ row }"><span class="mono">{{ row.orderNo }}</span><el-tag v-if="row.isDev" size="small" type="warning" class="dev-tag">开发</el-tag></template></el-table-column>
      <el-table-column prop="userId" label="用户" width="70" />
      <el-table-column label="商品" min-width="120"><template #default="{ row }">{{ row.orderType === "MEMBERSHIP" ? "会员" : "积分包" }} · {{ row.skuName }}</template></el-table-column>
      <el-table-column label="金额" width="100"><template #default="{ row }">{{ money(row.amountMinor, row.currency) }}</template></el-table-column>
      <el-table-column label="积分" width="90"><template #default="{ row }">{{ points(row.creditMicro, 0) }}</template></el-table-column>
      <el-table-column prop="channel" label="通道" width="110" />
      <el-table-column label="状态" width="100"><template #default="{ row }">{{ STATUS[row.status] ?? row.status }}</template></el-table-column>
      <el-table-column label="通道流水" min-width="150"><template #default="{ row }"><span class="mono">{{ row.providerTxId ?? "—" }}</span></template></el-table-column>
      <el-table-column label="创建" width="160"><template #default="{ row }">{{ time(row.createdAt) }}</template></el-table-column>
      <el-table-column label="到账" width="160"><template #default="{ row }">{{ time(row.creditedAt) }}</template></el-table-column>
    </el-table>
    <div class="pager"><el-pagination v-model:current-page="page" layout="total, prev, pager, next" :total="data?.total ?? 0" :page-size="20" @current-change="load" /></div>
  </div>
</template>
