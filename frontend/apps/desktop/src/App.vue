<script setup lang="ts">
import WindowChrome from "@/components/common/WindowChrome.vue";
import WindowControls from "@/components/common/WindowControls.vue";
import ToastHost from "@/components/common/ToastHost.vue";
</script>

<template>
  <RouterView />
  <WindowChrome />
  <WindowControls />
  <ToastHost />
</template>
