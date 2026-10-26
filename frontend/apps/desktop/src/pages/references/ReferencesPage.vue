<script setup lang="ts">
import ContentTransition from "@/components/common/ContentTransition.vue";
import PageHeader from "@/components/common/PageHeader.vue";
import { computed, onActivated, onBeforeUnmount, ref, watch } from "vue";
import { useReturnRefresh } from "@/composables/useReturnRefresh";
import { useRoute, useRouter } from "vue-router";
import UserAvatar from "@/components/common/UserAvatar.vue";
import VIcon from "@/components/common/VIcon.vue";
import CollectionLayoutSwitch from "@/components/common/CollectionLayoutSwitch.vue";
import CollectionPagination from "@/components/common/CollectionPagination.vue";
import VideoCollection from "@/components/creators/VideoCollection.vue";
import { useCollectionLayout } from "@/composables/useCollectionLayout";
import { useVideoPageSize } from "@/composables/useVideoPageSize";
import TextModelSelect from "@/components/common/TextModelSelect.vue";
import { useDirectAnalysis } from "@/components/creators/use-direct-analysis";
import { creatorApi, referenceApi } from "@/api/modules";
import { errorMessage } from "@/api/http";
import { useLibrary } from "@/stores/library";
import { useSession } from "@/stores/session";
import { useToast } from "@/stores/toast";
import type { ReferenceVideo } from "@/types/content";

/** UI-11：参考视频库。链接收录不扣积分；分析沿用户模型偏好直接提交；单视频复刻不强制添加博主。 */
const router = useRouter();
const route = useRoute();
const library = useLibrary();
const session = useSession();
const toast = useToast();
const link = ref("");
const keyword = ref("");
const creatorId = ref<number | null>(null);
const status = ref("");
const sort = ref("time");
const series = ref("");
const seriesOptions = ref<string[]>([]);
const list = ref<ReferenceVideo[]>([]);
const contentKey = ref("initial");
const total = ref(0);
const page = ref(1);
const pageSize = useVideoPageSize();
const selected = ref<Set<number>>(new Set());
const busy = ref(false);
const analysisModelId = ref<number | null>(null);
const selectedVideos = computed(() => list.value.filter(video => selected.value.has(video.id)));
const { busy: analysisBusy, message: analysisMessage, lockedModelId: analysisLockedModelId, start: submitAnalysis } =
  useDirectAnalysis(selectedVideos, analysisModelId, computed(() => session.profile?.id ?? null));
const listViewport = ref<HTMLElement | null>(null);
const layout = useCollectionLayout("vimix.videos.layout");
const listLoading = ref(false);
const listError = ref<string | null>(null);
let seq = 0;
let selectionAccount: number | null = null;

function availableCreator(value: unknown): number | null {
  if (typeof value !== "number" && (typeof value !== "string" || !/^\d+$/.test(value))) return null;
  const valueId = Number(value);
  return Number.isSafeInteger(valueId) && (valueId === 0 || library.creators.some(c => c.id === valueId)) ? valueId : null;
}

function selectCreator(value: number): void {
  if (creatorId.value !== value) {
    creatorId.value = value;
    keyword.value = "";
    series.value = "";
    status.value = "";
    list.value = [];
    total.value = 0;
  }
  if (session.profile) {
    try { localStorage.setItem(`vimix.references.creator.${session.profile.id}`, String(value)); }
    catch { /* 本机偏好存储不可用时仍可正常切换。 */ }
  }
  if (route.path === "/references" && route.query.creator !== String(value)) {
    void router.replace({ path: "/references", query: { ...route.query, creator: String(value) } });
  }
}

function ensureCreatorSelection(fromRoute = false): void {
  if (!library.loaded || !session.profile) return;
  const sameAccount = selectionAccount === session.profile.id;
  const requested = availableCreator(route.query.creator);
  if (sameAccount && availableCreator(creatorId.value) !== null && (!fromRoute || requested === null)) return;
  let saved: number | null = null;
  try { saved = availableCreator(localStorage.getItem(`vimix.references.creator.${session.profile.id}`)); }
  catch { /* 首次打开时使用已有作品的博主。 */ }
  selectionAccount = session.profile.id;
  selectCreator(requested ?? saved ?? library.creators.find(c => c.referenceCount > 0)?.id ?? library.creators[0]?.id ?? 0);
}

async function load(): Promise<void> {
  const mine = ++seq;
  if (creatorId.value === null) { list.value = []; total.value = 0; return; }
  listLoading.value = true;
  listError.value = null;
  const query = { creatorId: creatorId.value, analysisStatus: status.value, seriesName: series.value, keyword: keyword.value, sort: sort.value, page: page.value, pageSize: pageSize.value };
  try {
    const result = await referenceApi.list(query);
    if (mine !== seq) return;
    total.value = result.total;
    const lastPage = Math.max(1, Math.ceil(result.total / pageSize.value));
    if (page.value > lastPage) { page.value = lastPage; return; }
    list.value = result.list;
    contentKey.value = JSON.stringify(query);
  } catch (e) {
    if (mine === seq) listError.value = errorMessage(e);
  } finally {
    if (mine === seq) listLoading.value = false;
  }
}
watch([() => library.loaded, () => library.creators, () => session.profile?.id], () => ensureCreatorSelection(), { immediate: true });
watch(() => route.query.creator, () => { if (route.path === "/references") ensureCreatorSelection(true); });
onActivated(() => ensureCreatorSelection(true));
useReturnRefresh(() => load());
watch([creatorId, status, sort, series, pageSize], () => { selected.value = new Set(); if (page.value !== 1) page.value = 1; else void load(); }, { immediate: true });
watch(page, () => { selected.value = new Set(); void load(); });
watch([creatorId, status, sort, series, keyword, page, pageSize, layout], () => {
  if (listViewport.value) listViewport.value.scrollTop = 0;
});
// 系列跟随当前选中的博主，丢弃快速切换前的请求结果。
watch([creatorId, () => library.creators], async ([id]) => {
  const ids = id && id > 0 ? [id] : [];
  const lists = await Promise.all(ids.map((cid) => creatorApi.get(cid).then((d) => d.series).catch(() => [] as string[])));
  if (id !== creatorId.value) return;
  seriesOptions.value = [...new Set(lists.flat())].sort();
  if (series.value && !seriesOptions.value.includes(series.value)) series.value = "";
}, { immediate: true });
let kwTimer: ReturnType<typeof setTimeout> | null = null;
watch(keyword, () => {
  selected.value = new Set();
  if (kwTimer) clearTimeout(kwTimer);
  kwTimer = setTimeout(() => { if (page.value !== 1) page.value = 1; else void load(); }, 300);
});
onBeforeUnmount(() => { if (kwTimer) clearTimeout(kwTimer); });

async function add(): Promise<void> {
  if (!link.value.trim()) return;
  busy.value = true;
  try {
    const v = await referenceApi.add(link.value.trim());
    selectCreator(v.creatorId ?? 0);
    link.value = "";
    toast.success(`已收录：${v.title.slice(0, 20)}`);
    await Promise.all([load(), library.refresh()]);
  } catch (e) {
    toast.error(errorMessage(e));
  } finally {
    busy.value = false;
  }
}

function toggle(id: number): void {
  const next = new Set(selected.value);
  if (next.has(id)) next.delete(id);
  else next.add(id);
  selected.value = next;
}
function toggleAll(): void {
  selected.value = selected.value.size === list.value.length ? new Set() : new Set(list.value.map((v) => v.id));
}

async function analysisDeleted(videoId: number): Promise<void> {
  selected.value = new Set([...selected.value].filter(id => id !== videoId));
  try { await Promise.all([load(), library.refresh()]); }
  catch (cause) { toast.error(`报告已删除，刷新列表失败：${errorMessage(cause)}`); }
}

async function analyze(): Promise<void> {
  const submittedFrom = route.fullPath;
  const result = await submitAnalysis();
  if (!result?.complete || !result.isCurrent()) return;
  toast.success(`已提交 ${result.acceptedCount} 条视频分析`);
  selected.value = new Set();
  if (route.fullPath === submittedFrom) await router.push("/tasks");
}
</script>

<template>
  <div class="page references-page">
    <PageHeader title="参考视频" description="收录并分析博主的参考视频，学习其内容风格与表达方式，为你的创作提供灵感。" />
    <section class="creator-switcher" aria-label="选择博主">
      <div class="creator-options" role="group" aria-label="博主与收录分类">
        <template v-if="!library.loaded"><div v-for="n in 3" :key="n" class="creator-placeholder skeleton" /></template>
        <template v-else>
          <button v-for="c in library.creators" :key="c.id" type="button" class="creator-choice" :class="{ active: creatorId === c.id }"
                  :aria-pressed="creatorId === c.id" :aria-label="`查看 ${c.nickname} 的参考视频`" :title="c.nickname" @click="selectCreator(c.id)">
            <UserAvatar :src="c.avatarUrl" :name="c.nickname" :size="36" />
            <span class="creator-choice-text"><strong class="ellipsis">{{ c.nickname }}</strong><small>{{ c.referenceCount }} 条视频</small></span>
            <VIcon v-if="creatorId === c.id" name="check-circle" :size="16" />
          </button>
          <button type="button" class="creator-choice" :class="{ active: creatorId === 0 }" :aria-pressed="creatorId === 0" @click="selectCreator(0)">
            <span class="standalone-icon"><VIcon name="video" :size="20" /></span><span class="creator-choice-text"><strong>单独收录</strong><small>通过链接收录的视频</small></span>
            <VIcon v-if="creatorId === 0" name="check-circle" :size="16" />
          </button>
        </template>
      </div>
      <RouterLink to="/creators?add=1" class="btn creator-add"><VIcon name="plus" :size="16" />添加博主</RouterLink>
    </section>
    <div class="collect card">
      <label class="field-l"><VIcon name="link" /><input v-model="link" placeholder="粘贴抖音视频链接或分享文案" aria-label="抖音视频链接" @keydown.enter="add" /></label>
      <button type="button" class="btn soft lg" :disabled="busy || !link.trim()" @click="add">{{ busy ? "解析中…" : "收录视频" }}</button>
    </div>
    <div class="list-controls">
    <div class="filters">
      <label class="field-l search"><VIcon name="search" /><input v-model="keyword" placeholder="搜索视频标题、博主名称" aria-label="搜索" /></label>
      <label class="filter"><span>系列</span><select v-model="series" aria-label="系列"><option value="">全部系列</option><option v-for="sn in seriesOptions" :key="sn" :value="sn">{{ sn }}</option></select></label>
      <label class="filter"><span>分析状态</span><select v-model="status" aria-label="分析状态"><option value="">全部状态</option><option value="DONE">已分析</option><option value="NONE">未分析</option><option value="RUNNING">分析中</option><option value="FAILED">失败</option></select></label>
      <label class="filter"><span>排序</span><select v-model="sort" aria-label="排序"><option value="time">发布时间</option><option value="likes">点赞数</option><option value="comments">评论数</option></select></label>
    </div>
    <div v-if="creatorId !== null" class="selbar">
      <button type="button" class="check" :class="{ on: selected.size > 0 }" role="checkbox" :aria-checked="selected.size === 0 ? false : selected.size === list.length ? true : 'mixed'" aria-label="全选" :disabled="!list.length" @click="toggleAll"><VIcon v-if="selected.size" name="check" :size="14" :stroke="3" /></button>
      <strong>已选择 {{ selected.size }} 条参考视频</strong><span class="grow" />
      <CollectionLayoutSwitch v-model="layout" label="视频排列方式" />
      <TextModelSelect v-model="analysisModelId" class="analysis-model" :active="true" requires-images :disabled="analysisBusy" :locked-value="analysisLockedModelId" />
      <button type="button" class="btn primary lg" :disabled="analysisBusy || !selected.size || (analysisModelId === null && analysisLockedModelId === undefined)" @click="analyze"><VIcon name="play-fill" :size="15" />{{ analysisBusy ? '提交中…' : '分析选中视频' }}</button>
    </div>
    <p v-if="analysisMessage" class="analysis-message" role="status">{{ analysisMessage }} <RouterLink to="/tasks">查看任务列表</RouterLink></p>
    </div>
    <div v-if="creatorId === null" class="library-loading skeleton" role="status"><span class="sr-only">正在加载博主与视频…</span></div>
    <div v-else ref="listViewport" class="video-viewport" role="region" aria-label="参考视频列表" :aria-busy="listLoading" tabindex="0">
      <ContentTransition :view-key="`${creatorId}:${contentKey}:${Boolean(listError)}`" :pending="listLoading && !list.length">
          <div v-if="listError" class="collection-state card"><p>{{ listError }}</p><button type="button" class="btn" @click="load">重新加载</button></div>
        <div v-else-if="listLoading && !list.length" class="collection-state card" role="status">正在加载视频…</div>
        <div v-else-if="!list.length" class="collection-state card">
          <template v-if="keyword || series || status"><p>当前筛选下没有视频</p><button type="button" class="btn" @click="keyword = ''; series = ''; status = ''">清空筛选</button></template>
          <template v-else-if="creatorId === 0 && !library.creators.length"><p>添加一位博主，开始浏览他的作品；也可以在上方粘贴视频链接收录。</p><button type="button" class="btn primary" @click="router.push('/creators?add=1')">添加博主</button></template>
          <template v-else><p>{{ creatorId === 0 ? '粘贴上方视频链接，收录第一条参考视频' : '这位博主还没有收录的作品，可以前往博主资料更新作品目录。' }}</p><button v-if="creatorId" type="button" class="btn" @click="router.push(`/creators/${creatorId}?tab=videos`)">查看博主作品</button></template>
        </div>
        <VideoCollection v-else :videos="list" :selected="selected" :layout="layout" @toggle="toggle" @analysis-deleted="analysisDeleted" />
        </ContentTransition>
    </div>
    <CollectionPagination v-if="creatorId !== null" v-model="page" v-model:page-size="pageSize" class="video-pagination" :total="total" :loading="listLoading" label="参考视频分页" />
  </div>
</template>

<style scoped>
/* 页面本身不滚动；筛选区占固定空间，余下高度全部交给下方列表。 */
.references-page { display: flex; flex-direction: column; min-height: 0; overflow: hidden; padding-bottom: 16px; scrollbar-gutter: auto; }
.creator-switcher, .collect, .list-controls { flex: none; }
.creator-switcher { display: flex; align-items: center; gap: 12px; min-width: 0; margin-bottom: 12px; }
.creator-options { flex: 1; min-width: 0; display: flex; align-items: center; gap: 10px; overflow-x: auto; padding: 3px; overscroll-behavior-x: contain; }
.creator-choice { display: inline-flex; align-items: center; gap: 10px; flex: none; min-height: 62px; max-width: 252px; padding: 10px 14px; border: 1px solid var(--border); border-radius: 12px; background: var(--surface); text-align: left; }
.creator-choice:hover { border-color: var(--border-strong); background: var(--surface-soft); }
.creator-choice.active { border-color: var(--primary); background: var(--primary-soft); color: var(--primary-text); }
.creator-choice-text { display: flex; flex-direction: column; gap: 4px; min-width: 0; }
.creator-choice-text strong { font-size: 14px; font-weight: 600; }
.creator-choice-text small { color: var(--muted); font-size: 12px; }
.standalone-icon { width: 36px; height: 36px; display: grid; place-items: center; border-radius: 50%; background: var(--bg-mint); color: var(--primary-text); }
.creator-add { flex: none; }
.creator-placeholder { width: 180px; height: 62px; flex: none; }
.collect { display: flex; gap: 12px; padding: 12px; box-shadow: none; }
.list-controls { padding: 12px 0; }
.library-loading { flex: 1; min-height: 0; }
.video-viewport { flex: 1; min-height: 0; overflow: auto; overscroll-behavior: contain; scrollbar-gutter: stable; padding-right: 4px; }
.collection-state { display: flex; flex-direction: column; align-items: center; justify-content: center; min-height: 180px; padding: 24px 16px; color: var(--muted); text-align: center; box-shadow: none; }
.collection-state p { margin: 0 0 14px; }
.field-l { flex: 1; display: flex; align-items: center; gap: 10px; height: 44px; padding: 0 16px; border: 1px solid var(--border); border-radius: 10px; background: var(--surface); color: var(--muted); }
.field-l input { flex: 1; border: 0; outline: none; font-size: 15px; background: transparent; }
.filters { display: flex; flex-wrap: wrap; gap: 12px; margin: 0 0 12px; }
.search { flex: none; width: 330px; }
.filter { display: flex; align-items: center; gap: 10px; height: 44px; padding: 0 10px 0 16px; border: 1px solid var(--border); border-radius: 10px; background: var(--surface); }
.filter:focus-within { border-color: var(--accent); box-shadow: 0 0 0 2px var(--primary-soft-2); }
.filter select { height: 100%; border: 0; border-radius: 0; padding: 0 4px; background: transparent; min-width: 120px; outline: none; cursor: pointer; }
.selbar { display: flex; align-items: center; flex-wrap: wrap; gap: 12px; padding: 10px 16px; border-radius: 12px; background: var(--primary-soft); }
.selbar strong { white-space: nowrap; font-size: 13px; }
.analysis-model { margin: 0; max-width: 360px; }
.analysis-model :deep(label) { flex-wrap: nowrap; font-size: 13px; }
.analysis-model :deep(select) { height: 38px; }
.analysis-message { font-size: 13px; line-height: 1.6; overflow-wrap: anywhere; margin: 10px 0 0; color: var(--danger); }
.analysis-message a { margin-left: 8px; color: var(--info); }
.check { width: 22px; height: 22px; border-radius: 5px; border: 1.6px solid var(--border-strong); background: var(--surface); color: #fff; display: grid; place-items: center; padding: 0; }
.check.on { background: var(--primary); border-color: var(--primary); color: var(--on-primary); }
.check:disabled { cursor: default; opacity: .5; }
.video-pagination { margin-top: 12px; }
</style>
