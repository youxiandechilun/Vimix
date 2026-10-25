<script setup lang="ts">
import { computed, ref } from "vue";
import { Handle, Position } from "@vue-flow/core";
import VIcon from "@/components/common/VIcon.vue";
import FrameThumbnail from "@/components/common/FrameThumbnail.vue";
import type { FramePreview } from "@/composables/useFrames";
import type { CanvasElementView } from "@/types/content";
import { ACTION_LABEL, DRAG_MIME, TYPE_META, accepts, type DragSource } from "./elementTypes";

/** 画布上的一个元素：原始描述＋替换状态；可把素材面板里的图片、音频或资料直接拖到卡片上替换。 */
const props = defineProps<{
  data: { view: CanvasElementView; frame: FramePreview | null; active: boolean; source: "REFERENCE" | "CREATION"; onDropSource: (source: DragSource) => void };
}>();

const meta = computed(() => TYPE_META[props.data.view.element.type]);
const over = ref<"ok" | "no" | null>(null);
const rep = computed(() => props.data.view.replacement);
const actionLabel = computed(() => props.data.source === "CREATION"
  ? ({ KEEP: "未设置", REPLACE: "已设置", REMOVE: "不使用" }[props.data.view.action])
  : ACTION_LABEL[props.data.view.action]);

function parse(e: DragEvent): DragSource | null {
  try {
    const raw = e.dataTransfer?.getData(DRAG_MIME);
    return raw ? (JSON.parse(raw) as DragSource) : null;
  } catch {
    return null;
  }
}

function dragOver(e: DragEvent): void {
  if (!e.dataTransfer?.types.includes(DRAG_MIME)) return;
  e.preventDefault();
  // dragover 阶段读不到数据内容，只能提示可放下；放下时再校验类型
  over.value = "ok";
}

function drop(e: DragEvent): void {
  over.value = null;
  const source = parse(e);
  if (!source) return;
  e.preventDefault();
  if (!accepts(props.data.view.element.type, source)) {
    over.value = "no";
    setTimeout(() => (over.value = null), 900);
    return;
  }
  props.data.onDropSource(source);
}
</script>

<template>
  <div class="el" :class="[data.view.action.toLowerCase(), { active: data.active, over: over === 'ok', reject: over === 'no' }]"
       :style="{ '--c': meta.color }" @dragover="dragOver" @dragleave="over = null" @drop="drop">
    <Handle id="top" type="source" :position="Position.Top" class="hd" />
    <div class="head">
      <span class="type"><VIcon :name="meta.icon" :size="13" />{{ meta.label }}</span>
      <span class="eid">{{ data.view.element.id }}</span>
      <span class="state">{{ actionLabel }}</span>
    </div>
    <div class="body">
      <div v-if="data.frame || (rep && rep.previewUrl && rep.assetType !== 'AUDIO')" class="thumbs">
        <FrameThumbnail v-if="data.frame" :frame="data.frame" :label="`${data.view.element.name}封面`" class="orig" />
        <template v-if="rep && data.view.action === 'REPLACE' && rep.previewUrl && rep.assetType !== 'AUDIO'">
          <VIcon v-if="data.frame" name="arrow-right" :size="14" class="arrow" />
          <img :src="rep.previewUrl" alt="" class="new" />
        </template>
      </div>
      <strong class="name">{{ data.view.element.name }}</strong>
      <p class="desc">{{ data.view.element.description }}</p>
      <p v-if="rep && data.view.action === 'REPLACE'" class="rep">
        <VIcon :name="rep.kind === 'TEXT' ? 'edit' : rep.assetType === 'AUDIO' ? 'audio' : rep.kind === 'PROFILE' ? 'user' : 'image'" :size="13" />
        {{ rep.kind === 'TEXT' ? rep.text : rep.name }}
      </p>
      <p v-if="data.view.stale" class="stale">分析已更新，请重新确认</p>
    </div>
  </div>
</template>

<style scoped>
.el { width: 220px; background: var(--surface); border: 1px solid var(--border); border-top: 3px solid var(--c); border-radius: var(--radius); box-shadow: var(--shadow); font-size: 12px; transition: box-shadow .15s, border-color .15s; }
.el.active { border-color: var(--c); box-shadow: 0 0 0 3px color-mix(in srgb, var(--c) 22%, transparent), var(--shadow); }
.el.over { border-style: dashed; border-color: var(--c); background: color-mix(in srgb, var(--c) 7%, var(--surface)); }
.el.reject { border-color: var(--danger); background: var(--danger-soft); }
.el.remove { opacity: .55; }
.el.remove .name { text-decoration: line-through; }
.head { display: flex; align-items: center; gap: 6px; padding: 7px 10px 0; }
.type { display: inline-flex; align-items: center; gap: 3px; color: var(--c); font-weight: 700; }
.eid { color: var(--faint); font-size: 11px; }
.state { margin-left: auto; padding: 0 7px; border-radius: 999px; background: var(--surface-muted); color: var(--muted); font-size: 11px; line-height: 18px; }
.replace .state { background: color-mix(in srgb, var(--c) 16%, var(--surface)); color: var(--c); font-weight: 700; }
.body { padding: 6px 10px 10px; }
.thumbs { display: flex; align-items: center; gap: 6px; margin-bottom: 6px; }
.thumbs img, .thumbs .orig { width: 54px; height: 72px; flex: none; object-fit: cover; border-radius: 6px; border: 1px solid var(--border); background: var(--surface-soft); }
.thumbs .new { border-color: var(--c); }
.arrow { color: var(--c); }
.name { display: block; font-size: 13px; color: var(--text); margin-bottom: 2px; }
.desc { margin: 0; color: var(--muted); line-height: 1.45; display: -webkit-box; -webkit-line-clamp: 3; -webkit-box-orient: vertical; overflow: hidden; }
.rep { margin: 6px 0 0; display: flex; align-items: flex-start; gap: 4px; color: var(--c); font-weight: 600; line-height: 1.4; display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; }
.stale { margin: 6px 0 0; color: var(--warning); }
.hd { opacity: 0; pointer-events: none; }
</style>
