<script setup lang="ts">
import { ref } from 'vue';
import AdminDialog from '@/components/AdminDialog.vue';
import type { AdminDialogHandle } from '@/components/admin-dialog';
import type { LocalModel } from './api';

defineProps<{ model: LocalModel }>();
const emit = defineEmits<{ close: [] }>();
const dialogRef = ref<AdminDialogHandle>();
const close = async (): Promise<void> => { await dialogRef.value?.close(); };
</script>

<template>
  <AdminDialog ref="dialogRef" :title="`${model.displayName} · 语音转文字`" width="min(640px, calc(100vw - 32px))" :before-close="close" @closed="emit('close')">
    <el-descriptions :column="1" border>
      <el-descriptions-item label="执行引擎">{{ model.engine }}</el-descriptions-item>
      <el-descriptions-item label="默认模型">large-v3 · CUDA／float16</el-descriptions-item>
      <el-descriptions-item label="启动方式">本机按需启动</el-descriptions-item>
      <el-descriptions-item label="服务 URL / API Key">无需配置</el-descriptions-item>
      <el-descriptions-item label="本机转写积分">不扣积分</el-descriptions-item>
      <el-descriptions-item label="可用性"><el-tag type="warning">未检测</el-tag></el-descriptions-item>
    </el-descriptions>
    <p class="form-note">{{ model.note }}</p>
    <template #footer><el-button @click="close">关闭</el-button></template>
  </AdminDialog>
</template>
