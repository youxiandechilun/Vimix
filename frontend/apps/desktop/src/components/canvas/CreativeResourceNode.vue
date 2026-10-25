<script setup lang="ts">
import { Handle, Position } from "@vue-flow/core";
import VIcon from "@/components/common/VIcon.vue";
export interface CreativeResourceData {
  category: string; title: string; text: string | null; previewUrl: string | null; kind: string; status: string;
  onReference: () => void; onModify?: () => void; onGenerate?: () => void; onEdit?: () => void; onPreview?: () => void;
}
defineProps<{ data: CreativeResourceData }>();
const states: Record<string, string> = { AVAILABLE: "可用", SAVED: "已保存", DISCARDED: "已丢弃", EXPIRED: "已过期", PENDING: "生成中" };
</script>
<template>
  <article class="resource">
    <Handle type="target" :position="Position.Top" />
    <div class="caption"><span>{{ data.category }}</span><span>{{ states[data.status] ?? data.status }}</span></div><strong :title="data.title">{{ data.title }}</strong>
    <button v-if="data.kind === 'IMAGE' && data.previewUrl" type="button" class="preview nodrag nopan" :aria-label="`查看大图 ${data.title}`" @click.stop="data.onPreview?.()"><img :src="data.previewUrl" :alt="data.title" /></button>
    <video v-else-if="data.kind === 'VIDEO' && data.previewUrl" :src="data.previewUrl" controls preload="metadata" class="nodrag nopan" />
    <audio v-else-if="data.kind === 'AUDIO' && data.previewUrl" :src="data.previewUrl" controls preload="metadata" class="nodrag nopan" />
    <p v-else>{{ data.text || '等待生成结果' }}</p>
    <div class="actions nodrag nopan"><button type="button" @click.stop="data.onReference"><VIcon name="message" :size="13" />引用</button><button v-if="data.onModify" type="button" @click.stop="data.onModify()">修改</button><button v-if="data.onEdit" type="button" @click.stop="data.onEdit()">编辑</button><button v-if="data.onGenerate" type="button" @click.stop="data.onGenerate()">生成图片</button></div>
  </article>
</template>
<style scoped>
.preview { display: block; width: 100%; border: 0; background: none; padding: 0; cursor: zoom-in; }
.resource { width: 252px; padding: 12px; border: 1px solid var(--border-strong); border-radius: 12px; background: var(--surface); color: var(--text); box-shadow: var(--shadow); }.caption { display: flex; justify-content: space-between; color: var(--muted); font-size: 11px; margin-bottom: 6px; }.resource > strong { display: block; overflow: hidden; white-space: nowrap; text-overflow: ellipsis; font-size: 14px; margin-bottom: 10px; }.resource img, .resource video { width: 100%; height: 130px; object-fit: contain; background: var(--surface-soft); border-radius: 6px; display: block; }.resource audio { width: 100%; height: 36px; }.resource p { margin: 0; line-height: 1.6; font-size: 12px; height: 130px; overflow: auto; white-space: pre-wrap; overscroll-behavior: contain; }.actions { display: flex; gap: 6px; margin-top: 10px; flex-wrap: wrap; }.actions button { border: 0; background: var(--surface-soft); border-radius: 5px; padding: 5px 7px; display: inline-flex; gap: 4px; align-items: center; font-size: 12px; color: var(--text); }
</style>
