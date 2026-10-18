<script setup lang="ts">
/** 左上统一品牌：绿色 V 标志、Vimix 与“AI 视频创作”副标题。 */
withDefaults(defineProps<{ compact?: boolean }>(), { compact: false });
</script>

<template>
  <div class="brand" :class="{ compact }">
    <svg class="mark" viewBox="0 0 48 48" aria-hidden="true">
      <defs>
        <linearGradient id="vimix-g" x1="0" y1="0" x2="1" y2="1">
          <stop offset="0" stop-color="#3dbb7a" />
          <stop offset="1" stop-color="#0f5a35" />
        </linearGradient>
      </defs>
      <path d="M3 15h11l9.5 19-4.6 8.4z" fill="#3dbb7a" />
      <path d="M33 5h12L28.5 42h-9.6z" fill="url(#vimix-g)" />
    </svg>
    <div class="words">
      <div class="name">Vimix</div>
      <div class="sub">AI 视频创作</div>
    </div>
  </div>
</template>

<style scoped>
.brand { display: flex; align-items: center; gap: 10px; }
.mark { width: 40px; height: 40px; }
.name { font-size: 26px; font-weight: 800; letter-spacing: .2px; line-height: 1; }
.sub { font-size: 14px; color: var(--muted); margin-top: 4px; }
.compact .mark { width: 32px; height: 32px; }
.compact .name { font-size: 22px; }
</style>
