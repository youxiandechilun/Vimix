<script setup lang="ts">
import AdminPagination from "@/components/AdminPagination.vue";
import TableSelection from "@/components/TableSelection.vue";
import { useTableSelection } from "@/composables/use-table-selection";
import { onMounted, ref } from "vue";
import { points, time } from "@/api";
import PageState from "@/components/PageState.vue";
import { useResource } from "@/composables/use-resource";
import { useAdmin } from "@/session";
import { listingApi } from "./listing/api";
import { purposes, authorizationStatuses } from "./listing/labels";
import UserDetailDialog from "@/modules/users/UserDetailDialog.vue";
import { useUserDetail } from "@/modules/users/use-user-detail";

const admin = useAdmin();
const userView = useUserDetail();
const page = ref(1);
const pageSize = ref(20);
const { data, loading, error, reload } = useResource((signal) => listingApi.costs(page.value, signal, pageSize.value));
onMounted(reload);
const { tableRef, selectedCount, onSelectionChange, clearSelection } = useTableSelection(() => data.value?.list ?? []);
</script>

<template>
  <div class="page">
    <div class="page-head"><h2>计费记录</h2><el-button :loading="loading" @click="reload">刷新</el-button></div>
    <PageState :loading="loading && !data" :error="error" @retry="reload">
      <TableSelection :count="selectedCount" @clear="clearSelection" />
      <el-table v-loading="loading" :data="data?.list ?? []" border row-key="authorizationId" empty-text="暂无计费记录" ref="tableRef" @selection-change="onSelectionChange">
        <el-table-column type="selection" fixed="left" width="48" />
        <el-table-column label="用途" min-width="130"><template #default="{ row }">{{ purposes[row.purpose] ?? row.purpose }}<el-tag v-if="row.isDev" size="small" type="warning" class="dev-tag">开发</el-tag></template></el-table-column>
        <el-table-column prop="modelCode" label="模型" min-width="150" />
        <el-table-column label="状态" width="120"><template #default="{ row }"><el-tag :type="row.status === 'RECONCILING' ? 'danger' : row.status === 'SETTLED' ? 'success' : 'info'">{{ authorizationStatuses[row.status] ?? "未知状态" }}</el-tag></template></el-table-column>
        <el-table-column label="预占上限" width="110" align="right"><template #default="{ row }">{{ points(row.maxMicro, 2) }}</template></el-table-column>
        <el-table-column label="文本已结算" width="130" align="right"><template #default="{ row }">{{ points(row.settledTextMicro) }}</template></el-table-column>
        <el-table-column label="媒体已结算" width="130" align="right"><template #default="{ row }">{{ points(row.settledMediaMicro) }}</template></el-table-column>
        <el-table-column label="请求 / 待核" width="120" align="right"><template #default="{ row }">{{ row.usageCalls }} / <el-text :type="row.pendingUsage ? 'danger' : undefined">{{ row.pendingUsage }}</el-text></template></el-table-column>
        <el-table-column label="媒体 / 未知" width="120" align="right"><template #default="{ row }">{{ row.mediaUnits }} / <el-text :type="row.unknownMedia ? 'danger' : undefined">{{ row.unknownMedia }}</el-text></template></el-table-column>
        <el-table-column label="创建时间" width="180"><template #default="{ row }">{{ time(row.createdAt) }}</template></el-table-column>
        <el-table-column v-if="admin.can('users')" label="操作" fixed="right" width="110"><template #default="{ row }"><el-button link type="primary" aria-haspopup="dialog" :disabled="userView.busy.value" @click="userView.open(row.userId)">查看用户</el-button></template></el-table-column>
      </el-table>
      <div class="pager"><AdminPagination v-model:current-page="page" v-model:page-size="pageSize" :total="data?.total ?? 0" :disabled="loading" @current-change="reload" @size-change="reload" /></div>
    </PageState>
    <UserDetailDialog v-if="userView.selectedId.value !== null" :key="userView.selectedId.value" :user-id="userView.selectedId.value" @close="userView.close" @busy-change="userView.setBusy" />
  </div>
</template>
