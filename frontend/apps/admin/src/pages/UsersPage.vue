<script setup lang="ts">
import TableSelection from "@/components/TableSelection.vue";
import { useTableSelection } from "@/composables/use-table-selection";
import { onMounted, ref, watch } from "vue";
import { onBeforeRouteLeave, onBeforeRouteUpdate, useRoute } from "vue-router";
import { bytes, points, run, time } from "@/api";
import PageState from "@/components/PageState.vue";
import { askReason } from "@/components/ReasonDialog";
import { useResource } from "@/composables/use-resource";
import { useBeforeUnload } from "@/composables/use-before-unload";
import { useAdmin } from "@/session";
import { listingApi } from "./listing/api";
import { creditSources } from "./listing/labels";

const admin = useAdmin();
const route = useRoute();
const keyword = ref("");
const appliedKeyword = ref("");
const page = ref(1);
const drawer = ref(false);
const selectedId = ref<number | null>(null);
const grantPoints = ref(100);
const operationBusy = ref(false);
useBeforeUnload(() => operationBusy.value);
const list = useResource((signal) => listingApi.users(appliedKeyword.value, page.value, signal));
const detail = useResource((signal) => {
  if (selectedId.value === null) throw new Error("请选择用户");
  return listingApi.user(selectedId.value, signal);
});
const { data, loading, error, reload } = list;
function search(): void { appliedKeyword.value = keyword.value.trim(); page.value = 1; void reload(); }
function reset(): void { keyword.value = ""; search(); }
function open(id: number): void {
  selectedId.value = id;
  detail.data.value = null;
  grantPoints.value = 100;
  drawer.value = true;
  void detail.reload();
}
watch(() => route.query.user, (value) => {
  const id = typeof value === "string" ? Number(value) : NaN;
  if (Number.isSafeInteger(id) && id > 0) open(id);
}, { immediate: true });
onMounted(reload);
onBeforeRouteLeave(() => !operationBusy.value);
onBeforeRouteUpdate(() => !operationBusy.value);

async function setStatus(status: "ACTIVE" | "DISABLED"): Promise<void> {
  const user = detail.data.value?.user;
  if (!user || operationBusy.value || !admin.can("users")) return;
  operationBusy.value = true;
  try {
    const reason = await askReason(status === "DISABLED" ? `停用账号「${user.nickname}」` : `恢复账号「${user.nickname}」`);
    if (!reason) return;
    const next = await run(() => listingApi.userStatus(user.id, status, reason), "账号状态已更新");
    if (next) { detail.data.value = next; await reload(); }
  } finally { operationBusy.value = false; }
}
async function grant(): Promise<void> {
  const user = detail.data.value?.user;
  const amount = grantPoints.value;
  if (!user || operationBusy.value || !admin.can("credits") || !Number.isSafeInteger(amount) || amount < 1 || amount > 1_000_000) return;
  operationBusy.value = true;
  try {
    const reason = await askReason(`为「${user.nickname}」补偿 ${amount.toLocaleString("zh-CN")} 积分`, "补偿积分作为独立批次入账，请填写工单号或事故说明等依据");
    if (!reason) return;
    const next = await run(() => listingApi.grant(user.id, amount, reason), "补偿积分已入账");
    if (next) detail.data.value = next;
  } finally { operationBusy.value = false; }
}
const { tableRef, selectedCount, onSelectionChange, clearSelection } = useTableSelection(() => data.value?.list ?? []);
</script>

<template>
  <div class="page">
    <div class="page-head"><h2>用户管理</h2><el-button :loading="loading" @click="reload">刷新</el-button></div>
    <el-form inline class="filter-bar" @submit.prevent="search">
      <el-form-item label="搜索用户"><el-input v-model="keyword" placeholder="账号名、昵称、邮箱或手机号" clearable maxlength="100" style="width: 290px" /></el-form-item>
      <el-form-item><el-button type="primary" native-type="submit">查询</el-button><el-button @click="reset">重置</el-button></el-form-item>
    </el-form>
    <PageState :loading="loading && !data" :error="error" @retry="reload">
      <TableSelection :count="selectedCount" @clear="clearSelection" />
      <el-table v-loading="loading" :data="data?.list ?? []" border row-key="id" empty-text="暂无符合条件的用户" ref="tableRef" @selection-change="onSelectionChange">
        <el-table-column type="selection" fixed="left" width="48" />
        <el-table-column label="账号" min-width="160"><template #default="{ row }">{{ row.accountName || "未设置账号名" }}<el-tag v-if="row.isDev" size="small" type="warning" class="dev-tag">开发</el-tag></template></el-table-column>
        <el-table-column prop="nickname" label="昵称" min-width="130" />
        <el-table-column label="邮箱" min-width="200"><template #default="{ row }">{{ row.email || "—" }}</template></el-table-column>
        <el-table-column label="手机号" width="150"><template #default="{ row }">{{ row.phone || "—" }}</template></el-table-column>
        <el-table-column label="账号状态" width="110"><template #default="{ row }"><el-tag :type="row.status === 'ACTIVE' ? 'success' : 'danger'">{{ row.status === "ACTIVE" ? "正常" : row.status === "DISABLED" ? "已停用" : "未知状态" }}</el-tag></template></el-table-column>
        <el-table-column label="注册时间" width="180"><template #default="{ row }">{{ time(row.createdAt) }}</template></el-table-column>
        <el-table-column label="操作" fixed="right" width="110"><template #default="{ row }"><el-button link type="primary" :disabled="operationBusy" @click="open(row.id)">查看详情</el-button></template></el-table-column>
      </el-table>
      <div class="pager"><el-pagination v-model:current-page="page" layout="total, prev, pager, next" :total="data?.total ?? 0" :page-size="20" @current-change="reload" /></div>
    </PageState>
    <el-drawer v-model="drawer" :title="detail.data.value ? detail.data.value.user.nickname + ' · 用户详情' : '用户详情'" size="min(680px, 100vw)" :close-on-click-modal="!operationBusy" :close-on-press-escape="!operationBusy" :show-close="!operationBusy">
      <PageState :loading="detail.loading.value && !detail.data.value" :error="detail.error.value" @retry="detail.reload">
        <template v-if="detail.data.value">
          <el-descriptions :column="2" border>
            <el-descriptions-item label="账号">{{ detail.data.value.user.accountName || "未设置" }}</el-descriptions-item>
            <el-descriptions-item label="会员">{{ detail.data.value.membership.plan.planName }}</el-descriptions-item>
            <el-descriptions-item label="会员到期">{{ detail.data.value.membership.entitlement ? time(detail.data.value.membership.entitlement.endsAt) : "长期" }}</el-descriptions-item>
            <el-descriptions-item label="余额">{{ points(detail.data.value.credits.balanceMicro) }}</el-descriptions-item>
            <el-descriptions-item label="可用积分">{{ points(detail.data.value.credits.availableMicro) }}</el-descriptions-item>
            <el-descriptions-item label="预占积分">{{ points(detail.data.value.credits.reservedMicro) }}</el-descriptions-item>
            <el-descriptions-item label="赠送剩余">{{ points(detail.data.value.credits.grantRemainingMicro) }}</el-descriptions-item>
            <el-descriptions-item label="购买剩余">{{ points(detail.data.value.credits.purchaseRemainingMicro) }}</el-descriptions-item>
            <el-descriptions-item label="博主数量">{{ detail.data.value.usage.creators }} / {{ detail.data.value.usage.creatorLimit }}</el-descriptions-item>
            <el-descriptions-item label="存储用量">{{ bytes(detail.data.value.usage.storageBytes) }} / {{ bytes(detail.data.value.usage.storageLimit) }}</el-descriptions-item>
          </el-descriptions>
          <h3>积分批次</h3>
          <el-table :data="detail.data.value.credits.batches" border row-key="id" empty-text="暂无积分批次">
            <el-table-column type="selection" fixed="left" width="48" />
            <el-table-column label="来源" min-width="110"><template #default="{ row }">{{ creditSources[row.sourceType] ?? row.sourceType }}</template></el-table-column>
            <el-table-column label="总额" width="100" align="right"><template #default="{ row }">{{ points(row.totalMicro, 2) }}</template></el-table-column>
            <el-table-column label="已用" width="100" align="right"><template #default="{ row }">{{ points(row.usedMicro, 2) }}</template></el-table-column>
            <el-table-column label="预占" width="100" align="right"><template #default="{ row }">{{ points(row.reservedMicro, 2) }}</template></el-table-column>
            <el-table-column label="入账时间" min-width="180"><template #default="{ row }">{{ time(row.creditedAt) }}</template></el-table-column>
          </el-table>
          <h3>账号操作</h3>
          <div class="toolbar">
            <el-button v-if="detail.data.value.user.status === 'ACTIVE'" type="danger" plain :loading="operationBusy" :disabled="!admin.can('users')" @click="setStatus('DISABLED')">停用账号</el-button>
            <el-button v-else type="success" plain :loading="operationBusy" :disabled="!admin.can('users')" @click="setStatus('ACTIVE')">恢复账号</el-button>
          </div>
          <h3>积分补偿</h3>
          <div class="toolbar">
            <el-input-number v-model="grantPoints" aria-label="补偿积分数量" :min="1" :max="1000000" :precision="0" :disabled="operationBusy || !admin.can('credits')" />
            <el-button type="primary" plain :loading="operationBusy" :disabled="!admin.can('credits') || !Number.isSafeInteger(grantPoints)" @click="grant">补偿积分</el-button>
          </div>
        </template>
      </PageState>
    </el-drawer>
  </div>
</template>
