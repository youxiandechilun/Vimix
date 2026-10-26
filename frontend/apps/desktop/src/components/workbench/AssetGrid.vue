<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from "vue";
import { useRouter } from "vue-router";
import VIcon from "@/components/common/VIcon.vue";
import ResourceTile from "./ResourceTile.vue";
import { assetApi } from "@/api/modules";
import { errorMessage, getToken } from "@/api/http";
import { useSession } from "@/stores/session";
import { useReturnRefresh } from "@/composables/useReturnRefresh";
import type { Asset, AssetType, Selection } from "@/types/content";

/** 仅选用或主动拖动的素材进入当前创作；搜索与分页只读取本人素材。 */
const props = defineProps<{ selections: Selection[]; selectionBusy?: boolean; compact?: boolean }>();
const emit = defineEmits<{ toggle: [id: number, selected: boolean] }>();
const router = useRouter();
const session = useSession();
const owner = computed(() => session.profile?.id ?? null);
const type = ref<AssetType | null>(null);
const search = ref(""); const keyword = ref("");
const assets = ref<Asset[]>([]); const page = ref(0); const total = ref(0);
const loading = ref(false); const error = ref("");
let sequence = 0; let disposed = false;
const hasMore = computed(() => assets.value.length < total.value);
async function load(reset = true): Promise<void> {
  if (disposed || !reset && (loading.value || !hasMore.value)) return;
  const expected = ++sequence; const token = getToken(); const user = owner.value;
  const next = reset ? 1 : page.value + 1;
  if (reset) { assets.value = []; page.value = 0; total.value = 0; }
  error.value = ""; loading.value = Boolean(user);
  if (!user) return;
  try {
    const result = await assetApi.list(type.value, keyword.value, next, 40);
    if (expected !== sequence || token !== getToken() || user !== owner.value) return;
    assets.value = [...new Map([...assets.value, ...result.list].map(item => [item.id, item])).values()];
    page.value = next; total.value = result.total;
  } catch (cause) { if (expected === sequence && token === getToken()) error.value = errorMessage(cause); }
  finally { if (expected === sequence) loading.value = false; }
}
function find(): void {
  const next = search.value.trim();
  if (keyword.value === next) void load(); else keyword.value = next;
}
watch([type, keyword, owner], () => { void load(); }, { immediate: true });
useReturnRefresh(() => load());
onBeforeUnmount(() => { disposed = true; sequence++; });
defineExpose({ reload: () => load() });
const isOn = (id: number) => props.selections.some(s => s.itemType === "ASSET" && s.itemId === id);
function toggle(id: number): void { if (!props.selectionBusy) emit("toggle", id, !isOn(id)); }
const TYPES: [AssetType | null, string][] = [[null, "全部"], ["IMAGE", "图片"], ["VIDEO", "视频"], ["AUDIO", "音频"], ["TEXT", "文本"]];
</script>

<template>
  <div class="assets">
    <div v-if="!compact" class="head"><h2 class="section-title">我的素材</h2>
      <button type="button" class="link-btn small" @click="router.push('/assets')">打开素材库 <VIcon name="arrow-right" :size="14" /></button></div>
    <form class="search" role="search" @submit.prevent="find">
      <input v-model="search" type="search" aria-label="搜索我的素材" placeholder="搜索素材名称" @search="find" />
      <button type="submit" class="search-button" aria-label="搜索素材"><VIcon name="search" :size="16" /></button>
    </form>
    <div class="types" role="group" aria-label="素材类型">
      <button v-for="[t, label] in TYPES" :key="String(t)" type="button" class="chip" :class="{ active: type === t }" :aria-pressed="type === t" @click="type = t">{{ label }}</button>
    </div>
    <div class="resource-scroll" aria-label="我的素材列表" :aria-busy="loading">
      <p v-if="loading && !assets.length" class="notice" role="status">正在读取素材…</p>
      <p v-else-if="!assets.length && !error" class="notice">{{ keyword ? '没有找到匹配的素材' : '还没有此类素材，可点输入框“+”上传' }}</p>
      <div class="resource-grid">
        <ResourceTile v-for="asset in assets" :key="asset.id" :source="{ kind: 'ASSET', id: asset.id, type: asset.assetType, name: asset.name, url: asset.url }"
                      :selected="isOn(asset.id)" :busy="selectionBusy" :text="asset.textPreview" :duration-ms="asset.durationMs"
                      @toggle="toggle(asset.id)" @detail="router.push(`/assets/${asset.id}`)" />
      </div>
      <p v-if="error" class="notice error" role="alert">{{ error }} <button type="button" class="link-btn" @click="load(page === 0)">重试</button></p>
      <button v-else-if="hasMore" type="button" class="load-more" :disabled="loading" @click="load(false)">{{ loading ? '正在加载…' : `加载更多（已显示 ${assets.length} / ${total}）` }}</button>
    </div>
    <div class="foot"><p class="hint">点击选用，或拖到输入框／画布</p><button v-if="compact" type="button" class="link-btn small" @click="router.push('/assets')">素材库 <VIcon name="arrow-right" :size="12" /></button></div>
  </div>
</template>

<style scoped>
.assets { display: flex; flex-direction: column; min-width: 0; min-height: 0; height: 100%; container: resource-list / inline-size; }
.head { display: flex; flex-wrap: wrap; gap: 6px; justify-content: space-between; align-items: center; min-width: 0; margin-bottom: 8px; }
.small { font-size: 12px; }
.search { display: flex; align-items: center; min-width: 0; border: 1px solid var(--border); border-radius: 8px; background: var(--surface); }
.search input { flex: 1; width: 0; min-width: 0; border: 0; background: transparent; color: var(--text); padding: 8px; font-size: 12px; }
.search-button { display: grid; place-items: center; flex: none; width: 32px; height: 32px; border: 0; background: transparent; color: var(--text-2); }
.types { display: flex; flex-wrap: wrap; gap: 5px; margin: 8px 0; }
.types .chip { border: 0; background: var(--surface-muted); padding: 4px 8px; font-size: 12px; }
.types .chip.active { background: var(--primary-soft); color: var(--primary-text); }
.resource-scroll { flex: 1; min-width: 0; min-height: 0; overflow-y: auto; overflow-x: hidden; scrollbar-gutter: stable; }
.resource-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 10px; align-content: start; min-width: 0; }
.notice { margin: 12px 0; color: var(--muted); font-size: 12px; line-height: 1.6; overflow-wrap: anywhere; }
.notice.error { color: var(--danger); }
.load-more { width: 100%; margin-top: 12px; padding: 8px 0; border: 1px solid var(--border); border-radius: 7px; color: var(--text-2); background: var(--surface); font-size: 12px; }
.foot { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 4px; margin-top: 8px; }
.hint { margin: 0; color: var(--muted); font-size: 11.5px; line-height: 1.5; }
@container resource-list (max-width: 210px) { .resource-grid { grid-template-columns: minmax(0, 1fr); } }
</style>
