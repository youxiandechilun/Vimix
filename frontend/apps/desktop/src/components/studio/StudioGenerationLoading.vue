<script setup lang="ts">
defineProps<{ message: string; elapsed: string; progress: number | null }>();
</script>

<template>
  <div class="generation-loading">
    <div class="spinner-frame" aria-hidden="true"><span class="spinner" /></div>
    <p class="loading-title" role="status" aria-live="polite" aria-atomic="true">{{ message }}</p>
    <div class="loading-details" aria-live="off">
      <span>已等待 {{ elapsed }}</span>
      <span v-if="progress !== null" class="detail-separator" aria-hidden="true">·</span>
      <span v-if="progress !== null">{{ progress }}%</span>
    </div>
    <div v-if="progress !== null" class="loading-track" role="progressbar" aria-label="生成进度" :aria-valuenow="progress" aria-valuemin="0" aria-valuemax="100"><span :style="{ width: progress + '%' }" /></div>
  </div>
</template>

<style scoped>
.generation-loading { flex: 1; min-height: 280px; width: 100%; display: flex; flex-direction: column; align-items: center; justify-content: center; text-align: center; padding: 32px 24px; background: var(--primary-soft); border-radius: 10px; }
.spinner-frame { width: 76px; height: 76px; display: grid; place-items: center; border-radius: 50%; background: var(--surface); box-shadow: 0 8px 28px rgba(0, 0, 0, .06); }
.spinner { width: 38px; height: 38px; border: 3px solid var(--border-strong); border-top-color: var(--text); border-radius: 50%; animation: generation-spin 1s linear infinite; }
.loading-title { color: var(--text); font-size: 15px; font-weight: 500; line-height: 1.6; margin: 20px 0 7px; }
.loading-details { display: flex; align-items: center; justify-content: center; gap: 9px; color: var(--muted); font-size: 12px; font-variant-numeric: tabular-nums; }
.detail-separator { color: var(--faint); }
.loading-track { width: min(160px, 70%); height: 3px; margin-top: 16px; overflow: hidden; border-radius: 3px; background: var(--border); }
.loading-track > span { display: block; height: 100%; background: var(--text); transition: width .25s ease; }
@keyframes generation-spin { to { transform: rotate(360deg); } }
@media (prefers-reduced-motion: reduce) { .spinner { animation: none; } .loading-track > span { transition: none; } }
</style>
