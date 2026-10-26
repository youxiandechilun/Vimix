<script setup lang="ts">
import VIcon from "@/components/common/VIcon.vue";
import { DRAG_MIME } from "./elementTypes";
import { materialSource } from "./canvas-elements";
import type { CanvasSelectedMaterial } from "@/types/content";
defineProps<{ data: { material: CanvasSelectedMaterial; onClassify?: () => void } }>();
function drag(event: DragEvent, material: CanvasSelectedMaterial): void {
  event.dataTransfer?.setData(DRAG_MIME, JSON.stringify(materialSource(material)));
  if (event.dataTransfer) event.dataTransfer.effectAllowed = "copy";
}
</script>

<template>
  <div class="material nodrag" draggable="true" @dragstart="drag($event, data.material)">
    <div class="preview">
      <img v-if="data.material.previewUrl && ['IMAGE', 'PERSON', 'PRODUCT'].includes(data.material.type)" :src="data.material.previewUrl" :alt="data.material.name" draggable="false" />
      <VIcon v-else :name="data.material.type === 'AUDIO' ? 'audio' : data.material.type === 'VIDEO' ? 'video' : 'file'" :size="26" />
    </div>
    <strong :title="data.material.name">{{ data.material.name }}</strong>
    <span>已选素材 · 待分类</span>
    <button v-if="data.onClassify" type="button" class="btn soft sm" @click.stop="data.onClassify()">分类为独立元素</button>
    <small v-else>拖到匹配元素上关联</small>
  </div>
</template>

<style scoped>
.material { width: 220px; display: flex; flex-direction: column; gap: 7px; padding: 10px; background: var(--surface); border: 1px dashed var(--border-strong); border-radius: var(--radius); cursor: grab; }
.preview { height: 100px; display: grid; place-items: center; overflow: hidden; border-radius: 6px; background: var(--surface-soft); color: var(--muted); }
.preview img { width: 100%; height: 100px; min-height: 0; object-fit: contain; }
strong { font-size: 13px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
span, small { color: var(--muted); font-size: 11px; }
</style>
