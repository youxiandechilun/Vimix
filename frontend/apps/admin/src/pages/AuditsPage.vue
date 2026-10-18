<script setup lang="ts">
import { onMounted, ref } from "vue";
import { api, run, time, type PageResult } from "@/api";

interface Audit { id: number; adminId: number | null; adminName: string | null; action: string; targetType: string; targetId: string; reason: string | null; detail: string | null; createdAt: string }
const page = ref(1);
const data = ref<PageResult<Audit> | null>(null);
async function load(): Promise<void> {
  data.value = await run(() => api.get<PageResult<Audit>>(`/audits?page=${page.value}&pageSize=30`));
}
onMounted(load);
</script>

<template>
  <div class="page">
    <div class="page-head"><h2>审计日志</h2><el-button @click="load">刷新</el-button></div>
    <el-table :data="data?.list ?? []" border size="small">
      <el-table-column label="时间" width="160"><template #default="{ row }">{{ time(row.createdAt) }}</template></el-table-column>
      <el-table-column label="管理员" width="120"><template #default="{ row }">{{ row.adminName ?? "系统" }}</template></el-table-column>
      <el-table-column label="操作" width="170"><template #default="{ row }"><span class="mono">{{ row.action }}</span></template></el-table-column>
      <el-table-column label="对象" width="190"><template #default="{ row }">{{ row.targetType }} #{{ row.targetId }}</template></el-table-column>
      <el-table-column prop="reason" label="原因" min-width="160" />
      <el-table-column prop="detail" label="摘要" min-width="220" />
    </el-table>
    <div class="pager"><el-pagination v-model:current-page="page" layout="total, prev, pager, next" :total="data?.total ?? 0" :page-size="30" @current-change="load" /></div>
  </div>
</template>
