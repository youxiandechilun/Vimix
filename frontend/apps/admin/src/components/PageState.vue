<script setup lang="ts">
withDefaults(defineProps<{
  loading: boolean;
  error: string | null;
  empty?: boolean;
  emptyText?: string;
}>(), { empty: false, emptyText: "暂无数据" });
defineEmits<{ retry: [] }>();
</script>

<template>
  <section class="page-state" :aria-busy="loading">
    <el-alert v-if="error" class="resource-error" type="error" :closable="false" show-icon>
      <template #title>加载失败</template>
      <p role="alert">{{ error }}</p>
      <el-button type="primary" plain size="small" :loading="loading" @click="$emit('retry')">重新加载</el-button>
    </el-alert>
    <div v-loading="loading" element-loading-text="正在加载，请稍候" class="resource-content">
      <el-empty v-if="empty && !loading && !error" :description="emptyText" :image-size="72" />
      <slot v-else />
    </div>
  </section>
</template>

<style scoped>
.resource-error { margin-block-end: 16px; }
.resource-error p { margin: 4px 0 12px; overflow-wrap: anywhere; }
.resource-content { min-height: 120px; }
</style>
