<script setup lang="ts">
import WindowControls from "@/components/common/WindowControls.vue";
import ToastHost from "@/components/common/ToastHost.vue";
</script>

<template>
  <RouterView />
  <WindowControls />
  <ToastHost />
</template>
