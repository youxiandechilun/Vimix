<script setup lang="ts">
import TableSelection from "@/components/TableSelection.vue";
import { useTableSelection } from "@/composables/use-table-selection";
import { onMounted, ref } from "vue";
import { money, points, time } from "@/api";
import PageState from "@/components/PageState.vue";
import { useResource } from "@/composables/use-resource";
import { useAdmin } from "@/session";
import { listingApi } from "./listing/api";
import type { UserSummary } from "./listing/types";

const statuses: Record<string, string> = { CREATED: "已创建", PAYING: "支付中", PAID_PENDING_CREDIT: "已付待到账", CREDITED: "已到账", FAILED: "支付失败", CLOSED: "已关闭", REFUNDING: "退款中", REFUNDED: "已退款", RECONCILING: "对账中" };
const channels: Record<string, string> = { ALIPAY: "支付宝", WECHAT: "微信支付", WXPAY: "微信支付", DEV_SANDBOX: "开发沙箱" };
const admin = useAdmin();
const status = ref("");
const userId = ref<number>();
const applied = ref<{ status: string; userId: number | undefined }>({ status: "", userId: undefined });
const lookupKeyword = ref("");
const userLookup = useResource((signal) => listingApi.users(lookupKeyword.value, 1, signal));
const page = ref(1);
const { data, loading, error, reload } = useResource((signal) => listingApi.orders(applied.value.status, applied.value.userId, page.value, signal));
function search(): void { applied.value = { status: status.value, userId: userId.value }; page.value = 1; void reload(); }
function reset(): void { status.value = ""; userId.value = undefined; search(); }
function searchUsers(keyword: string): void { lookupKeyword.value = keyword; void userLookup.reload(); }
function userLabel(user: UserSummary): string { return user.accountName ? `${user.nickname}（${user.accountName}）` : user.email ? `${user.nickname}（${user.email}）` : user.nickname; }
onMounted(reload);
const { tableRef, selectedCount, onSelectionChange, clearSelection } = useTableSelection(() => data.value?.list ?? []);
</script>

<template>
  <div class="page">
    <div class="page-head"><h2>订单管理</h2><el-button :loading="loading" @click="reload">刷新</el-button></div>
    <el-form inline class="filter-bar" @submit.prevent="search">
      <el-form-item v-if="admin.can('users')" label="用户" :error="userLookup.error.value ?? undefined">
        <el-select v-model="userId" filterable remote clearable :remote-method="searchUsers" :loading="userLookup.loading.value" placeholder="搜索账号名、昵称或邮箱" style="width: 260px" @visible-change="(visible: boolean) => { if (visible && !userLookup.data.value) searchUsers(''); }">
          <el-option v-for="user in userLookup.data.value?.list ?? []" :key="user.id" :label="userLabel(user)" :value="user.id" />
        </el-select>
      </el-form-item>
      <el-form-item label="订单状态"><el-select v-model="status" clearable placeholder="全部状态" style="width: 170px"><el-option v-for="(label, value) in statuses" :key="value" :value="value" :label="label" /></el-select></el-form-item>
      <el-form-item><el-button type="primary" native-type="submit">查询</el-button><el-button @click="reset">重置</el-button></el-form-item>
    </el-form>
    <PageState :loading="loading && !data" :error="error" @retry="reload">
      <TableSelection :count="selectedCount" @clear="clearSelection" />
      <el-table v-loading="loading" :data="data?.list ?? []" border row-key="id" empty-text="暂无符合条件的订单" ref="tableRef" @selection-change="onSelectionChange">
        <el-table-column type="selection" fixed="left" width="48" />
        <el-table-column label="订单号" min-width="210"><template #default="{ row }"><span class="mono">{{ row.orderNo }}</span><el-tag v-if="row.isDev" size="small" type="warning" class="dev-tag">开发</el-tag></template></el-table-column>
        <el-table-column label="商品" min-width="180"><template #default="{ row }">{{ row.orderType === "MEMBERSHIP" ? "会员" : "积分包" }} · {{ row.skuName }}</template></el-table-column>
        <el-table-column label="金额" width="120" align="right"><template #default="{ row }">{{ money(row.amountMinor, row.currency) }}</template></el-table-column>
        <el-table-column label="积分" width="100" align="right"><template #default="{ row }">{{ points(row.creditMicro, 0) }}</template></el-table-column>
        <el-table-column label="支付通道" width="120"><template #default="{ row }">{{ channels[row.channel] ?? row.channel }}</template></el-table-column>
        <el-table-column label="状态" width="130"><template #default="{ row }"><el-tag :type="row.status === 'CREDITED' ? 'success' : row.status === 'FAILED' ? 'danger' : 'info'">{{ statuses[row.status] ?? "未知状态" }}</el-tag></template></el-table-column>
        <el-table-column label="创建时间" width="180"><template #default="{ row }">{{ time(row.createdAt) }}</template></el-table-column>
        <el-table-column label="到账时间" width="180"><template #default="{ row }">{{ time(row.creditedAt) }}</template></el-table-column>
        <el-table-column v-if="admin.can('users')" label="操作" fixed="right" width="110"><template #default="{ row }"><router-link :to="{ path: '/users', query: { user: row.userId } }">查看用户</router-link></template></el-table-column>
      </el-table>
      <div class="pager"><el-pagination v-model:current-page="page" layout="total, prev, pager, next" :total="data?.total ?? 0" :page-size="20" @current-change="reload" /></div>
    </PageState>
  </div>
</template>
