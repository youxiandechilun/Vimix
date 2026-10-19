<script setup lang="ts">
import AdminPagination from "@/components/AdminPagination.vue";
import TableSelection from "@/components/TableSelection.vue";
import { useTableSelection } from "@/composables/use-table-selection";
import { onMounted, ref } from "vue";
import { time } from "@/api";
import PageState from "@/components/PageState.vue";
import { useResource } from "@/composables/use-resource";
import { listingApi } from "./listing/api";

const types: Record<string, string> = { CHAT: "对话", ANALYSIS: "视频分析", DISTILL: "规则提炼", GENERATE: "生成", REDO: "单镜重做", COMPOSE: "合成" };
const statuses: Record<string, string> = { QUEUED: "排队中", RUNNING: "进行中", PARTIAL: "部分完成", SUCCEEDED: "已完成", FAILED: "失败", UNKNOWN: "结果待确认", CANCEL_REQUESTED: "取消中", CANCELLED: "已取消" };
const status = ref("");
const type = ref("");
const applied = ref({ status: "", type: "" });
const page = ref(1);
const pageSize = ref(20);
const { data, loading, error, reload } = useResource((signal) => listingApi.tasks(applied.value.status, applied.value.type, page.value, signal, pageSize.value));
function search(): void { applied.value = { status: status.value, type: type.value }; page.value = 1; void reload(); }
function reset(): void { status.value = ""; type.value = ""; search(); }
onMounted(reload);
const { tableRef, selectedCount, onSelectionChange, clearSelection } = useTableSelection(() => data.value?.list ?? []);
</script>

<template>
  <div class="page">
    <div class="page-head"><h2>任务管理</h2><el-button :loading="loading" @click="reload">刷新</el-button></div>
    <el-form inline class="filter-bar" @submit.prevent="search">
      <el-form-item label="任务类型"><el-select v-model="type" clearable placeholder="全部类型" style="width: 150px"><el-option v-for="(label, value) in types" :key="value" :value="value" :label="label" /></el-select></el-form-item>
      <el-form-item label="任务状态"><el-select v-model="status" clearable placeholder="全部状态" style="width: 160px"><el-option v-for="(label, value) in statuses" :key="value" :value="value" :label="label" /></el-select></el-form-item>
      <el-form-item><el-button type="primary" native-type="submit">查询</el-button><el-button @click="reset">重置</el-button></el-form-item>
    </el-form>
    <PageState :loading="loading && !data" :error="error" @retry="reload">
      <TableSelection :count="selectedCount" @clear="clearSelection" />
      <el-table v-loading="loading" :data="data?.list ?? []" border row-key="id" empty-text="暂无符合条件的任务" ref="tableRef" @selection-change="onSelectionChange">
        <el-table-column type="selection" fixed="left" width="48" />
        <el-table-column prop="userName" label="用户" min-width="130" />
        <el-table-column label="任务类型" width="140"><template #default="{ row }">{{ types[row.taskType] ?? "其他类型" }}<el-tag v-if="row.isDev" size="small" type="warning" class="dev-tag">开发</el-tag></template></el-table-column>
        <el-table-column label="任务状态" width="130"><template #default="{ row }"><el-tag :type="row.status === 'SUCCEEDED' ? 'success' : row.status === 'FAILED' ? 'danger' : 'info'">{{ statuses[row.status] ?? "未知状态" }}</el-tag></template></el-table-column>
        <el-table-column label="错误说明" min-width="250" show-overflow-tooltip><template #default="{ row }">{{ row.errorMessage || row.errorCode || "—" }}</template></el-table-column>
        <el-table-column label="创建时间" width="180"><template #default="{ row }">{{ time(row.createdAt) }}</template></el-table-column>
        <el-table-column label="更新时间" width="180"><template #default="{ row }">{{ time(row.updatedAt) }}</template></el-table-column>
      </el-table>
      <div class="pager"><AdminPagination v-model:current-page="page" v-model:page-size="pageSize" :total="data?.total ?? 0" :disabled="loading" @current-change="reload" @size-change="reload" /></div>
    </PageState>
  </div>
</template>
