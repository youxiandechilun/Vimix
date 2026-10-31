<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, useId, watch } from "vue";
import VIcon from "@/components/common/VIcon.vue";
import type { CanvasPlacement } from "@/stores/ui";
import type { PlanSummary } from "@/types/content";

/** 工作台顶部：创作模式、画布显示与布局、辅助栏和会话操作。 */
const props = withDefaults(defineProps<{ crumbs: string[]; plan: PlanSummary | null; mode: "SAME_STYLE" | "REFERENCE"; panelOpen: boolean; hasProject: boolean;
  deleting?: boolean; deleteDisabled?: boolean; busy?: boolean; canvasBusy?: boolean; canvasOpen?: boolean; canvasPlacement?: CanvasPlacement }>(),
{ canvasOpen: false, canvasPlacement: "right" });
const emit = defineEmits<{ mode: [mode: "SAME_STYLE" | "REFERENCE"]; togglePanel: []; openPlan: []; openCanvas: [];
  canvasPlacement: [value: CanvasPlacement]; repeat: []; remove: []; saveScript: []; audio: []; imageDesign: []; preparePlan: [] }>();
type HeaderMenu = "layout" | "more";
const menu = ref<HeaderMenu | null>(null);
const menuRoot = ref<HTMLElement | null>(null);
const layoutTrigger = ref<HTMLButtonElement | null>(null);
const moreTrigger = ref<HTMLButtonElement | null>(null);
const layoutMenuId = useId();
const moreMenuId = useId();
const canvasDisabled = computed(() => !!(props.deleting || props.busy || props.canvasBusy));
const layoutOptions: { value: CanvasPlacement; label: string }[] = [
  { value: "right", label: "聊天居中，画布在右" },
  { value: "center", label: "画布居中，聊天在右" },
];

function trigger(kind: HeaderMenu): HTMLButtonElement | null {
  return kind === "layout" ? layoutTrigger.value : moreTrigger.value;
}

function closeMenu(restoreFocus = false): void {
  const kind = menu.value;
  menu.value = null;
  if (kind && restoreFocus) trigger(kind)?.focus();
}

async function openMenu(kind: HeaderMenu, index?: number): Promise<void> {
  if (kind === "layout" && canvasDisabled.value) return;
  menu.value = kind;
  await nextTick();
  if (menu.value !== kind) return;
  const controls = [...(menuRoot.value?.querySelectorAll<HTMLButtonElement>("button:not(:disabled)") ?? [])];
  const initial = index ?? (kind === "layout" ? layoutOptions.findIndex(option => option.value === props.canvasPlacement) : 0);
  controls[initial < 0 ? controls.length - 1 : initial]?.focus();
}

function onOutside(event: MouseEvent): void {
  const target = event.target as Node | null;
  if (menu.value && target && !menuRoot.value?.contains(target) && !trigger(menu.value)?.contains(target)) closeMenu();
}

function onEscape(event: KeyboardEvent): void {
  if (menu.value && event.key === "Escape") { event.preventDefault(); closeMenu(true); }
}

function onMenuKey(event: KeyboardEvent): void {
  if (event.key === "Tab") { closeMenu(true); return; }
  const controls = [...(menuRoot.value?.querySelectorAll<HTMLButtonElement>("button:not(:disabled)") ?? [])];
  if (!controls.length) return;
  const current = controls.findIndex(control => control === document.activeElement);
  let index: number;
  if (event.key === "ArrowDown") index = (current + 1) % controls.length;
  else if (event.key === "ArrowUp") index = (current - 1 + controls.length) % controls.length;
  else if (event.key === "Home") index = 0;
  else if (event.key === "End") index = controls.length - 1;
  else return;
  event.preventDefault();
  controls[index]?.focus();
}

function choosePlacement(value: CanvasPlacement): void {
  if (canvasDisabled.value) return;
  closeMenu(true);
  emit("canvasPlacement", value);
}
watch(canvasDisabled, value => { if (value && menu.value === "layout") closeMenu(); });
onMounted(() => {
  document.addEventListener("mousedown", onOutside);
  document.addEventListener("keydown", onEscape);
});
onBeforeUnmount(() => {
  document.removeEventListener("mousedown", onOutside);
  document.removeEventListener("keydown", onEscape);
});
</script>

<template>
  <header class="head drag">
    <div class="crumbs no-drag">
      <VIcon name="panel" :size="18" class="muted" />
      <template v-for="(c, i) in crumbs" :key="i"><span v-if="i" class="slash">/</span><strong>{{ c }}</strong></template>
      <button v-if="plan" type="button" class="status" @click="emit('openPlan')">
        <VIcon name="file" :size="14" />查看方案 <span class="plan-state">{{ plan.status === "CONFIRMED" ? `v${plan.versionNo} · 已确认` : `v${plan.versionNo} · 草稿` }}</span><VIcon name="arrow-right" :size="14" />
      </button>
      <button v-else-if="hasProject" type="button" class="status" :disabled="canvasDisabled" @click="emit('preparePlan')">
        <VIcon name="wand" :size="14" />生成方案
      </button>
    </div>
    <div class="actions no-drag">
      <button type="button" class="mode" :disabled="deleting || busy" :class="{ on: mode === 'SAME_STYLE' }" :aria-pressed="mode === 'SAME_STYLE'" @click="emit('mode', 'SAME_STYLE')">
        <VIcon name="play" :size="20" />同风格创作</button>
      <button type="button" class="mode" :disabled="deleting || busy" :class="{ on: mode === 'REFERENCE' }" :aria-pressed="mode === 'REFERENCE'" @click="emit('mode', 'REFERENCE')">
        <VIcon name="link" :size="20" />参考视频复刻</button>
      <div class="canvas-controls">
        <button type="button" class="canvas" :disabled="canvasDisabled" :aria-busy="canvasBusy" :aria-pressed="canvasOpen"
                :title="canvasOpen ? '隐藏元素画布' : '显示元素画布'" @click="emit('openCanvas')">
          <VIcon name="layers" :size="18" />{{ canvasBusy ? '正在打开…' : '元素画布' }}</button>
        <button ref="layoutTrigger" type="button" class="canvas-layout" :disabled="canvasDisabled" aria-label="元素画布布局" title="元素画布布局"
                aria-haspopup="menu" :aria-expanded="menu === 'layout'" :aria-controls="menu === 'layout' ? layoutMenuId : undefined"
                @click="menu === 'layout' ? closeMenu(true) : openMenu('layout')" @keydown.down.prevent="openMenu('layout', 0)" @keydown.up.prevent="openMenu('layout', -1)">
          <VIcon name="chevron-down" :size="14" /></button>
        <div v-if="menu === 'layout'" :id="layoutMenuId" ref="menuRoot" class="menu layout-menu" role="menu" aria-label="元素画布布局" @keydown="onMenuKey">
          <button v-for="option in layoutOptions" :key="option.value" type="button" role="menuitemradio" tabindex="-1"
                  :aria-checked="canvasPlacement === option.value" :disabled="canvasDisabled" @click="choosePlacement(option.value)">
            <span class="layout-check" aria-hidden="true"><VIcon v-if="canvasPlacement === option.value" name="check" :size="16" /></span>{{ option.label }}</button>
        </div>
      </div>
      <button type="button" class="icon" :aria-pressed="panelOpen" :aria-label="panelOpen ? '隐藏辅助栏' : '展开辅助栏'" @click="emit('togglePanel')">
        <VIcon name="panel" :size="18" /></button>
      <button ref="moreTrigger" type="button" class="icon plain" aria-label="更多操作" aria-haspopup="menu" :aria-expanded="menu === 'more'"
              :aria-controls="menu === 'more' ? moreMenuId : undefined" @click="menu === 'more' ? closeMenu(true) : openMenu('more')"
              @keydown.down.prevent="openMenu('more', 0)" @keydown.up.prevent="openMenu('more', -1)"><VIcon name="more" :size="20" :stroke="3" /></button>
      <div v-if="menu === 'more'" :id="moreMenuId" ref="menuRoot" class="menu" role="menu" aria-label="会话操作" @keydown="onMenuKey">
        <button type="button" role="menuitem" tabindex="-1" :disabled="deleting" @click="closeMenu(true); emit('imageDesign')"><VIcon name="image" />设计海报／宣传图</button>
        <button type="button" role="menuitem" tabindex="-1" :disabled="!hasProject || deleting" @click="closeMenu(true); emit('audio')"><VIcon name="audio" />声音与口播</button>
        <button type="button" role="menuitem" tabindex="-1" :disabled="!hasProject || deleting" @click="closeMenu(true); emit('repeat')"><VIcon name="refresh" />生成流程</button>
        <button type="button" role="menuitem" tabindex="-1" :disabled="!plan || deleting" @click="closeMenu(true); emit('openPlan')"><VIcon name="file" />文案与分镜</button>
        <button type="button" role="menuitem" tabindex="-1" :disabled="!plan || deleting" @click="closeMenu(true); emit('saveScript')"><VIcon name="download" />保存最终文案到作品库</button>
        <button type="button" role="menuitem" tabindex="-1" class="danger" :disabled="!hasProject || deleting || deleteDisabled" @click="closeMenu(true); emit('remove')"><VIcon name="trash" />{{ deleting ? '删除中…' : '删除本会话' }}</button>
      </div>
    </div>
  </header>
</template>

<style scoped>
.head { min-height: var(--brand-height); display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 8px 12px; padding: 38px 28px 12px; flex: none; }
.crumbs { display: flex; flex: 1 1 160px; align-items: center; gap: 10px; font-size: 15px; min-width: 0; overflow: hidden; white-space: nowrap; }
.crumbs strong { font-weight: 500; min-width: 0; overflow: hidden; text-overflow: ellipsis; }
.crumbs > svg, .slash { flex: none; }
.slash { color: var(--faint); }
.status { display: inline-flex; align-items: center; gap: 4px; height: 32px; padding: 0 12px; border-radius: 8px; border: 1px solid var(--border); background: var(--surface); font-size: 13px; color: var(--text-2); margin-left: 8px; }
.status { flex: none; color: var(--text); font-weight: 600; cursor: pointer; }.status:hover:not(:disabled) { background: var(--primary-soft); }.status:focus-visible { outline: 2px solid var(--primary-text); outline-offset: 2px; }.plan-state { color: var(--text-2); font-weight: 400; }
.actions { display: flex; flex: none; align-items: center; gap: 4px; position: relative; max-width: 100%; }
.mode { display: inline-flex; align-items: center; gap: 6px; height: 36px; padding: 0 12px; border-radius: 8px; border: 0; background: transparent; font-size: 14px; color: var(--muted); font-weight: 400; white-space: nowrap; transition: background-color var(--mode-motion-duration) var(--mode-motion-easing), color var(--mode-motion-duration) var(--mode-motion-easing); }
.mode:hover { background: var(--bg-mint); color: var(--text); }
.mode.on { background: var(--primary-soft); color: var(--text); font-weight: 500; }
.canvas-controls { display: inline-flex; flex: none; position: relative; border: 1px solid var(--border); border-radius: 8px; background: var(--surface); }
.canvas { display: inline-flex; align-items: center; gap: 6px; min-height: 34px; padding: 0 10px; border: 0; border-radius: 7px 0 0 7px; background: transparent; color: var(--text); font-size: 13px; white-space: nowrap; }
.canvas-layout { width: 28px; min-height: 34px; padding: 0; display: grid; place-items: center; border: 0; border-left: 1px solid var(--border); border-radius: 0 7px 7px 0; background: transparent; color: var(--muted); }
.canvas:hover:not(:disabled), .canvas-layout:hover:not(:disabled), .canvas[aria-pressed="true"], .canvas-layout[aria-expanded="true"] { background: var(--primary-soft); color: var(--text); }
.canvas:disabled, .canvas-layout:disabled, .mode:disabled { color: var(--faint); cursor: default; }
.canvas:focus-visible, .canvas-layout:focus-visible, .icon:focus-visible, .mode:focus-visible, .menu button:focus-visible { outline: 2px solid var(--primary-text); outline-offset: 2px; }
.icon { width: 32px; height: 32px; border-radius: 8px; border: 0; background: transparent; color: var(--muted); display: grid; place-items: center; }
.icon:hover { background: var(--bg-mint); color: var(--text); }
.icon.plain { border: 0; background: none; }
.icon[aria-pressed="true"] { color: var(--primary-text); }
.menu { position: absolute; right: 0; top: calc(100% + 8px); z-index: 30; width: 210px; max-width: calc(100vw - 40px); background: var(--surface); border: 1px solid var(--border); border-radius: 12px; box-shadow: var(--shadow-lg); padding: 6px; }
.menu button { width: 100%; display: flex; align-items: center; gap: 8px; padding: 10px; border: 0; background: none; border-radius: 8px; font-size: 14px; text-align: left; }
.menu button:hover:not(:disabled) { background: var(--bg-mint); }
.menu button:disabled { color: var(--faint); }
.menu .danger { color: var(--danger); }
.layout-menu { width: 226px; }
.layout-check { width: 16px; height: 16px; display: grid; place-items: center; flex: none; }
@media (max-width: 1400px) {
  .head { padding-inline: 20px; }
  .actions { flex-wrap: wrap; }
  .mode { gap: 4px; padding-inline: 8px; font-size: 13px; }
  .mode > svg { width: 18px; height: 18px; }
}
@media (prefers-reduced-motion: reduce) { .mode { transition: none; } }
</style>
