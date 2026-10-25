<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from "vue";
import VIcon from "@/components/common/VIcon.vue";
import { EFFORT_LABELS } from "@/composables/useShortfall";
import type { ModelOption } from "@/types/api";

/**
 * UI-25：只选授权文本模型与该模型真实支持的思考强度，对下一次发送生效；不混入图片／视频模型。
 * modelId 为空表示尚未选择，不自动选择任何模型。
 */
const props = defineProps<{ options: ModelOption[]; modelId: number | null; effort: string | null; disabled?: boolean }>();
const emit = defineEmits<{ change: [modelId: number | null, effort: string | null] }>();
const open = ref(false);
const root = ref<HTMLElement | null>(null);

const current = computed(() => props.options.find(o => o.id === props.modelId) ?? null);
const unavailable = computed(() => props.modelId !== null && current.value === null);
const efforts = computed(() => current.value?.reasoningEfforts ?? []);
const effectiveEffort = computed(() => (props.effort && efforts.value.includes(props.effort) ? props.effort
  : efforts.value.includes("medium") ? "medium" : efforts.value[0] ?? null));
const label = computed(() => {
  if (unavailable.value) return "原模型已不可用，请重新选择";
  if (!current.value) return props.options.length ? "选择文本模型" : "暂无可用文本模型";
  const name = current.value.displayName.replace(/（开发模拟）/, "");
  return effectiveEffort.value ? `${name} · ${EFFORT_LABELS[effectiveEffort.value] ?? effectiveEffort.value}` : name;
});

function pickModel(id: number | null): void {
  const target = props.options.find((o) => o.id === id);
  const keep = props.effort && target?.reasoningEfforts.includes(props.effort) ? props.effort : null;
  emit("change", id, keep);
  open.value = false;
}

function onDoc(event: MouseEvent): void {
  if (root.value && !root.value.contains(event.target as Node)) open.value = false;
}
onMounted(() => document.addEventListener("mousedown", onDoc));
onBeforeUnmount(() => document.removeEventListener("mousedown", onDoc));
</script>

<template>
  <div ref="root" class="mc">
    <button type="button" class="trigger" :title="label" :disabled="disabled" :aria-expanded="open" aria-haspopup="dialog" @click="open = !open">
      <span class="ellipsis">{{ label }}</span><VIcon name="chevron-down" :size="14" />
    </button>
    <div v-if="open" class="menu" role="dialog" aria-label="文本模型与思考强度">
      <div class="head">选择模型</div>
      <p v-if="unavailable" class="unavailable" role="status">原模型已删除或停用。请选择一个可用模型。</p>
      <p v-if="!options.length" class="unavailable" role="status">暂无已启用的文本模型，请联系管理员配置。</p>
      <button v-for="o in options" :key="o.id" type="button" class="opt" :class="{ on: modelId === o.id }" :disabled="disabled || !o.priceReady"
              :title="o.priceReady ? undefined : '价格未配置，暂不可用'" @click="pickModel(o.id)">
        <span class="grow">{{ o.displayName }}</span>
        <VIcon v-if="modelId === o.id" name="check" />
      </button>
      <template v-if="efforts.length">
        <div class="sep" />
        <div class="head">思考强度</div>
        <div class="efforts">
          <p v-if="!options.length" class="unavailable" role="status">暂无已启用的文本模型，请联系管理员配置。</p>
          <button v-for="e in efforts" :key="e" type="button" :disabled="disabled" :class="{ on: effectiveEffort === e }" @click="emit('change', modelId, e)">
            {{ EFFORT_LABELS[e] ?? e }}
          </button>
        </div>
      </template>
    </div>
  </div>
</template>

<style scoped>
.mc { position: relative; min-width: 0; }
.trigger { display: flex; align-items: center; gap: 6px; height: 36px; padding: 0 8px; max-width: 200px; min-width: 0; width: 100%; border: 0;
  border-radius: 8px; background: transparent; font-size: 14px; color: var(--text); }
.trigger:hover { background: var(--surface-soft); }
.menu { position: absolute; right: 0; bottom: calc(100% + 10px); width: 340px; background: var(--surface); border: 1px solid var(--border); border-radius: 14px;
  box-shadow: var(--shadow-lg); padding: 12px; z-index: 40; max-width: calc(100vw - 32px); max-height: min(60dvh, 460px); overflow-y: auto; overscroll-behavior: contain; }
.head { color: var(--muted); font-size: 13px; padding: 4px 8px 8px; }
.unavailable { margin: 0 8px 8px; color: var(--text); font-size: 13px; line-height: 1.6; }
.opt { width: 100%; display: flex; align-items: center; gap: 8px; padding: 10px 12px; border: 0; background: none; border-radius: 10px; text-align: left; font-size: 15px; overflow-wrap: anywhere; }
.opt:hover:not(:disabled) { background: var(--bg-mint); }
.opt.on { background: var(--primary-soft); color: var(--primary-text); }
.sep { height: 1px; background: var(--border); margin: 10px 4px; }
.efforts { display: flex; gap: 8px; padding: 0 4px; }
.efforts button { flex: 1; height: 40px; border: 0; border-radius: 10px; background: var(--surface-soft); font-size: 15px; }
.efforts button.on { background: var(--primary-soft); color: var(--primary-text); font-weight: 700; }
@container conversation (max-width: 640px) {
  .trigger { padding-inline: 4px; }
  .menu { right: calc(-1 * var(--model-menu-offset, 40px)); width: min(340px, calc(100cqi - 2 * var(--conversation-gutter, 16px) - 24px)); padding: 8px; }
  .efforts { flex-wrap: wrap; }
  .efforts button { flex-basis: 64px; }
}
</style>
