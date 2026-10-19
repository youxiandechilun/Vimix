<script setup lang="ts">
import ContentTransition from "@/components/common/ContentTransition.vue";
import { computed, onBeforeUnmount, onDeactivated, onMounted, ref, watch } from "vue";
import { useReturnRefresh } from "@/composables/useReturnRefresh";
import { useRoute, useRouter } from "vue-router";
import PageHeader from "@/components/common/PageHeader.vue";
import LibraryEmpty from "@/components/common/LibraryEmpty.vue";
import VIcon from "@/components/common/VIcon.vue";
import CollectionLayoutSwitch from "@/components/common/CollectionLayoutSwitch.vue";
import { useCollectionLayout } from "@/composables/useCollectionLayout";
import UploadPanel from "@/components/assets/UploadPanel.vue";
import ModalDialog from "@/components/common/ModalDialog.vue";
import { assetApi, workbenchApi } from "@/api/modules";
import { errorMessage } from "@/api/http";
import { useLibrary } from "@/stores/library";
import { useToast } from "@/stores/toast";
import type { CapacityUsage } from "@/types/api";
import type { Asset, AssetDetail, AssetType } from "@/types/content";
import { dateOnly, duration, fileSize } from "@/utils/format";
import "@/styles/library.css";

const route = useRoute();
const router = useRouter();
const library = useLibrary();
const toast = useToast();
const LABEL: Record<AssetType, string> = { IMAGE: "图片", VIDEO: "视频", AUDIO: "音频", TEXT: "文本" };
const ICON: Record<AssetType, string> = { IMAGE: "image", VIDEO: "video", AUDIO: "audio", TEXT: "text" };
const categories: { key: AssetType | null; label: string; icon: string }[] = [
  { key: null, label: "全部素材", icon: "folder" },
  ...(["IMAGE", "VIDEO", "AUDIO", "TEXT"] as AssetType[]).map((key) => ({ key, label: LABEL[key], icon: ICON[key] })),
];
function queryType(value: unknown): AssetType | null {
  const candidate = String(value ?? "");
  return ["IMAGE", "VIDEO", "AUDIO", "TEXT"].includes(candidate) ? candidate as AssetType : null;
}
const type = ref<AssetType | null>(queryType(route.query.type));
const assets = ref<Asset[]>([]);
const contentKey = ref("initial");
const keyword = ref("");
const layout = useCollectionLayout("vimix.assets.layout");
const selected = ref<Set<number>>(new Set());
const uploadOpen = ref(false);
const usage = ref<CapacityUsage | null>(null);
const textOpen = ref(false);
const textName = ref("");
const textBody = ref("");
const savingText = ref(false);
const adding = ref(false);
const loading = ref(false);
const resolved = ref(false);
const loadError = ref("");
const page = ref(1);
const total = ref(0);
const pageSize = 30;
const viewport = ref<HTMLElement | null>(null);
const pageCount = computed(() => Math.max(1, Math.ceil(total.value / pageSize)));
const cache = new Map<string, { list: Asset[]; total: number }>();
let requestSequence = 0;
let displayedKey: string | null = null;
let timer: ReturnType<typeof setTimeout> | null = null;
async function load(): Promise<void> {
  const request = ++requestSequence;
  const key = JSON.stringify([type.value, keyword.value.trim(), page.value]);
  const cached = cache.get(key);
  const sameView = displayedKey === key;
  resolved.value = Boolean(cached) || (sameView && resolved.value);
  assets.value = cached?.list ?? (sameView ? assets.value : []);
  total.value = cached?.total ?? (sameView ? total.value : 0);
  if (cached) contentKey.value = key;
  displayedKey = key;
  loading.value = true;
  loadError.value = "";
  try {
    const [result, spec] = await Promise.all([assetApi.list(type.value, keyword.value.trim(), page.value, pageSize), assetApi.spec()]);
    if (request !== requestSequence) return;
    const lastPage = Math.max(1, Math.ceil(result.total / pageSize));
    if (page.value > lastPage) { page.value = lastPage; return; }
    cache.set(key, { list: result.list, total: result.total });
    assets.value = result.list;
    total.value = result.total;
    contentKey.value = key;
    usage.value = spec.usage;
    resolved.value = true;
    selected.value = new Set([...selected.value].filter((id) => result.list.some((a) => a.id === id)));
  } catch (e) { if (request === requestSequence) loadError.value = errorMessage(e); }
  finally { if (request === requestSequence) loading.value = false; }
}
function selectType(value: AssetType | null): void {
  type.value = value;
  void router.replace({ path: "/assets", query: { ...route.query, type: value ?? undefined } });
}
function afterUpload(uploaded: AssetDetail[]): void {
  cache.clear();
  if (route.path !== "/assets") return;
  keyword.value = "";
  if (type.value && uploaded.some((a) => a.asset.assetType !== type.value)) selectType(null);
  filterChanged();
}
function filterChanged(): void {
  if (timer) { clearTimeout(timer); timer = null; }
  selected.value = new Set();
  if (viewport.value) viewport.value.scrollTop = 0;
  if (page.value !== 1) page.value = 1; else void load();
}
watch([() => route.path, () => route.query.type], ([path, value]) => { if (path === "/assets") type.value = queryType(value); });
watch(type, () => { if (route.path === "/assets") filterChanged(); });
watch(keyword, () => { if (timer) clearTimeout(timer); timer = setTimeout(filterChanged, 300); });
watch(page, () => { selected.value = new Set(); if (viewport.value) viewport.value.scrollTop = 0; void load(); });
useReturnRefresh(() => { if (!loading.value) void load(); });
onMounted(load);
onDeactivated(() => { uploadOpen.value = false; textOpen.value = false; });
onBeforeUnmount(() => { if (timer) clearTimeout(timer); requestSequence++; });
const chosen = computed(() => assets.value.filter((a) => selected.value.has(a.id)));
const storagePct = computed(() => usage.value ? Math.min(100, usage.value.storageBytes / Math.max(1, usage.value.storageLimit) * 100) : 0);
const countInfo = computed(() => {
  const u = usage.value;
  if (!u) return "";
  const counts: Record<AssetType, [number, number]> = { IMAGE: [u.images, u.imageLimit], VIDEO: [u.videos, u.videoLimit], AUDIO: [u.audios, u.audioLimit], TEXT: [u.texts, u.textLimit] };
  if (!type.value) return `图片 ${u.images} · 视频 ${u.videos} · 音频 ${u.audios} · 文本 ${u.texts}`;
  const [n, limit] = counts[type.value];
  return `${LABEL[type.value]} ${n} / ${limit}`;
});
function toggle(id: number): void {
  const next = new Set(selected.value);
  if (next.has(id)) next.delete(id); else next.add(id);
  selected.value = next;
}
function toggleAll(): void { selected.value = selected.value.size === assets.value.length ? new Set() : new Set(assets.value.map((a) => a.id)); }
async function addToCreation(): Promise<void> {
  if (adding.value || !chosen.value.length) return;
  adding.value = true;
  try {
    const projectId = library.projects[0]?.id ?? (await workbenchApi.create({ creatorId: null, mode: "SAME_STYLE" })).project.id;
    for (const asset of chosen.value) await workbenchApi.select(projectId, "ASSET", asset.id, true);
    await library.refresh();
    toast.success("已加入创作");
    void router.push(`/workbench/${projectId}`);
  } catch (e) { toast.error(errorMessage(e)); }
  finally { adding.value = false; }
}
async function createText(): Promise<void> {
  if (savingText.value || !textBody.value.trim()) return;
  savingText.value = true;
  try {
    await assetApi.createText(textName.value.trim() || "文本素材", textBody.value);
    textOpen.value = false;
    textName.value = "";
    textBody.value = "";
    toast.success("文本素材已保存");
    cache.clear();
    if (route.path !== "/assets") return;
    if (type.value && type.value !== "TEXT") selectType("TEXT"); else filterChanged();
  } catch (e) { toast.error(errorMessage(e)); }
  finally { savingText.value = false; }
}
</script>

<template>
  <div class="page library-page">
    <PageHeader title="素材库" description="图片、视频、音频与文本，统一收纳，随时用于创作。">
      <button type="button" class="btn" @click="textOpen = true"><VIcon name="text" :size="16" />新建文本</button>
      <button type="button" class="btn primary" @click="uploadOpen = true"><VIcon name="upload" :size="16" />上传素材</button>
    </PageHeader>
    <div class="library-toolbar">
      <div class="library-filters" role="group" aria-label="素材类型"><button v-for="c in categories" :key="c.key ?? 'ALL'" type="button" :class="{ active: type === c.key }" :aria-pressed="type === c.key" @click="selectType(c.key)"><VIcon :name="c.icon" :size="16" />{{ c.label }}</button></div>
      <label class="library-search"><VIcon name="search" :size="17" /><input v-model="keyword" placeholder="搜索素材名称" aria-label="搜索素材" /></label>
      <CollectionLayoutSwitch v-model="layout" label="素材排列方式" />
    </div>
    <div class="library-summary"><span>{{ countInfo || `共 ${total} 个素材` }}</span>
      <div v-if="usage" class="storage" :class="{ full: usage.storageBytes >= usage.storageLimit }" :title="`存储空间已用 ${fileSize(usage.storageBytes)} / ${fileSize(usage.storageLimit)}`"><span class="storage-bar"><i :style="{ width: storagePct + '%' }" /></span><span>{{ fileSize(usage.storageBytes) }} / {{ fileSize(usage.storageLimit) }}</span></div>
    </div>
    <div v-if="selected.size" class="selection-bar" role="status"><button type="button" class="btn sm" @click="toggleAll">{{ selected.size === assets.length ? '取消全选' : '全选本页' }}</button><strong>已选择 {{ selected.size }} 个素材</strong><button type="button" class="link-btn" @click="selected = new Set()">清空</button><span class="grow" /><button type="button" class="btn primary sm" :disabled="adding" @click="addToCreation"><VIcon name="plus" :size="15" />{{ adding ? '正在加入…' : '加入创作' }}</button></div>
    <div ref="viewport" class="library-content" role="region" aria-label="素材列表" :aria-busy="loading" tabindex="0">
      <ContentTransition :view-key="`${contentKey}:${layout}`" :pending="loading && !resolved">
        <div v-if="loading && !resolved" class="library-collection cards"><div v-for="n in 8" :key="n" class="skeleton loading-card" /></div>
      <LibraryEmpty v-else-if="loadError" icon="alert" title="暂时无法加载素材" :description="loadError"><button type="button" class="btn" @click="load">重新加载</button></LibraryEmpty>
      <LibraryEmpty v-else-if="!assets.length" :icon="keyword ? 'search' : type ? ICON[type] : 'folder'" :title="keyword ? '没有找到相关素材' : type ? `还没有${LABEL[type]}素材` : '把创作素材放在一起'" :description="keyword ? '换个关键词，或查看其他类型的素材。' : '上传图片、视频和音频，也可以保存文案、脚本等文本内容。'">
        <button v-if="keyword" type="button" class="btn" @click="keyword = ''">清空搜索</button><button v-else type="button" class="btn primary" @click="type === 'TEXT' ? textOpen = true : uploadOpen = true"><VIcon :name="type === 'TEXT' ? 'plus' : 'upload'" :size="16" />{{ type === 'TEXT' ? '新建文本' : '上传素材' }}</button>
      </LibraryEmpty>
      <div v-else class="library-collection" :class="layout">
        <article v-for="a in assets" :key="a.id" class="asset-card card" :class="{ selected: selected.has(a.id) }">
          <RouterLink :to="`/assets/${a.id}`" class="asset-preview" :class="a.assetType.toLowerCase()" :aria-label="`查看素材：${a.name}`"><img v-if="a.assetType === 'IMAGE' && a.url" :src="a.url" :alt="a.name" loading="lazy" /><video v-else-if="a.assetType === 'VIDEO' && a.url" :src="a.url + '#t=0.1'" preload="metadata" muted /><div v-else-if="a.assetType === 'TEXT'" class="text-preview">{{ a.textPreview || '文本素材' }}</div><span v-else class="media-symbol"><VIcon :name="ICON[a.assetType]" :size="36" :stroke="1.5" /><small v-if="a.assetType === 'AUDIO'">音频素材</small></span><span v-if="a.durationMs" class="duration">{{ duration(a.durationMs) }}</span></RouterLink>
          <button type="button" class="asset-check" :class="{ checked: selected.has(a.id) }" role="checkbox" :aria-checked="selected.has(a.id)" :aria-label="`选择 ${a.name}`" @click="toggle(a.id)"><VIcon v-if="selected.has(a.id)" name="check" :size="13" :stroke="3" /></button>
          <div class="asset-info"><div class="asset-title-row"><RouterLink :to="`/assets/${a.id}`" class="asset-name" :title="a.name">{{ a.name }}</RouterLink><span class="tag gray">{{ LABEL[a.assetType] }}</span></div><div class="asset-meta"><span>{{ fileSize(a.sizeBytes) }}</span><span>{{ dateOnly(a.createdAt) }}</span><RouterLink :to="`/assets/${a.id}`" class="asset-open" :aria-label="`查看 ${a.name} 详情`"><VIcon name="arrow-right" :size="16" /></RouterLink></div></div>
        </article>
      </div>
      </ContentTransition>
    </div>
    <footer v-if="total > pageSize" class="library-pagination"><span class="muted">共 {{ total }} 个素材</span><div class="row"><button type="button" class="btn sm" :disabled="loading || page <= 1" @click="page--">上一页</button><span>第 {{ page }} / {{ pageCount }} 页</span><button type="button" class="btn sm" :disabled="loading || page >= pageCount" @click="page++">下一页</button></div></footer>
    <UploadPanel :open="uploadOpen" @close="uploadOpen = false" @uploaded="afterUpload" />
    <ModalDialog :open="textOpen" title="新建文本素材" :width="640" @close="textOpen = false"><form id="asset-text-form" class="text-form" @submit.prevent="createText"><label class="field">素材名称<input v-model="textName" class="input" maxlength="100" placeholder="例如：品牌介绍、口播脚本" /></label><label class="field">文本内容<textarea v-model="textBody" class="input" rows="9" placeholder="粘贴或输入需要保存的内容" required /></label></form><template #footer><button type="button" class="btn" :disabled="savingText" @click="textOpen = false">取消</button><button type="submit" form="asset-text-form" class="btn primary" :disabled="savingText || !textBody.trim()">{{ savingText ? '保存中…' : '保存素材' }}</button></template></ModalDialog>
  </div>
</template>

<style scoped>
.storage { display: flex; align-items: center; gap: 9px; }
.storage-bar { width: 96px; height: 4px; background: var(--border); border-radius: 4px; overflow: hidden; }
.storage-bar i { display: block; height: 100%; background: var(--accent); border-radius: inherit; }
.storage.full { color: var(--warning); }
.storage.full i { background: var(--warning); }
.selection-bar { display: flex; flex: none; align-items: center; flex-wrap: wrap; gap: 12px; padding: 8px 12px; margin-bottom: 12px; border-radius: 10px; background: var(--primary-soft); font-size: 13px; }
.asset-card { position: relative; min-width: 0; box-shadow: none; transition: border-color .15s; overflow: hidden; }
.asset-card:hover { border-color: var(--border-strong); }
.asset-card.selected { border-color: var(--primary); }
.asset-preview { position: relative; display: flex; align-items: center; justify-content: center; aspect-ratio: 16 / 10; overflow: hidden; background: #edf3ef; color: var(--primary-text); }
.asset-preview img, .asset-preview video { width: 100%; height: 100%; object-fit: cover; }
.asset-preview.audio { background: #edf3f7; color: #547a92; }
.asset-preview.text { background: #f8f7ef; }
.media-symbol { display: flex; flex-direction: column; align-items: center; gap: 12px; opacity: .75; }
.media-symbol small { font-size: 12px; }
.text-preview { padding: 28px 22px 18px; height: 100%; overflow: hidden; font-size: 13px; line-height: 1.85; white-space: pre-wrap; color: #7f7c65; width: 100%; mask-image: linear-gradient(#000 70%, transparent); }
.duration { position: absolute; bottom: 8px; right: 8px; background: #0009; color: white; padding: 2px 5px; border-radius: 4px; font-size: 11px; }
.asset-check { position: absolute; top: 12px; left: 12px; display: grid; place-items: center; width: 22px; height: 22px; border: 1.5px solid var(--border-strong); border-radius: 6px; background: #fffffff0; padding: 0; color: white; }
.asset-check.checked { border-color: var(--primary); background: var(--primary); }
.asset-info { padding: 13px 14px 12px; min-width: 0; }
.asset-title-row { display: flex; align-items: center; gap: 8px; }
.asset-name { flex: 1; min-width: 0; color: var(--text); font-weight: 600; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.asset-info .tag { font-size: 10px; padding: 1px 6px; }
.asset-meta { display: flex; align-items: center; gap: 10px; color: var(--muted); font-size: 11px; margin-top: 10px; }
.asset-open { margin-left: auto; display: flex; color: var(--muted); }
.list .asset-card, .compact .asset-card { display: flex; align-items: center; padding: 10px 14px 10px 46px; }
.list .asset-preview { width: 120px; height: 76px; flex: none; border-radius: 7px; }
.list .asset-info { flex: 1; padding: 0 0 0 18px; }
.list .asset-check, .compact .asset-check { top: calc(50% - 11px); left: 14px; }
.compact .asset-preview { width: 52px; height: 44px; flex: none; border-radius: 5px; }
.compact .asset-info { display: flex; align-items: center; flex: 1; gap: 20px; padding: 0 0 0 14px; }
.compact .asset-title-row { flex: 1; min-width: 0; }
.compact .asset-meta { width: 190px; margin: 0; }
.compact .media-symbol small, .compact .duration { display: none; }
.compact .media-symbol :deep(svg) { width: 22px; height: 22px; }
.compact .text-preview { padding: 4px; font-size: 9px; }
.loading-card { height: 240px; }
.text-form { display: flex; flex-direction: column; gap: 18px; padding-top: 4px; }
@media (max-width: 1100px) { .compact .asset-meta { width: 150px; }
.storage-bar { width: 64px; } }
</style>
