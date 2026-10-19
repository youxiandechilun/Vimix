<script setup lang="ts">
import brandMark from "@vimix/brand/mark.svg";

/** 左上统一品牌：绿色 V 标志、Vimix 与“AI 视频创作”副标题。 */
withDefaults(defineProps<{ compact?: boolean }>(), { compact: false });
</script>

<template>
  <div class="brand" :class="{ compact }">
    <img class="mark" :src="brandMark" alt="" width="40" height="40" />
    <div class="words">
      <div class="name">Vimix</div>
      <div class="sub">AI 视频创作</div>
    </div>
  </div>
</template>

<style scoped>
.brand { display: flex; align-items: center; gap: 10px; }
.mark { display: block; flex: none; width: 40px; height: 40px; }
.name { font-size: 26px; font-weight: 800; letter-spacing: .2px; line-height: 1; }
.sub { font-size: 14px; color: var(--muted); margin-top: 4px; }
.compact .mark { width: 32px; height: 32px; }
.compact .name { font-size: 22px; }
</style>
