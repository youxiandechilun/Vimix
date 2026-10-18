<script setup lang="ts">
import { onMounted, ref } from "vue";
import { api, query, run, time, type PageResult } from "@/api";

interface TaskRow { id: number; userId: number; userName: string; taskType: string; status: string; projectId: number | null; authorizationId: number | null;
  sdkUnitId: string | null; errorCode: string | null; errorMessage: string | null; isDev: boolean; createdAt: string; updatedAt: string }
const TYPES: Record<string, string> = { CHAT: "对话", ANALYSIS: "视频分析", DISTILL: "规则提炼", GENERATE: "生成", REDO: "单镜重做", COMPOSE: "合成" };
const STATUS = ["QUEUED", "RUNNING", "PARTIAL", "SUCCEEDED", "FAILED", "UNKNOWN", "CANCEL_REQUESTED", "CANCELLED"];
const status = ref("");
const type = ref("");
const page = ref(1);
const data = ref<PageResult<TaskRow> | null>(null);

async function load(): Promise<void> {
  data.value = await run(() => api.get<PageResult<TaskRow>>(`/tasks${query({ status: status.value, type: type.value, page: page.value, pageSize: 20 })}`));
}
onMounted(load);
</script>

<template>
  <div class="page">
    <div class="page-head"><h2>任务</h2>
      <div class="toolbar"><el-select v-model="type" clearable placeholder="全部类型" style="width: 130px"><el-option v-for="(v, k) in TYPES" :key="k" :value="k" :label="v" /></el-select>
        <el-select v-model="status" clearable placeholder="全部状态" style="width: 160px"><el-option v-for="s in STATUS" :key="s" :value="s" :label="s" /></el-select>
        <el-button type="primary" @click="page = 1; load()">查询</el-button></div></div>
    <el-table :data="data?.list ?? []" border size="small">
      <el-table-column prop="id" label="ID" width="70" />
      <el-table-column label="用户" width="120"><template #default="{ row }">{{ row.userName }} <span class="muted">#{{ row.userId }}</span></template></el-table-column>
      <el-table-column label="类型" width="100"><template #default="{ row }">{{ TYPES[row.taskType] ?? row.taskType }}<el-tag v-if="row.isDev" size="small" type="warning" class="dev-tag">开发</el-tag></template></el-table-column>
      <el-table-column label="状态" width="110"><template #default="{ row }"><el-tag :type="row.status === 'SUCCEEDED' ? 'success' : row.status === 'FAILED' ? 'danger' : 'info'" size="small">{{ row.status }}</el-tag></template></el-table-column>
      <el-table-column prop="projectId" label="项目" width="70" />
      <el-table-column prop="authorizationId" label="计费单元" width="90" />
      <el-table-column label="SDK 单元" width="150"><template #default="{ row }"><span class="mono">{{ row.sdkUnitId ?? "—" }}</span></template></el-table-column>
      <el-table-column label="错误" min-width="220"><template #default="{ row }"><span v-if="row.errorCode" class="mono">{{ row.errorCode }}</span> {{ row.errorMessage ?? "" }}</template></el-table-column>
      <el-table-column label="更新" width="160"><template #default="{ row }">{{ time(row.updatedAt) }}</template></el-table-column>
    </el-table>
    <div class="pager"><el-pagination v-model:current-page="page" layout="total, prev, pager, next" :total="data?.total ?? 0" :page-size="20" @current-change="load" /></div>
  </div>
</template>
