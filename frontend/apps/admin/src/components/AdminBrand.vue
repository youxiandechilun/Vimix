<script setup lang="ts">
import brandMark from "@vimix/brand/mark.svg";

withDefaults(defineProps<{ inverted?: boolean; large?: boolean }>(), {
  inverted: false,
  large: false,
});
</script>

<template>
  <div class="admin-brand" :class="{ inverted, large }" role="img" aria-label="Vimix 管理后台">
    <img class="brand-mark" :src="brandMark" alt="" width="32" height="32" />
    <div class="brand-words" aria-hidden="true">
      <span class="brand-name">Vimix</span>
      <span class="brand-description">管理后台</span>
    </div>
  </div>
</template>

<style scoped>
.admin-brand { display: inline-flex; align-items: center; gap: 10px; color: #303133; }
.brand-mark { display: block; flex: none; width: 32px; height: 32px; }
.brand-words { display: flex; flex-direction: column; gap: 3px; }
.brand-name { font-size: 22px; font-weight: 700; line-height: 1; letter-spacing: .2px; }
.brand-description { color: #606266; font-size: 12px; line-height: 1.2; font-weight: 400; }
.inverted { color: #fff; }
.inverted .brand-description { color: #b8c6d4; }
.large { gap: 12px; }
.large .brand-mark { width: 44px; height: 44px; }
.large .brand-name { font-size: 28px; }
.large .brand-description { font-size: 13px; }
</style>
