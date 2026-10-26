<script setup lang="ts">
import { computed, ref } from "vue";
import ModalDialog from "@/components/common/ModalDialog.vue";
import VIcon from "@/components/common/VIcon.vue";
import { TYPE_META } from "./elementTypes";
import { currentShotNos, elementAssets } from "./canvas-elements";
import type { CanvasElementAsset, CanvasElementDraft, CanvasElementView, CanvasSelectedMaterial, CanvasView, ElementType } from "@/types/content";

const props = defineProps<{ canvas: CanvasView; view?: CanvasElementView; material?: CanvasSelectedMaterial; library: CanvasElementAsset[]; busy: boolean; disabled: boolean }>();
const emit = defineEmits<{ close: []; save: [draft: CanvasElementDraft, revision: string] }>();
// 弹窗保存打开时的快照；后台刷新不能偷偷改变正在编辑的文字或关联素材。
const revision = props.canvas.revision;
const type = ref<ElementType | "">(props.view?.element.type ?? (props.material?.type === "PERSON" ? "CHARACTER" : props.material?.type === "PRODUCT" ? "PRODUCT" : ""));
const name = ref(props.view?.element.name ?? props.material?.name ?? "");
const description = ref(props.view?.replacement?.text ?? props.view?.element.description ?? "");
const assetIds = ref<number[]>(props.view ? elementAssets(props.view).map(asset => asset.id) : [...(props.material?.assetIds ?? [])]);
const shotNos = ref<number[]>(props.view ? currentShotNos(props.view, props.canvas) : []);
const shots = props.canvas.shots.map(shot => ({ ...shot }));
const query = ref("");
const assets = computed(() => {
  const all = new Map(props.library.map(asset => [asset.id, asset]));
  for (const asset of props.view ? elementAssets(props.view) : []) if (!all.has(asset.id)) all.set(asset.id, asset);
  if (props.material) for (const [index, id] of props.material.assetIds.entries()) if (!all.has(id)) all.set(id, {
    id, name: props.material.name, assetType: ["PERSON", "PRODUCT"].includes(props.material.type) ? "IMAGE" : props.material.type,
    previewUrl: index === 0 ? props.material.previewUrl : null,
  });
  return [...all.values()];
});
const allowed = (asset: CanvasElementAsset) => !!type.value && (TYPE_META[type.value].assets.includes(asset.assetType as "IMAGE" | "AUDIO") || asset.assetType === "TEXT" && ["PLOT", "VOICE"].includes(type.value));
const visibleAssets = computed(() => assets.value.filter(asset => (allowed(asset) || assetIds.value.includes(asset.id)) && asset.name.toLowerCase().includes(query.value.trim().toLowerCase())));
const incompatible = computed(() => assetIds.value.some(id => !assets.value.some(asset => asset.id === id && allowed(asset))));
const assetLimit = computed(() => ["VOICE", "MUSIC", "SFX"].includes(type.value) ? 1 : 20);
const overLimit = computed(() => assetIds.value.length > assetLimit.value);
const valid = computed(() => !!type.value && name.value.trim().length > 0 && name.value.trim().length <= 100 && description.value.trim().length > 0 && description.value.trim().length <= 2000 && !incompatible.value && !overLimit.value);
function toggle(values: number[], id: number): number[] { return values.includes(id) ? values.filter(value => value !== id) : [...values, id]; }
function save(): void {
  if (!valid.value || props.busy || props.disabled || !type.value) return;
  emit("save", { ...(props.view ? { id: props.view.element.id } : {}), type: type.value, name: name.value.trim(), description: description.value.trim(),
    assetIds: [...assetIds.value], shotNos: [...shotNos.value].sort((a, b) => a - b) }, revision);
}
</script>

<template>
  <ModalDialog :open="true" :title="view ? `编辑${TYPE_META[view.element.type].label} · ${view.element.name}` : '新增独立元素'" :width="680" @close="!busy && emit('close')">
    <form class="editor" @submit.prevent="save">
      <div class="identity">
        <label>元素类型<select v-model="type" class="input" :disabled="busy || !!view" aria-label="元素类型"><option disabled value="">请选择类型</option><option v-for="(meta, key) in TYPE_META" :key="key" :value="key">{{ meta.label }}</option></select></label>
        <label>名称<input v-model="name" class="input" aria-label="元素名称" :disabled="busy" maxlength="100" placeholder="例如：小雨、阿哲、雨夜街道" /></label>
      </div>
      <label>描述与要求<textarea v-model="description" class="input" aria-label="元素描述" :disabled="busy" rows="4" maxlength="2000" placeholder="只描述这个人物或场景。没有参考图片也可以保存文字要求。" /></label>
      <div class="section-head"><strong>关联素材 <span>{{ assetIds.length }} / {{ assetLimit }}</span></strong><span>{{ assetLimit === 1 ? '每个声音元素关联一份素材' : '可关联此元素的多份参考素材' }}</span></div>
      <input v-model="query" class="input" aria-label="搜索可关联素材" placeholder="搜索当前已选素材与素材库" />
      <p v-if="incompatible" class="error" role="alert">所选素材中有不适用于此类型的项目，请取消这些素材后保存。</p>
      <p v-if="overLimit" class="error" role="alert">此元素最多关联 {{ assetLimit }} 份素材，请取消多余素材后保存。</p>
      <div class="asset-grid">
        <button v-for="asset in visibleAssets" :key="asset.id" type="button" class="asset" :class="{ selected: assetIds.includes(asset.id), incompatible: !allowed(asset) }"
                :aria-pressed="assetIds.includes(asset.id)" :disabled="busy" :title="asset.name" @click="assetIds = toggle(assetIds, asset.id)">
          <div class="asset-preview"><img v-if="asset.assetType === 'IMAGE' && asset.previewUrl" :src="asset.previewUrl" alt="" /><VIcon v-else :name="asset.assetType === 'AUDIO' ? 'audio' : 'file'" :size="22" /><span v-if="assetIds.includes(asset.id)" class="check"><VIcon name="check" :size="12" /></span></div>
          <span class="asset-name">{{ asset.name }}</span>
        </button>
        <p v-if="!visibleAssets.length" class="muted">{{ type ? '没有匹配素材，可先保存文字内容。' : '先选择元素类型，再选择适用素材。' }}</p>
      </div>
      <template v-if="shots.length">
        <div class="section-head"><strong>适用镜头</strong><span>当前方案 v{{ canvas.planVersionNo }} · 可多选</span></div>
        <div class="shot-list"><label v-for="shot in shots" :key="shot.no"><input type="checkbox" :checked="shotNos.includes(shot.no)" :disabled="busy" @change="shotNos = toggle(shotNos, shot.no)" /><span><strong>镜头 {{ shot.no }}</strong> · {{ shot.startSec }}—{{ shot.endSec }} 秒<br />{{ shot.caption || '未填写画面描述' }}</span></label></div>
      </template>
      <p class="muted footnote">保存只更新此元素；生成图片或视频仍需另行确认。</p>
    </form>
    <template #footer><button type="button" class="btn" :disabled="busy" @click="emit('close')">取消</button><button type="button" class="btn primary" :disabled="busy || disabled || !valid" @click="save">{{ busy ? '保存中…' : '保存元素' }}</button></template>
  </ModalDialog>
</template>

<style scoped>
.editor { display: flex; flex-direction: column; gap: 13px; min-width: 0; }
label { display: flex; flex-direction: column; gap: 6px; font-size: 13px; font-weight: 600; min-width: 0; }
.identity { display: grid; grid-template-columns: 132px minmax(0, 1fr); gap: 12px; }
.input { width: 100%; min-width: 0; } textarea { resize: vertical; }
.section-head { display: flex; justify-content: space-between; gap: 10px; flex-wrap: wrap; font-size: 13px; }
.section-head span, .footnote { color: var(--muted); font-size: 12px; font-weight: 400; }
.asset-grid { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 9px; max-height: 230px; overflow-y: auto; }
.asset-grid > p { grid-column: 1 / -1; margin: 8px 0; font-size: 12px; }
.asset { min-width: 0; padding: 5px; border: 1px solid var(--border); border-radius: 8px; background: var(--surface); color: var(--text); text-align: left; }
.asset.selected { border-color: var(--primary); box-shadow: inset 0 0 0 1px var(--primary); }.asset.incompatible { opacity: .65; }
.asset-preview { height: 72px; position: relative; display: grid; place-items: center; background: var(--surface-soft); overflow: hidden; border-radius: 5px; }
.asset-preview img { width: 100%; height: 72px; min-height: 0; object-fit: contain; }.check { position: absolute; top: 4px; right: 4px; background: var(--primary); color: var(--on-primary); border-radius: 3px; padding: 2px; }
.asset-name { display: block; padding-top: 5px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; font-size: 11px; }
.shot-list { max-height: 180px; overflow-y: auto; display: grid; gap: 7px; }.shot-list label { flex-direction: row; align-items: flex-start; font-weight: 400; line-height: 1.5; }.shot-list input { margin-top: 4px; }
.error { margin: 0; color: var(--danger); font-size: 12px; }.footnote { margin: 0; line-height: 1.6; }
@media (max-width: 560px) { .asset-grid { grid-template-columns: repeat(3, minmax(0, 1fr)); }.identity { grid-template-columns: 1fr; } }
</style>
