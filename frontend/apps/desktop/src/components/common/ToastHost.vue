<script setup lang="ts">
import { useToast } from "@/stores/toast";
import VIcon from "./VIcon.vue";

const toast = useToast();
</script>

<template>
  <div class="toasts" role="status" aria-live="polite">
    <div v-for="t in toast.items" :key="t.id" class="toast" :class="t.kind">
      <VIcon :name="t.kind === 'success' ? 'check-circle' : t.kind === 'error' ? 'alert' : 'info'" />
      <span>{{ t.text }}</span>
    </div>
  </div>
</template>

<style scoped>
.toasts { position: fixed; top: 52px; left: 50%; transform: translateX(-50%); display: flex; flex-direction: column; gap: 8px; z-index: 200; }
.toast { display: flex; align-items: center; gap: 8px; padding: 10px 16px; border-radius: 10px; background: var(--surface);
  box-shadow: var(--shadow-lg); border: 1px solid var(--border); font-size: 14px; max-width: 560px; }
.success { color: var(--primary-text); }
.error { color: var(--danger); }
.info { color: var(--info); }
</style>
