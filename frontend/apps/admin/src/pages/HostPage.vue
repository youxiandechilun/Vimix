<script setup lang="ts">
import { onMounted, ref } from "vue";
import { api, run } from "@/api";

/** Agent 宿主健康：SDK 版本、运行中的单元与模型密钥是否已配置（只显示是否存在，不显示值）。 */
const health = ref<Record<string, unknown> | null>(null);
async function load(): Promise<void> {
  health.value = await run(() => api.get<Record<string, unknown>>("/host"));
}
onMounted(load);
</script>

<template>
  <div class="page">
    <div class="page-head"><h2>Agent 宿主</h2><el-button @click="load">刷新</el-button></div>
    <el-descriptions v-if="health" :column="1" border>
      <el-descriptions-item v-for="(v, k) in health" :key="String(k)" :label="String(k)"><pre class="mono" style="margin: 0; white-space: pre-wrap">{{ typeof v === "object" ? JSON.stringify(v, null, 2) : v }}</pre></el-descriptions-item>
    </el-descriptions>
    <el-empty v-else description="宿主不可达" />
  </div>
</template>
