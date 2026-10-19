<script setup lang="ts">
import { ref } from "vue";
import AdminDialog from "@/components/AdminDialog.vue";
import type { AdminDialogHandle } from "@/components/admin-dialog";

defineProps<{
  title: string;
  description: string;
  rows: readonly { label: string; value: string }[];
}>();
const emit = defineEmits<{ close: [] }>();
const dialogRef = ref<AdminDialogHandle>();

async function close(): Promise<void> { await dialogRef.value?.close(); }
</script>

<template>
  <AdminDialog ref="dialogRef" :title="`${title} · 数据明细`" width="min(680px, calc(100vw - 32px))" align-center @closed="emit('close')">
    <p v-if="description" class="chart-data__description">{{ description }}</p>
    <p class="chart-data__count">共 {{ rows.length }} 项</p>
    <dl v-if="rows.length" class="chart-data__rows" tabindex="0" :aria-label="`${title}数据明细`">
      <div v-for="(row, index) in rows" :key="`${index}-${row.label}`"><dt>{{ row.label }}</dt><dd>{{ row.value }}</dd></div>
    </dl>
    <el-empty v-else description="当前范围暂无数据" :image-size="64" />
    <template #footer><el-button @click="close">关闭</el-button></template>
  </AdminDialog>
</template>

<style scoped>
.chart-data__description { margin: 0 0 12px; color: #606266; line-height: 1.6; }
.chart-data__count { margin: 0 0 8px; color: #606266; font-size: 12px; }
.chart-data__rows { max-height: min(50dvh, 420px); overflow-y: auto; margin: 0; overscroll-behavior: contain; }
.chart-data__rows > div { display: flex; gap: 20px; justify-content: space-between; padding: 10px 4px; border-bottom: 1px solid var(--vx-border); }
.chart-data__rows dt { min-width: 0; color: #606266; overflow-wrap: anywhere; }
.chart-data__rows dd { flex: 0 1 75%; min-width: 0; margin: 0; color: #303133; text-align: right; overflow-wrap: anywhere; }
.chart-data__rows:focus-visible { outline: 2px solid var(--el-color-primary); outline-offset: 2px; }
@media (max-width: 560px) {
  .chart-data__rows > div { flex-direction: column; gap: 4px; }
  .chart-data__rows dd { text-align: left; }
}
</style>
