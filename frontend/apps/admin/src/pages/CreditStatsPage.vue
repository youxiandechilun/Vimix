<script setup lang="ts">
import TableSelection from "@/components/TableSelection.vue";
import { useTableSelection } from "@/composables/use-table-selection";
import { onMounted } from "vue";
import { points } from "@/api";
import PageState from "@/components/PageState.vue";
import { useResource } from "@/composables/use-resource";
import { listingApi } from "./listing/api";

const types: Record<string, string> = { CREDIT: "积分入账", RESERVE: "预占积分", SETTLE: "费用结算", RELEASE: "释放预占", REFUND: "退款", ADJUSTMENT: "人工调整", EXPIRE: "积分过期" };
const { data, loading, error, reload } = useResource(listingApi.creditStats);
onMounted(reload);
const { tableRef, selectedCount, onSelectionChange, clearSelection } = useTableSelection(() => data.value ?? []);
</script>

<template>
  <div class="page">
    <div class="page-head"><h2>积分流水汇总</h2><el-button :loading="loading" @click="reload">刷新</el-button></div>
    <PageState :loading="loading && !data" :error="error" @retry="reload">
      <TableSelection :count="selectedCount" @clear="clearSelection" />
      <el-table v-loading="loading" :data="data ?? []" border row-key="entryType" empty-text="暂无积分流水" ref="tableRef" @selection-change="onSelectionChange">
        <el-table-column type="selection" fixed="left" width="48" />
        <el-table-column label="流水类型" min-width="180"><template #default="{ row }">{{ types[row.entryType] ?? row.entryType }}</template></el-table-column>
        <el-table-column label="合计积分" min-width="180" align="right"><template #default="{ row }">{{ points(row.amountMicro) }}</template></el-table-column>
        <el-table-column label="笔数" min-width="120" align="right"><template #default="{ row }">{{ row.count.toLocaleString('zh-CN') }}</template></el-table-column>
      </el-table>
    </PageState>
  </div>
</template>
