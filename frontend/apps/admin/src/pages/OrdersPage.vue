<script setup lang="ts">
import AdminPagination from "@/components/AdminPagination.vue";
import TableSelection from "@/components/TableSelection.vue";
import { useTableSelection } from "@/composables/use-table-selection";
import { onMounted, ref, shallowRef } from "vue";
import { errorMessage, money, points, time } from "@/api";
import { dateRangeFilters } from "@/http/date-filters";
import type { DateFilters, DateRange } from "@/http/date-filters";
import PageState from "@/components/PageState.vue";
import { useResource } from "@/composables/use-resource";
import { useAdmin } from "@/session";
import { listingApi } from "./listing/api";
import type { OrderRow, UserSummary } from "./listing/types";
import OrderDetailDialog from "@/modules/orders/OrderDetailDialog.vue";
import { orderStatuses, orderStatusLabel, orderStatusType, orderTypeLabel, paymentChannelLabel } from "@/modules/orders/labels";

const admin = useAdmin();
const selectedOrder = shallowRef<Readonly<OrderRow> | null>(null);
const status = ref("");
const userId = ref<number>();
const dates = ref<DateRange | null>(null);
const dateError = ref<string>();
const applied = ref<DateFilters & { status: string; userId: number | undefined }>({ status: "", userId: undefined });
const lookupKeyword = ref("");
const userLookup = useResource((signal) => listingApi.users(lookupKeyword.value, 1, signal));
const page = ref(1);
const pageSize = ref(20);
const { data, loading, error, reload } = useResource((signal) => listingApi.orders(applied.value.status, applied.value.userId, page.value, signal, applied.value, pageSize.value));
function search(): void {
  try {
    applied.value = { status: status.value, userId: userId.value, ...dateRangeFilters(dates.value) };
    dateError.value = undefined;
    page.value = 1;
    void reload();
  } catch (cause: unknown) { dateError.value = errorMessage(cause); }
}
function reset(): void { status.value = ""; userId.value = undefined; dates.value = null; search(); }
function searchUsers(keyword: string): void { lookupKeyword.value = keyword; void userLookup.reload(); }
function userLabel(user: UserSummary): string { return user.accountName ? `${user.nickname}（${user.accountName}）` : user.email ? `${user.nickname}（${user.email}）` : user.nickname; }
function viewOrder(order: OrderRow): void { selectedOrder.value = { ...order }; }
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
      <el-form-item label="订单状态"><el-select v-model="status" clearable placeholder="全部状态" style="width: 170px"><el-option v-for="(label, value) in orderStatuses" :key="value" :value="value" :label="label" /></el-select></el-form-item>
      <el-form-item label="创建日期（北京时间）" :error="dateError"><el-date-picker v-model="dates" type="daterange" value-format="YYYY-MM-DD" format="YYYY-MM-DD" range-separator="至" start-placeholder="开始日期" end-placeholder="结束日期" unlink-panels clearable style="width: 300px; max-width: 100%" @change="dateError = undefined" /></el-form-item>
      <el-form-item><el-button type="primary" native-type="submit">查询</el-button><el-button @click="reset">重置</el-button></el-form-item>
    </el-form>
    <PageState :loading="loading && !data" :error="error" @retry="reload">
      <TableSelection :count="selectedCount" @clear="clearSelection" />
      <el-table v-loading="loading" :data="data?.list ?? []" border row-key="id" empty-text="暂无符合条件的订单" ref="tableRef" @selection-change="onSelectionChange">
        <el-table-column type="selection" fixed="left" width="48" />
        <el-table-column label="订单号" min-width="210"><template #default="{ row }"><span class="mono">{{ row.orderNo }}</span><el-tag v-if="row.isDev" size="small" type="warning" class="dev-tag">开发</el-tag></template></el-table-column>
        <el-table-column label="购买商品" min-width="180"><template #default="{ row }">{{ row.skuName }}<div class="muted">{{ orderTypeLabel(row.orderType) }}</div></template></el-table-column>
        <el-table-column label="订单金额" width="120" align="right"><template #default="{ row }">{{ money(row.amountMinor, row.currency) }}</template></el-table-column>
        <el-table-column label="购买积分" width="110" align="right"><template #default="{ row }">{{ points(row.creditMicro) }}</template></el-table-column>
        <el-table-column label="支付方式" width="120"><template #default="{ row }">{{ paymentChannelLabel(row.channel) }}</template></el-table-column>
        <el-table-column label="订单状态" width="150"><template #default="{ row }"><el-tag :type="orderStatusType(row.status)">{{ orderStatusLabel(row.status) }}</el-tag></template></el-table-column>
        <el-table-column label="创建时间" width="180"><template #default="{ row }">{{ time(row.createdAt) }}</template></el-table-column>
        <el-table-column label="操作" fixed="right" width="110"><template #default="{ row }"><el-button link type="primary" aria-haspopup="dialog" @click="viewOrder(row)">查看详情</el-button></template></el-table-column>
      </el-table>
      <div class="pager"><AdminPagination v-model:current-page="page" v-model:page-size="pageSize" :total="data?.total ?? 0" :disabled="loading" @current-change="reload" @size-change="reload" /></div>
    </PageState>
    <OrderDetailDialog v-if="selectedOrder" :key="selectedOrder.id" :order="selectedOrder" @close="selectedOrder = null" />
  </div>
</template>
