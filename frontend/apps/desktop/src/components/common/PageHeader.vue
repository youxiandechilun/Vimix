<script setup lang="ts">
defineProps<{ title: string; description?: string }>();
</script>

<template>
  <header class="page-header drag">
    <div class="page-heading">
      <h1 class="page-title">{{ title }}</h1>
      <p v-if="description" class="page-description">{{ description }}</p>
    </div>
    <div v-if="$slots.default" class="page-actions no-drag"><slot /></div>
  </header>
</template>

<style scoped>
.page-header { flex: none; display: flex; align-items: center; justify-content: space-between; gap: 20px; padding-top: 44px; margin-bottom: 20px; min-width: 0; }
.page-heading { min-width: 0; }
.page-title { margin: 0; font-size: 28px; line-height: 36px; font-weight: 700; letter-spacing: -.5px; overflow-wrap: anywhere; }
.page-description { margin: 7px 0 0; color: var(--muted); font-size: 14px; line-height: 22px; }
.page-actions { display: flex; align-items: center; flex-wrap: wrap; justify-content: flex-end; gap: 10px; flex: none; }
@media (max-width: 1050px) {
  .page-header { align-items: flex-start; flex-wrap: wrap; gap: 14px; }
  .page-actions { justify-content: flex-start; }
}
</style>
