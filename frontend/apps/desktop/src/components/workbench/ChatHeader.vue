<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from "vue";
import VIcon from "@/components/common/VIcon.vue";
import type { PlanSummary } from "@/types/content";

/** 中央顶部：面包屑与方案状态、两种主模式切换（显示当前来源）、右辅助栏开关与更多操作。 */
defineProps<{ crumbs: string[]; plan: PlanSummary | null; mode: "SAME_STYLE" | "REFERENCE"; panelOpen: boolean; hasProject: boolean }>();
const emit = defineEmits<{ mode: [mode: "SAME_STYLE" | "REFERENCE"]; togglePanel: []; openPlan: []; repeat: []; remove: []; saveScript: [] }>();
const menu = ref(false);
const root = ref<HTMLElement | null>(null);
function onDoc(e: MouseEvent): void {
  if (root.value && !root.value.contains(e.target as Node)) menu.value = false;
}
onMounted(() => document.addEventListener("mousedown", onDoc));
onBeforeUnmount(() => document.removeEventListener("mousedown", onDoc));
</script>

<template>
  <header class="head drag">
    <div class="crumbs no-drag">
      <VIcon name="panel" :size="18" class="muted" />
      <template v-for="(c, i) in crumbs" :key="i"><span v-if="i" class="slash">/</span><strong>{{ c }}</strong></template>
      <button v-if="plan" type="button" class="status" @click="emit('openPlan')">
        {{ plan.status === "CONFIRMED" ? `方案 v${plan.versionNo} · 已确认` : "方案草稿" }}<VIcon name="chevron-down" :size="14" />
      </button>
    </div>
    <div class="actions no-drag" ref="root">
      <button type="button" class="mode" :class="{ on: mode === 'SAME_STYLE' }" :aria-pressed="mode === 'SAME_STYLE'" @click="emit('mode', 'SAME_STYLE')">
        <VIcon name="play" :size="20" />同风格创作</button>
      <button type="button" class="mode" :class="{ on: mode === 'REFERENCE' }" :aria-pressed="mode === 'REFERENCE'" @click="emit('mode', 'REFERENCE')">
        <VIcon name="link" :size="20" />参考视频复刻</button>
      <button type="button" class="icon" :aria-pressed="panelOpen" :aria-label="panelOpen ? '隐藏辅助栏' : '展开辅助栏'" @click="emit('togglePanel')">
        <VIcon name="panel" :size="18" /></button>
      <button type="button" class="icon plain" aria-label="更多操作" :aria-expanded="menu" @click="menu = !menu"><VIcon name="more" :size="20" :stroke="3" /></button>
      <div v-if="menu" class="menu">
        <button type="button" :disabled="!hasProject" @click="menu = false; emit('repeat')"><VIcon name="refresh" />重复任务配置</button>
        <button type="button" :disabled="!plan" @click="menu = false; emit('openPlan')"><VIcon name="file" />文案与分镜</button>
        <button type="button" :disabled="!plan" @click="menu = false; emit('saveScript')"><VIcon name="download" />保存最终文案到作品库</button>
        <button type="button" class="danger" :disabled="!hasProject" @click="menu = false; emit('remove')"><VIcon name="trash" />删除本会话</button>
      </div>
    </div>
  </header>
</template>

<style scoped>
.head { height: 100px; display: flex; align-items: center; justify-content: space-between; gap: 16px; padding: 22px 26px 0 26px; border-bottom: 1px solid var(--border); margin: 0 12px; flex: none; }
.crumbs { display: flex; flex: 1; align-items: center; gap: 10px; font-size: 18px; min-width: 0; overflow: hidden; white-space: nowrap; }
.crumbs strong { min-width: 0; overflow: hidden; text-overflow: ellipsis; }
.crumbs > svg, .slash { flex: none; }
.slash { color: var(--faint); }
.status { display: inline-flex; align-items: center; gap: 4px; height: 32px; padding: 0 12px; border-radius: 8px; border: 1px solid var(--border); background: var(--surface); font-size: 13px; color: var(--text-2); margin-left: 8px; }
.actions { display: flex; flex: none; align-items: center; gap: 10px; position: relative; }
.mode { display: inline-flex; align-items: center; gap: 8px; height: 46px; padding: 0 16px; border-radius: 10px; border: 1px solid var(--border); background: var(--surface); font-size: 15px; color: var(--text-2); font-weight: 600; white-space: nowrap; transition: background-color var(--mode-motion-duration) var(--mode-motion-easing), border-color var(--mode-motion-duration) var(--mode-motion-easing), color var(--mode-motion-duration) var(--mode-motion-easing); }
.mode:hover { border-color: var(--accent); }
.mode.on { background: var(--primary-soft); border-color: var(--accent); color: var(--text); }
.icon { width: 38px; height: 38px; border-radius: 9px; border: 1px solid var(--border); background: var(--surface); display: grid; place-items: center; }
.icon.plain { border: 0; background: none; }
.icon[aria-pressed="true"] { color: var(--primary-text); }
.menu { position: absolute; right: 0; top: 52px; z-index: 30; width: 210px; background: var(--surface); border: 1px solid var(--border); border-radius: 12px; box-shadow: var(--shadow-lg); padding: 6px; }
.menu button { width: 100%; display: flex; align-items: center; gap: 8px; padding: 10px; border: 0; background: none; border-radius: 8px; font-size: 14px; text-align: left; }
.menu button:hover:not(:disabled) { background: var(--bg-mint); }
.menu button:disabled { color: var(--faint); }
.menu .danger { color: var(--danger); }
@media (prefers-reduced-motion: reduce) { .mode { transition: none; } }
</style>
