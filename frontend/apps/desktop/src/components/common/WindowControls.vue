<script setup lang="ts">
import { ref } from "vue";
import VIcon from "./VIcon.vue";

/** 无边框窗口的最小化／最大化／关闭；保留正常桌面窗口操作。 */
const maximized = ref(false);
const desktop = window.vimixDesktop;
desktop?.onWindowState((s) => { maximized.value = s.maximized; });

function minimize(): void {
  void desktop?.minimize();
}

async function toggle(): Promise<void> {
  maximized.value = (await desktop?.toggleMaximize()) ?? false;
}

function close(): void {
  void desktop?.close();
}
</script>

<template>
  <div class="controls no-drag">
    <button type="button" aria-label="最小化" @click="minimize"><VIcon name="minimize" :size="16" /></button>
    <button type="button" :aria-label="maximized ? '还原' : '最大化'" @click="toggle"><VIcon :name="maximized ? 'restore' : 'maximize'" :size="15" /></button>
    <button type="button" class="close" aria-label="关闭" @click="close"><VIcon name="close" :size="17" /></button>
  </div>
</template>

<style scoped>
.controls { position: fixed; top: 0; right: 0; display: flex; z-index: 50; background: var(--bg); }
button { width: 52px; height: 38px; border: 0; background: transparent; color: var(--text-2); display: grid; place-items: center; }
button:hover { background: var(--surface-muted); }
.close:hover { background: #e5484d; color: #fff; }
</style>
