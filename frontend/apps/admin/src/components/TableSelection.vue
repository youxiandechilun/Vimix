<script setup lang="ts">
defineProps<{ count: number }>();
defineEmits<{ clear: [] }>();
</script>

<template>
  <div class="table-selection">
    <span role="status" aria-live="polite" aria-atomic="true">已选 <strong>{{ count }}</strong> 项</span>
    <el-button size="small" :disabled="count === 0" @click="$emit('clear')">清除选择</el-button>
  </div>
</template>

<style scoped>
.table-selection { display: flex; align-items: center; gap: 12px; min-height: 32px; margin-block-end: 12px; font-size: 13px; }
</style>
