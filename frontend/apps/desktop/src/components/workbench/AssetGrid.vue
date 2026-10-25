<script setup lang="ts">
import ContentTransition from "@/components/common/ContentTransition.vue";
import { onBeforeUnmount, ref, watch } from "vue";
import { useRouter } from "vue-router";
import VIcon from "@/components/common/VIcon.vue";
import { assetApi } from "@/api/modules";
import type { Asset, AssetType, Selection } from "@/types/content";
import { duration } from "@/utils/format";

/** 右下“我的素材”：只访问本人素材；勾选后加入当前创作，未选的整库内容不会提交。 */
const props = defineProps<{ selections: Selection[]; selectionBusy?: boolean }>();
const emit = defineEmits<{ toggle: [id: number, selected: boolean] }>();
const router = useRouter();
const type = ref<AssetType | null>(null);
const assets = ref<Asset[]>([]);
const contentKey = ref("initial");
const loading = ref(false);
let loadSequence = 0;

async function load(): Promise<void> {
  const request = ++loadSequence;
  const selectedType = type.value;
  loading.value = true;
  try {
    const result = await assetApi.list(selectedType, "", 1, 40);
    if (request !== loadSequence) return;
    assets.value = result.list;
    contentKey.value = selectedType ?? "ALL";
  } finally {
    if (request === loadSequence) loading.value = false;
  }
}
watch(type, load, { immediate: true });
onBeforeUnmount(() => { loadSequence++; });
defineExpose({ reload: load });

const isOn = (id: number) => props.selections.some((s) => s.itemType === "ASSET" && s.itemId === id);
function toggle(id: number): void { if (!props.selectionBusy) emit('toggle', id, !isOn(id)); }
const TYPES: [AssetType | null, string][] = [[null, "全部"], ["IMAGE", "图片"], ["VIDEO", "视频"], ["AUDIO", "音频"], ["TEXT", "文本"]];
</script>

<template>
  <div class="assets">
    <div class="head"><h2 class="section-title">我的素材</h2>
      <button type="button" class="link-btn small" @click="router.push('/assets')">打开素材库 <VIcon name="arrow-right" :size="14" /></button></div>
    <div class="types">
      <button v-for="[t, l] in TYPES" :key="String(t)" type="button" class="chip" :class="{ active: type === t }" @click="type = t">{{ l }}</button>
    </div>
    <ContentTransition :view-key="contentKey" :pending="loading && !assets.length" fill>
      <div class="grid">
      <div v-if="loading && !assets.length" class="skeleton" style="height: 120px; grid-column: span 2" />
      <div v-else-if="!assets.length" class="empty" style="grid-column: span 2">还没有素材，可点输入框左下“+”上传</div>
      <div v-for="a in assets" :key="a.id" class="cell">
        <button type="button" class="thumb" :class="{ on: isOn(a.id) }" :disabled="selectionBusy" :aria-pressed="isOn(a.id)" :aria-label="`${isOn(a.id) ? '移除' : '选择'} ${a.name}`"
                @click="toggle(a.id)">
          <img v-if="a.assetType === 'IMAGE' && a.url" :src="a.url" alt="" />
          <video v-else-if="a.assetType === 'VIDEO' && a.url" :src="a.url + '#t=0.5'" preload="metadata" muted />
          <span v-else-if="a.assetType === 'AUDIO'" class="wave" aria-hidden="true"><i v-for="n in 22" :key="n" :style="{ height: 8 + ((n * 37) % 26) + 'px' }" /></span>
          <span v-else class="txt">{{ a.textPreview }}</span>
          <span class="check"><VIcon v-if="isOn(a.id)" name="check" :size="14" :stroke="3" /></span>
          <span v-if="a.durationMs" class="dur">{{ duration(a.durationMs) }}</span>
        </button>
        <div class="cap"><span class="ellipsis">{{ a.name }}</span>
          <button type="button" class="more" :aria-label="`${a.name} 详情`" @click="router.push(`/assets/${a.id}`)"><VIcon name="more" :size="16" :stroke="3" /></button></div>
      </div>
    </div>
    </ContentTransition>
    <div class="foot muted"><span><VIcon name="info" :size="14" /> 选择后加入当前创作</span><span>素材永久保留</span></div>
  </div>
</template>

<style scoped>
.assets { display: flex; flex-direction: column; min-height: 0; height: 100%; }
.head { display: flex; justify-content: space-between; align-items: center; }
.small { font-size: 13px; }
.types { display: flex; gap: 8px; margin: 12px 0; }
.types .chip { border: 0; background: var(--surface-muted); }
.types .chip.active { background: var(--primary-soft); }
.grid { flex: 1; overflow: auto; scrollbar-gutter: stable; display: grid; grid-template-columns: 1fr 1fr; gap: 10px 12px; align-content: start; min-height: 0; }
.thumb { position: relative; width: 100%; height: 90px; border-radius: 10px; overflow: hidden; border: 2px solid transparent; padding: 0; background: var(--surface-muted); display: block; }
.thumb.on { border-color: var(--accent); }
.thumb img, .thumb video { width: 100%; height: 100%; object-fit: cover; display: block; }
.wave { display: flex; align-items: center; justify-content: center; gap: 3px; height: 100%; background: var(--surface-soft); }
.wave i { width: 3px; background: var(--accent); border-radius: 2px; }
.txt { display: block; padding: 8px; font-size: 12px; text-align: left; color: var(--text-2); height: 100%; overflow: hidden; }
.check { position: absolute; top: 6px; right: 6px; width: 22px; height: 22px; border-radius: 50%; border: 1.5px solid #fff; background: rgba(0, 0, 0, .15); display: grid; place-items: center; color: #fff; }
.thumb.on .check { left: 6px; right: auto; background: var(--primary); border-color: var(--primary); color: var(--on-primary); }
.dur { position: absolute; right: 6px; bottom: 5px; background: rgba(0, 0, 0, .5); color: #fff; font-size: 12px; padding: 0 5px; border-radius: 4px; }
.cap { display: flex; align-items: center; justify-content: space-between; font-size: 13.5px; margin-top: 4px; }
.more { border: 0; background: none; color: var(--text-2); padding: 2px; }
.foot { display: flex; justify-content: space-between; font-size: 13px; margin-top: 10px; }
</style>
