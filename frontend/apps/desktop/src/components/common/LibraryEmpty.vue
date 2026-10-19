<script setup lang="ts">
import VIcon from "./VIcon.vue";
defineProps<{ icon: string; title: string; description: string }>();
</script>
<template>
  <div class="library-empty card"><span class="library-empty-icon"><VIcon :name="icon" :size="32" :stroke="1.5" /></span><h2>{{ title }}</h2><p>{{ description }}</p><div class="row"><slot /></div></div>
</template>
<style scoped>
.library-empty { min-height: 320px; padding: 44px 24px; display: flex; flex-direction: column; align-items: center; justify-content: center; text-align: center; box-shadow: none; }
.library-empty-icon { width: 72px; height: 72px; display: grid; place-items: center; border-radius: 22px; background: var(--primary-soft); color: var(--primary-text); margin-bottom: 18px; }
h2 { font-size: 18px; font-weight: 600; margin: 0; } p { color: var(--muted); line-height: 1.7; margin: 10px 0 22px; max-width: 420px; }
</style>
