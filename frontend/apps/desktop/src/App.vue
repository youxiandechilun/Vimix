<script setup lang="ts">
import WindowChrome from "@/components/common/WindowChrome.vue";
import WindowControls from "@/components/common/WindowControls.vue";
import ToastHost from "@/components/common/ToastHost.vue";
import PageTransition from "@/components/common/PageTransition.vue";
</script>

<template>
  <RouterView v-slot="{ Component }"><PageTransition><component :is="Component" /></PageTransition></RouterView>
  <WindowChrome />
  <WindowControls />
  <ToastHost />
</template>
