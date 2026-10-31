<script setup lang="ts">
import LazyVideoThumbnail from "@/components/common/LazyVideoThumbnail.vue";
import ContentTransition from "@/components/common/ContentTransition.vue";
import PageHeader from "@/components/common/PageHeader.vue";
import CollectionPagination from "@/components/common/CollectionPagination.vue";
import { usePageSize } from "@/composables/usePageSize";
import { onBeforeUnmount, onMounted, ref, watch } from "vue";
import { useReturnRefresh } from "@/composables/useReturnRefresh";
import { useRoute, useRouter } from "vue-router";
import VIcon from "@/components/common/VIcon.vue";
import { workApi } from "@/api/modules";
import { errorMessage } from "@/api/http";
import { useWorkActions } from "@/composables/useWorkActions";
import { useLibrary } from "@/stores/library";
import { useToast } from "@/stores/toast";
import type { Work } from "@/types/content";
import { dateOnly, dateTime, duration } from "@/utils/format";
import "@/styles/library.css";

/** UI-28：恢复区。浏览和下载不续期；恢复或移入素材库前检查当前权益与容量；最终清理后不可恢复。 */
type WorkType = Work["workType"];
const route = useRoute();
const router = useRouter();
const library = useLibrary();
const toast = useToast();
const actions = useWorkActions();
const group = ref<string>(route.query.group ? String(route.query.group) : "");
const type = ref<WorkType>("VIDEO");
const keyword = ref("");
const sort = ref<"EXPIRES" | "PURGE">("PURGE");
const works = ref<Work[]>([]);
const page = ref(1);
const total = ref(0);
const pageSize = usePageSize("vimix.recovery.pageSize");
const pageViewport = ref<HTMLElement | null>(null);
const contentKey = ref("initial");
// 展示内容与已完成的查询一起切换，空态不能在旧面板淡出前改成新分类。
const displayedType = ref<WorkType>(type.value);
const resolved = ref(false);
const loading = ref(false);
let loadSequence = 0;
const busy = ref<number | null>(null);
const TYPES: { key: WorkType; label: string }[] = [{ key: "IMAGE", label: "图片" }, { key: "VIDEO", label: "视频" }, { key: "AUDIO", label: "音频" }, { key: "TEXT", label: "文案" }];

async function load(): Promise<void> {
  const request = ++loadSequence;
  const query = { recovery: true, group: group.value || null, type: type.value, keyword: keyword.value, sort: sort.value, page: page.value, pageSize: pageSize.value };
  loading.value = true;
  try {
    const result = await workApi.list(query);
    if (request !== loadSequence) return;
    total.value = result.total;
    const lastPage = Math.max(1, Math.ceil(result.total / query.pageSize));
    if (page.value > lastPage) { page.value = lastPage; return; }
    works.value = result.list;
    displayedType.value = query.type;
    resolved.value = true;
    contentKey.value = JSON.stringify(query);
  } catch (e) {
    if (request === loadSequence) toast.error(errorMessage(e));
  } finally {
    if (request === loadSequence) loading.value = false;
  }
}
useReturnRefresh(() => load());
onMounted(() => { void load(); void library.refreshWorkGroups().catch(() => undefined); });
function resetPage(): void {
  if (timer) { clearTimeout(timer); timer = null; }
  if (pageViewport.value) pageViewport.value.scrollTop = 0;
  if (page.value !== 1) page.value = 1;
  else void load();
}
watch([group, type, sort, pageSize], () => {
  if (route.path !== "/works/recovery") return;
  void router.replace({ query: group.value ? { group: group.value } : {} });
  resetPage();
});
watch(page, () => { if (pageViewport.value) pageViewport.value.scrollTop = 0; void load(); });
let timer: ReturnType<typeof setTimeout> | null = null;
watch(keyword, () => { if (timer) clearTimeout(timer); timer = setTimeout(resetPage, 300); });
onBeforeUnmount(() => { loadSequence++; if (timer) clearTimeout(timer); });
watch([() => route.path, () => route.query.group], ([path, value]) => { if (path === "/works/recovery") group.value = value ? String(value) : ""; });

function daysLeft(w: Work): number {
  return w.purgeAt ? Math.max(0, Math.ceil((new Date(w.purgeAt).getTime() - Date.now()) / 86_400_000)) : 0;
}
async function act(w: Work, kind: "recover" | "move"): Promise<void> {
  busy.value = w.id;
  try {
    const ok = kind === "recover" ? !!(await actions.extend(w)) : await actions.move(w);
    if (ok) { await load(); await library.refreshWorkGroups(); }
  } finally {
    busy.value = null;
  }
}
</script>

<template>
  <div class="page library-page">
    <PageHeader title="作品恢复区" description="查看到期作品，在保留期内下载、恢复或添加到素材库。"><button type="button" class="btn" @click="router.push({ path: '/works', query: group ? { group } : {} })"><VIcon name="arrow-left" :size="16" />返回作品库</button></PageHeader>
    <div ref="pageViewport" class="library-content" role="region" aria-label="恢复区内容" tabindex="0">
    <div class="head">
      <div class="tools"><label class="search"><VIcon name="search" /><input v-model="keyword" placeholder="搜索作品名称" aria-label="搜索作品" /></label>
        <select v-model="group" class="sel" aria-label="来源分组"><option value="">全部博主</option>
          <option v-for="g in library.workGroups" :key="g.sourceGroupKey" :value="g.sourceGroupKey">{{ g.sourceGroupKey === "unassigned" ? "未归属博主" : g.sourceGroupName }}</option></select></div></div>
    <div class="info"><VIcon name="info" :size="22" /><div>到期作品保留30天，期间可下载、恢复或添加到素材库。<br />会员到期不会缩短已有作品期限，素材仍永久保留。</div></div>
    <div class="tabs" role="tablist"><button v-for="t in TYPES" :key="t.key" type="button" role="tab" :aria-selected="type === t.key" :class="{ on: type === t.key }" @click="type = t.key">{{ t.label }}</button></div>
    <div class="table card" :aria-busy="loading">
      <div class="th"><span>作品</span>
        <button type="button" :class="{ on: sort === 'EXPIRES' }" @click="sort = 'EXPIRES'">原到期时间 <VIcon name="chevron-down" :size="14" /></button>
        <button type="button" :class="{ on: sort === 'PURGE' }" @click="sort = 'PURGE'">最终清理时间 <VIcon name="chevron-down" :size="14" /></button><span>操作</span></div>
      <ContentTransition :view-key="contentKey" :pending="loading && !resolved">
        <div v-if="loading && !resolved" class="skeleton" style="height: 300px; margin: 12px" />
      <div v-else-if="!works.length" class="empty muted">恢复区暂无{{ TYPES.find((t) => t.key === displayedType)?.label }}作品</div>
      <div v-for="w in works" :key="w.id" class="tr">
        <div class="wk"><span class="thumb"><LazyVideoThumbnail v-if="w.workType === 'VIDEO' && w.previewUrl" :src="w.previewUrl + '#t=0.5'" preload="metadata" muted />
          <img loading="lazy" decoding="async" v-else-if="w.workType === 'IMAGE' && w.previewUrl" :src="w.previewUrl" :alt="w.title" /><span v-else-if="w.workType === 'AUDIO'" class="audio-mark"><VIcon name="volume" :size="30" />音频</span><small v-else class="tx">{{ w.textContent }}</small>
          <span v-if="w.durationMs" class="dur">{{ duration(w.durationMs) }}</span></span>
          <div><strong>{{ w.title }}</strong><div class="muted">来自：{{ w.sourceGroupName }}</div><div class="muted">首次保存 {{ dateOnly(w.savedAt) }}</div></div></div>
        <div><div>{{ dateTime(w.expiresAt) }}</div><span class="left"><VIcon name="clock" :size="16" />剩余 {{ daysLeft(w) }} 天</span></div>
        <div>{{ dateTime(w.purgeAt) }}</div>
        <div class="acts">
          <button type="button" class="btn" @click="actions.download(w)"><VIcon name="download" />下载</button>
          <button type="button" class="btn" :disabled="busy === w.id" @click="act(w, 'recover')"><VIcon name="refresh" />恢复</button>
          <button v-if="w.workType !== 'TEXT'" type="button" class="btn" :disabled="busy === w.id" @click="act(w, 'move')"><VIcon name="folder" />添加到素材库</button>
        </div>
      </div>
      </ContentTransition>
    </div>
    <CollectionPagination v-model="page" v-model:page-size="pageSize" class="recovery-pagination" :total="total" :loading="loading" label="恢复区分页" />
    <div class="foot"><span><VIcon name="volume" />浏览和下载<b>不</b>续期；恢复或移库前检查权益与容量。</span><span><VIcon name="alert" class="warn" />最终清理后无法恢复，请在清理日期前处理。</span></div>
    </div>
  </div>
</template>

<style scoped>
.recovery-pagination { margin-top: 16px; }
.head { display: flex; justify-content: space-between; align-items: center; margin: 0 0 14px; }
.tools { display: flex; flex-wrap: wrap; gap: 14px; min-width: 0; }
.search { display: flex; align-items: center; gap: 8px; height: 50px; padding: 0 14px; width: 306px; border: 1px solid var(--border); border-radius: 10px; background: var(--surface); color: var(--muted); }
.search input { flex: 1; border: 0; outline: none; font-size: 15px; }
.sel { height: 50px; width: 262px; border: 1px solid var(--border); border-radius: 10px; padding: 0 14px; background: var(--surface); font-size: 15px; }
.info { display: flex; gap: 14px; padding: 18px 22px; border-radius: 12px; background: var(--bg-mint); color: var(--text-2); line-height: 1.9; }
.info :deep(svg) { color: var(--primary-text); margin-top: 4px; }
.tabs { display: flex; gap: 40px; margin: 22px 0 12px; }
.tabs button { border: 0; background: none; font-size: 18px; padding: 4px 4px 8px; color: var(--text-2); border-bottom: 3px solid transparent; }
.tabs button.on { color: var(--primary-text); font-weight: 700; border-color: var(--primary); }
.table { box-shadow: none; overflow: hidden; }
.table :deep(.route-motion-enter-active), .table :deep(.route-motion-leave-active) { transition-property: opacity; will-change: opacity; }
.table :deep(.route-motion-enter-from), .table :deep(.route-motion-leave-to) { transform: none; }
.th, .tr { display: grid; grid-template-columns: minmax(220px, 1.5fr) minmax(140px, .7fr) minmax(140px, .7fr) minmax(260px, 1fr); gap: 16px; align-items: center; padding: 0 22px; }
.th { height: 58px; background: var(--surface-soft); border-bottom: 1px solid var(--border); color: var(--text-2); }
.th button { border: 0; background: none; text-align: left; color: var(--text-2); display: inline-flex; align-items: center; gap: 4px; font-size: 15px; }
.th button.on { color: var(--primary-text); font-weight: 600; }
.tr { min-height: 142px; border-bottom: 1px solid var(--border); align-items: start; padding-top: 20px; padding-bottom: 18px; }
.tr:last-child { border-bottom: 0; }
.wk { display: flex; gap: 16px; min-width: 0; }
.wk > div { min-width: 0; }
.wk strong { display: block; font-size: 17px; margin-bottom: 6px; overflow-wrap: anywhere; }
.wk .muted { line-height: 1.7; }
.thumb { position: relative; width: 112px; height: 76px; border-radius: 8px; overflow: hidden; background: var(--surface-muted); flex: none; }
.thumb video, .thumb img { width: 100%; height: 100%; object-fit: cover; }
.audio-mark { display: flex; width: 100%; height: 100%; align-items: center; justify-content: center; gap: 10px; color: var(--text-2); }
.tx { display: block; padding: 8px; font-size: 12px; color: var(--text-2); }
.dur { position: absolute; right: 6px; bottom: 6px; background: rgba(0, 0, 0, .55); color: #fff; font-size: 12.5px; padding: 1px 7px; border-radius: 5px; }
.left { display: inline-flex; gap: 6px; align-items: center; margin-top: 12px; padding: 4px 12px; border-radius: 6px; background: var(--primary-soft); color: var(--primary-text); font-size: 14px; }
.acts { display: flex; flex-wrap: wrap; gap: 8px; justify-content: flex-end; }
.empty { padding: 50px; text-align: center; }
.foot { display: flex; flex-wrap: wrap; gap: 12px; justify-content: space-between; align-items: center; margin-top: 30px; padding: 16px 24px; border-radius: 12px; background: var(--bg-mint); color: var(--text-2); }
.foot span { display: inline-flex; gap: 10px; align-items: center; }
.foot b { color: var(--primary-text); }
.warn { color: var(--warning); }
@media (max-width: 1250px) {
  .th { display: none; }
  .tr { grid-template-columns: minmax(0, 1fr) minmax(140px, .6fr); gap: 16px; }
  .wk { grid-column: 1 / -1; }
  .tr > div:nth-child(2)::before { content: "原到期时间"; display: block; color: var(--muted); margin-bottom: 6px; }
  .tr > div:nth-child(3)::before { content: "最终清理时间"; display: block; color: var(--muted); margin-bottom: 6px; }
  .acts { grid-column: 1 / -1; justify-content: flex-start; }
}
@media (max-width: 700px) {
  .search, .sel { width: 100%; min-width: 0; }.search input { min-width: 0; }
  .tools { width: 100%; }.tabs { gap: 18px; }.tr { grid-template-columns: minmax(0, 1fr); }
  .foot { padding: 14px; }.foot span { align-items: flex-start; }
}
</style>
