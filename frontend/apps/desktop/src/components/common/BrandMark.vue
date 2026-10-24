<script setup lang="ts">
/** 客户端品牌标志跟随主题前景色，与 Vimix 和“AI 视频创作”副标题统一呈现。 */
withDefaults(defineProps<{ compact?: boolean }>(), { compact: false });
</script>

<template>
  <div class="brand" :class="{ compact }">
    <svg class="mark" viewBox="0 0 48 48" width="40" height="40" fill="currentColor" aria-hidden="true">
      <path d="M3 15h11l9.5 19-4.6 8.4z" />
      <path d="M33 5h12L28.5 42h-9.6z" />
    </svg>
    <div class="words">
      <div class="name">Vimix</div>
      <div class="sub">AI 视频创作</div>
    </div>
  </div>
</template>

<style scoped>
.brand { display: flex; align-items: center; gap: 10px; }
.mark { display: block; flex: none; width: 40px; height: 40px; color: var(--text); }
.name { font-size: 26px; font-weight: 800; letter-spacing: .2px; line-height: 1; }
.sub { font-size: 14px; color: var(--muted); margin-top: 4px; }
.compact .mark { width: 32px; height: 32px; }
.compact .name { font-size: 22px; }
</style>
