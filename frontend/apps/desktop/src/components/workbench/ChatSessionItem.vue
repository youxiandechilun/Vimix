<script setup lang="ts">
import { nextTick, onBeforeUnmount, onMounted, ref, useId, watch } from "vue";
import { RouterLink, useRoute } from "vue-router";
import VIcon from "@/components/common/VIcon.vue";

const props = withDefaults(defineProps<{ project: { id: number; title: string }; active: boolean; busy?: boolean }>(), { busy: false });
const emit = defineEmits<{ fork: []; archive: [] }>();
const route = useRoute();
const menuId = useId();
const trigger = ref<HTMLButtonElement | null>(null);
const menu = ref<HTMLElement | null>(null);
const opened = ref(false);
const position = ref({ left: "0px", top: "0px" });
let initialFocus = 0;

function close(restoreFocus = false): void {
  opened.value = false;
  if (restoreFocus) trigger.value?.focus();
}

function locate(): void {
  if (!opened.value || !trigger.value || !menu.value) return;
  const anchor = trigger.value.getBoundingClientRect();
  const bounds = menu.value.getBoundingClientRect();
  if (anchor.bottom <= 0 || anchor.top >= window.innerHeight) { close(); return; }
  const left = Math.max(8, Math.min(anchor.right - bounds.width, window.innerWidth - bounds.width - 8));
  const top = anchor.bottom + bounds.height + 6 <= window.innerHeight - 8
    ? anchor.bottom + 6 : Math.max(8, anchor.top - bounds.height - 6);
  position.value = { left: `${left}px`, top: `${top}px` };
}

function items(): HTMLButtonElement[] {
  return [...(menu.value?.querySelectorAll<HTMLButtonElement>('button[role="menuitem"]:not(:disabled)') ?? [])];
}

function open(index = 0): void {
  if (props.busy) return;
  initialFocus = index;
  opened.value = true;
}

watch(opened, async value => {
  if (!value) return;
  await nextTick();
  if (!opened.value) return;
  locate();
  const controls = items();
  controls[initialFocus < 0 ? controls.length - 1 : initialFocus]?.focus();
});
watch(() => route.fullPath, () => close());
watch(() => props.busy, value => { if (value) close(); });

function onOutside(event: MouseEvent): void {
  const target = event.target as Node | null;
  if (target && !trigger.value?.contains(target) && !menu.value?.contains(target)) close();
}

function onEscape(event: KeyboardEvent): void {
  if (opened.value && event.key === "Escape") { event.preventDefault(); close(true); }
}

function onMenuKey(event: KeyboardEvent): void {
  if (event.key === "Tab") { close(true); return; }
  const controls = items();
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

function act(kind: "fork" | "archive"): void {
  if (props.busy) return;
  close(true);
  if (kind === "fork") emit("fork");
  else emit("archive");
}

onMounted(() => {
  document.addEventListener("mousedown", onOutside);
  document.addEventListener("keydown", onEscape);
  window.addEventListener("scroll", locate, true);
  window.addEventListener("resize", locate);
});
onBeforeUnmount(() => {
  document.removeEventListener("mousedown", onOutside);
  document.removeEventListener("keydown", onEscape);
  window.removeEventListener("scroll", locate, true);
  window.removeEventListener("resize", locate);
});
</script>

<template>
  <div class="chat-session" :class="{ active }" :aria-busy="busy">
    <RouterLink :to="`/workbench/${project.id}`" class="chat-link" :title="project.title" :aria-current="active ? 'page' : undefined">
      <VIcon name="text" :size="17" /><span class="ellipsis">{{ project.title }}</span>
    </RouterLink>
    <button ref="trigger" type="button" class="chat-more" :disabled="busy" :aria-label="`${project.title} 的更多操作`"
            aria-haspopup="menu" :aria-expanded="opened" :aria-controls="opened ? menuId : undefined"
            @click="opened ? close(true) : open()" @keydown.down.prevent="open()" @keydown.up.prevent="open(-1)">
      <VIcon name="more" :size="18" :stroke="3" />
    </button>
    <Teleport to="body">
      <div v-if="opened" :id="menuId" ref="menu" class="chat-menu" role="menu" :aria-label="`${project.title} 的操作`" :style="position" @keydown="onMenuKey">
        <button type="button" role="menuitem" tabindex="-1" :disabled="busy" @click="act('fork')"><VIcon name="branch" :size="17" />分叉对话</button>
        <button type="button" role="menuitem" tabindex="-1" :disabled="busy" @click="act('archive')"><VIcon name="archive" :size="17" />归档</button>
      </div>
    </Teleport>
  </div>
</template>

<style scoped>
.chat-session { min-width: 0; height: 38px; display: flex; align-items: center; margin-left: 8px; border-radius: 10px; color: var(--text-2); }
.chat-session:hover { background: var(--bg-mint); }
.chat-session.active { background: var(--primary-soft); color: var(--text); font-weight: 500; }
.chat-link { min-width: 0; flex: 1; display: flex; align-items: center; gap: 10px; height: 100%; padding: 0 4px 0 12px; color: inherit; font-size: 14.5px; border-radius: 10px; }
.chat-more { flex: none; width: 30px; height: 30px; display: grid; place-items: center; padding: 0; margin-right: 4px; border: 0; border-radius: 7px; background: transparent; color: var(--muted); }
.chat-more:hover, .chat-more[aria-expanded="true"] { background: var(--primary-soft-2); color: var(--text); }
.chat-more:disabled { opacity: .45; cursor: progress; }
.chat-menu { position: fixed; z-index: 80; width: 174px; max-width: calc(100vw - 16px); padding: 5px; border-radius: 10px; background: var(--surface); box-shadow: var(--shadow-lg); }
.chat-menu button { width: 100%; min-height: 38px; display: flex; align-items: center; gap: 10px; padding: 8px 10px; border: 0; border-radius: 6px; background: transparent; color: var(--text); font-size: 14px; text-align: left; }
.chat-menu button:hover, .chat-menu button:focus-visible { background: var(--primary-soft); }
.chat-menu button:disabled { opacity: .45; cursor: progress; }
@media (pointer: coarse) { .chat-session { min-height: 44px; } .chat-more { width: 40px; height: 40px; } .chat-menu button { min-height: 44px; } }
</style>
