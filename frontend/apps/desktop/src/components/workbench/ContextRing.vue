<script setup lang="ts">
import { computed, ref } from "vue";
import type { ContextEstimate } from "@/types/content";

/**
 * 上下文用量环：悬停或聚焦展示估算比例、token、声明容量与最近一次请求的供应商 usage。
 * 未知用量仅显示底环，浮层保留用量数值。
 */
const props = defineProps<{ estimate: ContextEstimate | null }>();
const show = ref(false);
const ratio = computed(() => props.estimate?.estimatedRatio ?? null);
const percent = computed(() => (ratio.value === null ? null : Math.max(1, Math.round(ratio.value * 100))));
const dash = computed(() => `${Math.round((ratio.value ?? 0) * 75.4)} 75.4`);
</script>

<template>
  <div class="ring-wrap" tabindex="0" :aria-label="percent === null ? '上下文用量未统计' : `上下文用量估算 ${percent}%`"
       @mouseenter="show = true" @mouseleave="show = false" @focus="show = true" @blur="show = false">
    <svg viewBox="0 0 30 30" class="ring" aria-hidden="true">
      <circle cx="15" cy="15" r="12" class="bg" />
      <circle v-if="percent !== null" cx="15" cy="15" r="12" class="fg" :stroke-dasharray="dash" />
    </svg>
    <div v-if="show && estimate" class="tip" role="tooltip">
      <div class="title">上下文窗口（估算）</div>
      <dl>
        <dt>已用比例</dt><dd>{{ percent === null ? "未知" : percent + "%" }}</dd>
        <dt>剩余比例</dt><dd>{{ percent === null ? "未知" : Math.max(0, 100 - percent) + "%" }}</dd>
        <dt>本次估算</dt><dd>{{ estimate.estimatedTokens === null ? "未知" : `约 ${estimate.estimatedTokens.toLocaleString()} token` }}</dd>
        <dt>声明容量</dt><dd>{{ estimate.contextWindow === null ? "未知" : `${estimate.contextWindow.toLocaleString()} token（输出预留 ${estimate.maxOutputTokens ?? "未知"}）` }}</dd>
        <dt>最近请求</dt>
        <dd>{{ estimate.lastRequest ? `输入 ${estimate.lastRequest.inputTokens ?? "未知"} · 输出 ${estimate.lastRequest.outputTokens ?? "未知"}（供应商报告）` : "暂无" }}</dd>
      </dl>
    </div>
  </div>
</template>

<style scoped>
.ring-wrap { position: relative; display: flex; flex: none; align-items: center; justify-content: center; width: 28px; height: 44px; border-radius: 6px; cursor: default; }
.ring-wrap:focus-visible { outline: 2px solid var(--accent); outline-offset: 2px; }
.ring { width: 24px; height: 24px; transform: rotate(-90deg); }
.bg { fill: none; stroke: var(--border); stroke-width: 4; }
.fg { fill: none; stroke: var(--primary-text); stroke-width: 4; stroke-linecap: round; }
.tip { position: absolute; bottom: 46px; right: -40px; width: 330px; background: var(--surface); border: 1px solid var(--border); border-radius: 12px;
  box-shadow: var(--shadow-lg); padding: 14px 16px; z-index: 30; font-size: 13px; max-width: calc(100vw - 32px); max-height: min(60dvh, 460px); overflow-y: auto; overscroll-behavior: contain; }
.title { font-weight: 700; margin-bottom: 8px; }
dl { display: grid; grid-template-columns: 70px 1fr; gap: 6px 10px; margin: 0; }
dt { color: var(--muted); }
dd { margin: 0; min-width: 0; overflow-wrap: anywhere; }
@container conversation (max-width: 640px) {
  .ring-wrap { position: static; }
  .tip { right: 0; bottom: calc(100% + 10px); width: min(330px, calc(100cqi - 2 * var(--conversation-gutter, 16px) - 24px)); padding: 12px; }
  dl { grid-template-columns: 64px minmax(0, 1fr); gap: 6px 8px; }
}
</style>
