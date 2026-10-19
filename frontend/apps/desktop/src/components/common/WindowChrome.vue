<script setup lang="ts">
/**
 * 无边框窗口的通用拖动与缩放：
 * - 顶部 32px 拖动条覆盖所有页面（窗口控制按钮在其上层，不受影响），双击可最大化／还原；
 * - 四周 6px 边缘与四角保持非拖动区，让系统原生的缩放命中检测生效（拖动区贴边会吞掉缩放）。
 * 页面自身的 .drag 区域仍可拖动，交互元素需 .no-drag。
 */
</script>

<template>
  <div class="chrome" aria-hidden="true">
    <div class="titlebar" />
    <div class="edge top" /><div class="edge bottom" /><div class="edge left" /><div class="edge right" />
  </div>
</template>

<style scoped>
.chrome { position: fixed; inset: 0; pointer-events: none; z-index: 40; }
.titlebar { position: absolute; top: 0; left: 0; right: 170px; height: 32px; -webkit-app-region: drag; pointer-events: auto; }
.edge { position: absolute; -webkit-app-region: no-drag; pointer-events: none; }
.top { top: 0; left: 0; right: 0; height: 6px; }
.bottom { bottom: 0; left: 0; right: 0; height: 6px; }
.left { top: 0; bottom: 0; left: 0; width: 6px; }
.right { top: 0; bottom: 0; right: 0; width: 6px; }
</style>
