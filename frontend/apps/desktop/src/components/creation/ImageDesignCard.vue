<script setup lang="ts">
import type { ImageDesign } from "@/types/creative";
const props = defineProps<{ design: ImageDesign; compact?: boolean }>();
const emit = defineEmits<{ edit: []; generate: []; reference: [] }>();
</script>
<template>
  <article class="design-card">
    <div class="label">{{ design.outputKind === 'POSTER' ? '海报设计' : '商品宣传图' }}</div>
    <h3>{{ design.title }}</h3>
    <p v-if="design.headline" class="headline">{{ design.headline }}</p><p v-if="design.body" class="body">{{ design.body }}</p>
    <details v-if="!compact"><summary>图片分析与设计依据</summary><dl><dt>可见特征</dt><dd>{{ design.visibleElements.join('、') || '未提供' }}</dd><dt>构图</dt><dd>{{ design.composition }}</dd><dt>需要确认</dt><dd>{{ design.uncertainties.join('；') || '无补充' }}</dd></dl></details>
    <div class="actions"><button type="button" class="btn ghost sm" @click="emit('reference')">对话调整</button><button type="button" class="btn sm" @click="emit('edit')">编辑设计</button><button type="button" class="btn primary sm" @click="emit('generate')">确认并生成图片</button></div>
  </article>
</template>
<style scoped>
.design-card { border: 1px solid var(--border); border-radius: 12px; padding: 16px; background: var(--surface); min-width: 0; }.label { font-size: 12px; color: var(--muted); }h3 { font-size: 17px; margin: 6px 0 12px; }.headline { font-weight: 600; }.body { white-space: pre-wrap; }.design-card p { line-height: 1.6; overflow-wrap: anywhere; }details { font-size: 13px; margin-block: 12px; }summary { cursor: pointer; color: var(--text-2); }dl { display: grid; grid-template-columns: 60px minmax(0, 1fr); gap: 8px; }dt { color: var(--muted); }dd { margin: 0; white-space: pre-wrap; overflow-wrap: anywhere; }.actions { display: flex; gap: 8px; flex-wrap: wrap; }.actions button { white-space: nowrap; }
</style>
