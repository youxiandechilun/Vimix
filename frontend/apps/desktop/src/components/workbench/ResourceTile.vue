<script setup lang="ts">
import VIcon from "@/components/common/VIcon.vue";
import { DRAG_MIME, type DragSource } from "@/components/canvas/elementTypes";
import { duration } from "@/utils/format";
const props = defineProps<{ source: DragSource; selected: boolean; busy?: boolean; text?: string | null; subtitle?: string; durationMs?: number | null }>();
const emit = defineEmits<{ toggle: []; detail: [] }>();
function drag(event: DragEvent): void {
  if (props.busy || !event.dataTransfer) { event.preventDefault(); return; }
  event.dataTransfer.effectAllowed = "copy";
  event.dataTransfer.setData(DRAG_MIME, JSON.stringify(props.source));
}
</script>

<template>
  <div class="resource-tile" :draggable="!busy" @dragstart="drag">
    <button type="button" class="thumb" :class="{ selected }" :disabled="busy" :aria-pressed="selected"
            :aria-label="`${selected ? '移除' : '选择'} ${source.name}`" title="点击选用，或拖到输入框／画布元素" @click="!busy && emit('toggle')">
      <img v-if="source.url && (source.kind === 'PROFILE' || source.type === 'IMAGE')" :src="source.url" alt="" loading="lazy" :draggable="false" />
      <video v-else-if="source.url && source.type === 'VIDEO'" :src="source.url + '#t=0.5'" preload="metadata" muted :draggable="false" />
      <span v-else-if="source.type === 'TEXT'" class="preview-text">{{ text || '文字素材' }}</span>
      <VIcon v-else :name="source.type === 'AUDIO' ? 'audio' : source.type === 'PERSON' ? 'user' : source.type === 'PRODUCT' ? 'box' : 'image'" :size="32" :stroke="1.4" />
      <span class="check" :class="{ checked: selected }"><VIcon v-if="selected" name="check" :size="13" :stroke="3" /></span>
      <span v-if="durationMs" class="duration">{{ duration(durationMs) }}</span>
    </button>
    <div class="caption"><span class="name" :title="source.name">{{ source.name }}</span>
      <button type="button" class="details" :aria-label="`${source.name} 详情`" @click="emit('detail')"><VIcon name="more" :size="16" /></button>
    </div>
    <p v-if="subtitle" class="subtitle" :title="subtitle">{{ subtitle }}</p>
  </div>
</template>

<style scoped>
.resource-tile { min-width: 0; max-width: 100%; cursor: grab; }
.resource-tile[draggable="false"] { cursor: default; }
.thumb { position: relative; display: grid; place-items: center; width: 100%; min-width: 0; aspect-ratio: 4 / 3; padding: 0; border: 1px solid var(--border); border-radius: 9px; overflow: hidden; background: var(--surface-soft); color: var(--text-2); cursor: inherit; }
.thumb.selected { border: 2px solid var(--primary); }
.thumb img, .thumb video { position: absolute; inset: 0; display: block; width: 100%; height: 100%; min-width: 0; min-height: 0; object-fit: contain; }
.preview-text { padding: 10px; max-width: 100%; max-height: 100%; overflow: hidden; overflow-wrap: anywhere; font-size: 12px; line-height: 1.5; text-align: left; }
.check { position: absolute; top: 5px; right: 5px; width: 20px; height: 20px; border-radius: 50%; border: 1px solid var(--border-strong); background: var(--surface); display: grid; place-items: center; }
.check.checked { color: var(--on-primary); background: var(--primary); border-color: var(--primary); }
.duration { position: absolute; right: 5px; bottom: 5px; color: #fff; background: rgba(0,0,0,.65); padding: 0 4px; border-radius: 3px; font-size: 11px; }
.caption { display: flex; align-items: center; gap: 3px; min-width: 0; padding-top: 4px; }
.name { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; font-size: 12.5px; }
.details { flex: none; display: grid; place-items: center; border: 0; background: none; color: var(--text-2); width: 26px; height: 26px; padding: 0; border-radius: 5px; }
.subtitle { margin: 0; color: var(--muted); font-size: 11.5px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
</style>
