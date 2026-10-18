<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from "vue";
import VIcon from "@/components/common/VIcon.vue";
import { EFFORT_LABELS } from "@/composables/useShortfall";
import type { ModelOption } from "@/types/api";
import { points } from "@/utils/format";

/**
 * UI-25：只选授权文本模型与该模型真实支持的思考强度，对下一次发送生效；不混入图片／视频模型。
 * modelId 为空表示“使用管理员默认”。
 */
const props = defineProps<{ options: ModelOption[]; modelId: number | null; effort: string | null; defaultModel: ModelOption | null }>();
const emit = defineEmits<{ change: [modelId: number | null, effort: string | null] }>();
const open = ref(false);
const root = ref<HTMLElement | null>(null);

const current = computed(() => props.options.find((o) => o.id === props.modelId) ?? props.defaultModel);
const efforts = computed(() => current.value?.reasoningEfforts ?? []);
const effectiveEffort = computed(() => (props.effort && efforts.value.includes(props.effort) ? props.effort
  : efforts.value.includes("medium") ? "medium" : efforts.value[0] ?? null));
const label = computed(() => {
  if (!current.value) return "无可用文本模型";
  const name = current.value.displayName.replace(/（开发模拟）/, "");
  return effectiveEffort.value ? `${name} · ${EFFORT_LABELS[effectiveEffort.value] ?? effectiveEffort.value}` : name;
});

function pickModel(id: number | null): void {
  const target = props.options.find((o) => o.id === id) ?? props.defaultModel;
  const keep = props.effort && target?.reasoningEfforts.includes(props.effort) ? props.effort : null;
  emit("change", id, keep);
}

function onDoc(event: MouseEvent): void {
  if (root.value && !root.value.contains(event.target as Node)) open.value = false;
}
onMounted(() => document.addEventListener("mousedown", onDoc));
onBeforeUnmount(() => document.removeEventListener("mousedown", onDoc));
</script>

<template>
  <div ref="root" class="mc">
    <button type="button" class="trigger" :aria-expanded="open" aria-haspopup="dialog" @click="open = !open">
      <span class="ellipsis">{{ label }}</span><VIcon name="chevron-down" :size="16" />
    </button>
    <div v-if="open" class="menu" role="dialog" aria-label="文本模型与思考强度">
      <div class="head">选择模型</div>
      <button type="button" class="opt" :class="{ on: modelId === null }" @click="pickModel(null)">
        <span class="grow">使用管理员默认<small v-if="defaultModel">（{{ defaultModel.displayName }}）</small></span>
        <VIcon v-if="modelId === null" name="check" />
      </button>
      <button v-for="o in options" :key="o.id" type="button" class="opt" :class="{ on: modelId === o.id }" :disabled="!o.priceReady" @click="pickModel(o.id)">
        <span class="grow">{{ o.displayName }} <span v-if="o.isDev" class="tag dev">开发模拟</span>
          <small class="rate">{{ o.priceReady ? `输入 ${o.rateUncachedInput} · 输出 ${o.rateOutput} 积分／百万 token` : "价格未配置，暂不可用" }}</small>
        </span>
        <VIcon v-if="modelId === o.id" name="check" />
      </button>
      <div class="sep" />
      <div class="head">思考强度</div>
      <div v-if="efforts.length" class="efforts">
        <button v-for="e in efforts" :key="e" type="button" :class="{ on: effectiveEffort === e }" @click="emit('change', modelId, e)">
          {{ EFFORT_LABELS[e] ?? e }}
        </button>
      </div>
      <p v-else class="muted small">当前模型未声明可配置的思考强度</p>
      <p class="muted small">仅显示此模型支持的选项</p>
      <div class="sep" />
      <p class="muted small foot">对下一次发送生效；运行中的任务保持原模型与价格</p>
      <p v-if="current" class="muted small">本轮授权上限：{{ points(20_000_000) }} 积分（按实际 token 结算）</p>
    </div>
  </div>
</template>

<style scoped>
.mc { position: relative; }
.trigger { display: flex; align-items: center; gap: 10px; height: 44px; padding: 0 14px; max-width: 230px; border: 1px solid var(--border);
  border-radius: 10px; background: #fff; font-size: 14px; color: var(--text); }
.trigger:hover { border-color: var(--accent); }
.menu { position: absolute; right: 0; bottom: 54px; width: 340px; background: #fff; border: 1px solid var(--border); border-radius: 14px;
  box-shadow: var(--shadow-lg); padding: 12px; z-index: 40; }
.head { color: var(--muted); font-size: 13px; padding: 4px 8px 8px; }
.opt { width: 100%; display: flex; align-items: center; gap: 8px; padding: 10px 12px; border: 0; background: none; border-radius: 10px; text-align: left; font-size: 15px; }
.opt:hover:not(:disabled) { background: var(--bg-mint); }
.opt.on { background: var(--primary-soft); color: var(--primary-text); }
.opt small { display: block; color: var(--muted); font-size: 12px; margin-top: 2px; }
.sep { height: 1px; background: var(--border); margin: 10px 4px; }
.efforts { display: flex; gap: 8px; padding: 0 4px; }
.efforts button { flex: 1; height: 40px; border: 0; border-radius: 10px; background: #f2f5f3; font-size: 15px; }
.efforts button.on { background: var(--primary-soft); color: var(--primary-text); font-weight: 700; }
.small { font-size: 12.5px; margin: 8px 6px 0; }
.foot { margin-top: 0; }
</style>
