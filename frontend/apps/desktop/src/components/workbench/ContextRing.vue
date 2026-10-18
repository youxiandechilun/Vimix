<script setup lang="ts">
import { computed, ref } from "vue";
import type { ContextEstimate } from "@/types/content";

/**
 * 上下文用量环：显示“估算”比例；悬停或聚焦展示已用比例、剩余比例、估算 token 与声明容量，
 * 以及最近一次请求的供应商 usage（不同口径分开）。未知时显示“未统计”，不以 0 冒充。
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
    <span class="label">{{ percent === null ? "未统计" : `${percent}% 估算` }}</span>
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
      <p>{{ estimate.basis }}</p>
    </div>
  </div>
</template>

<style scoped>
.ring-wrap { position: relative; display: flex; align-items: center; gap: 8px; cursor: default; }
.ring { width: 34px; height: 34px; transform: rotate(-90deg); }
.bg { fill: none; stroke: #e2e8e4; stroke-width: 4; }
.fg { fill: none; stroke: var(--primary); stroke-width: 4; stroke-linecap: round; }
.label { font-size: 15px; color: var(--text-2); white-space: nowrap; }
.tip { position: absolute; bottom: 46px; right: -40px; width: 330px; background: #fff; border: 1px solid var(--border); border-radius: 12px;
  box-shadow: var(--shadow-lg); padding: 14px 16px; z-index: 30; font-size: 13px; }
.title { font-weight: 700; margin-bottom: 8px; }
dl { display: grid; grid-template-columns: 70px 1fr; gap: 6px 10px; margin: 0; }
dt { color: var(--muted); }
dd { margin: 0; }
p { margin: 10px 0 0; color: var(--muted); line-height: 1.5; }
</style>
