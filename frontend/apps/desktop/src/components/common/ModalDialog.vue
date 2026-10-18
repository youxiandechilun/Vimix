<script setup lang="ts">
import { nextTick, onBeforeUnmount, ref, watch } from "vue";
import VIcon from "./VIcon.vue";

/** 模态层：打开时焦点移入，Esc 关闭，关闭后焦点回到打开前元素；底层页面状态保留。 */
const props = withDefaults(defineProps<{ open: boolean; title: string; width?: number; drawer?: boolean }>(), { width: 560, drawer: false });
const emit = defineEmits<{ close: [] }>();
const panel = ref<HTMLElement | null>(null);
let previous: Element | null = null;

function onKey(event: KeyboardEvent): void {
  if (event.key === "Escape") emit("close");
}

watch(() => props.open, async (open) => {
  if (open) {
    previous = document.activeElement;
    document.addEventListener("keydown", onKey);
    await nextTick();
    const focusable = panel.value?.querySelector<HTMLElement>("input, textarea, select, button:not(.x)");
    (focusable ?? panel.value)?.focus();
  } else {
    document.removeEventListener("keydown", onKey);
    if (previous instanceof HTMLElement) previous.focus();
  }
}, { immediate: true });

onBeforeUnmount(() => document.removeEventListener("keydown", onKey));
</script>

<template>
  <Teleport to="body">
    <div v-if="open" class="mask" :class="{ drawer }" @mousedown.self="emit('close')">
      <section ref="panel" class="panel" role="dialog" aria-modal="true" :aria-label="title" tabindex="-1"
               :style="{ width: width + 'px' }">
        <header>
          <h2>{{ title }}</h2>
          <button type="button" class="x" aria-label="关闭" @click="emit('close')"><VIcon name="close" /></button>
        </header>
        <div class="body"><slot /></div>
        <footer v-if="$slots.footer"><slot name="footer" /></footer>
      </section>
    </div>
  </Teleport>
</template>

<style scoped>
.mask { position: fixed; inset: 0; background: rgba(18, 30, 24, 0.32); display: grid; place-items: center; z-index: 100; }
.panel { max-width: calc(100vw - 48px); max-height: calc(100vh - 64px); display: flex; flex-direction: column;
  background: var(--surface); border-radius: 16px; box-shadow: var(--shadow-lg); outline: none; }
.drawer { place-items: stretch end; }
.drawer .panel { max-height: 100vh; height: 100vh; border-radius: 16px 0 0 16px; }
header { display: flex; align-items: center; justify-content: space-between; padding: 18px 22px 8px; }
h2 { margin: 0; font-size: 18px; }
.x { border: 0; background: none; color: var(--muted); padding: 6px; border-radius: 8px; }
.x:hover { background: var(--bg-mint); }
.body { padding: 8px 22px 18px; overflow: auto; }
footer { display: flex; flex-wrap: wrap; justify-content: flex-end; gap: 10px; padding: 14px 22px 18px; border-top: 1px solid var(--border); }
</style>
