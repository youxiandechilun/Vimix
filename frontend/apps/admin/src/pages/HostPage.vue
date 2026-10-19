<script setup lang="ts">
import TableSelection from "@/components/TableSelection.vue";
import { useTableSelection } from "@/composables/use-table-selection";
import { onMounted } from "vue";
import PageState from "@/components/PageState.vue";
import { useResource } from "@/composables/use-resource";
import { listingApi } from "./listing/api";
import { parseHostHealth } from "./listing/host-status";

const { data, loading, error, reload } = useResource(async (signal) => parseHostHealth(await listingApi.host(signal)));
onMounted(reload);
const { tableRef, selectedCount, onSelectionChange, clearSelection } = useTableSelection(() => data.value?.credentials ?? []);
</script>

<template>
  <div class="page">
    <div class="page-head"><h2>Agent 宿主</h2><el-button :loading="loading" @click="reload">刷新</el-button></div>
    <PageState :loading="loading && !data" :error="error" @retry="reload">
      <template v-if="data">
        <el-descriptions :column="1" border>
          <el-descriptions-item label="运行状态"><el-tag :type="data.status === 'ok' ? 'success' : 'warning'">{{ data.status === "ok" ? "运行正常" : "状态异常" }}</el-tag></el-descriptions-item>
          <el-descriptions-item label="SDK 版本">{{ data.sdkVersion }}</el-descriptions-item>
          <el-descriptions-item label="运行中任务">{{ data.activeUnits.toLocaleString("zh-CN") }}</el-descriptions-item>
          <el-descriptions-item label="开发模拟器">{{ data.devSimulator ? "已启用" : "未启用" }}</el-descriptions-item>
        </el-descriptions>
        <h3>模型凭据状态</h3>
        <TableSelection :count="selectedCount" @clear="clearSelection" />
      <el-table :data="data.credentials" border row-key="name" empty-text="宿主尚未配置模型凭据检查项" ref="tableRef" @selection-change="onSelectionChange">
        <el-table-column type="selection" fixed="left" width="48" />
          <el-table-column prop="name" label="凭据名称" min-width="200" />
          <el-table-column label="配置状态" min-width="160"><template #default="{ row }"><el-tag :type="row.configured ? 'success' : 'warning'">{{ row.configured ? "已配置" : "未配置" }}</el-tag></template></el-table-column>
        </el-table>
      </template>
    </PageState>
  </div>
</template>
