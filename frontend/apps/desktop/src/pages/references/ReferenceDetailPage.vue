<script setup lang="ts">
import ContentTransition from "@/components/common/ContentTransition.vue";
import { computed, onBeforeUnmount, onMounted, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import UserAvatar from "@/components/common/UserAvatar.vue";
import VIcon from "@/components/common/VIcon.vue";
import VideoPlayer from "@/components/common/VideoPlayer.vue";
import TextModelSelect from "@/components/common/TextModelSelect.vue";
import { useDirectAnalysis } from "@/components/creators/use-direct-analysis";
import CommentThread from "@/components/creators/CommentThread.vue";
import ReferenceRuleAction from "@/components/workbench/ReferenceRuleAction.vue";
import { referenceApi } from "@/api/modules";
import { errorMessage } from "@/api/http";
import { useLibrary } from "@/stores/library";
import { useSession } from "@/stores/session";
import { useToast } from "@/stores/toast";
import type { AnalysisRow, CommentList, ReferenceVideo } from "@/types/content";
import { count, dateOnly } from "@/utils/format";

/**
 * UI-12：视频详情与“已获取范围内”的评论。博主本人只按作者标识与作品作者一致判定；高赞仅指当前已获取范围。
 * 媒体不可用时保留来源与原因，不伪装为可播放。
 */
const route = useRoute();
const router = useRouter();
const library = useLibrary();
const session = useSession();
const toast = useToast();
const id = computed(() => Number(route.params.videoId));
const video = ref<ReferenceVideo | null>(null);
const comments = ref<CommentList | null>(null);
const filter = ref<"all" | "creator" | "hot">("all");
const loadedFilter = ref<typeof filter.value>("all");
const keyword = ref("");
const analyses = ref<AnalysisRow[]>([]);
const busy = ref(false);
const mediaBusy = ref(false);
const mediaError = ref<string | null>(null);
const playbackUrl = ref<string | null>(null);
const downloading = ref(false);
const mediaAbort = new AbortController();
let playbackRetries = 0;
const commentError = ref<string | null>(null);
const visibleLimit = ref(50);
const commentViewport = ref<HTMLElement | null>(null);
const commentLoading = ref(true);
let commentRequest = 0;
let avatarTimer: ReturnType<typeof setTimeout> | null = null;
let disposed = false;
onBeforeUnmount(() => {
  disposed = true;
  mediaAbort.abort();
  if (avatarTimer) clearTimeout(avatarTimer);
});
const expanded = ref(false);
const analysisModelId = ref<number | null>(null);
const { busy: analysisBusy, message: analysisMessage, lockedModelId: analysisLockedModelId, start: submitAnalysis } =
  useDirectAnalysis(computed(() => video.value ? [video.value] : []), analysisModelId, computed(() => session.profile?.id ?? null));
const backTarget = computed(() => video.value?.creatorId
  ? { path: `/creators/${video.value.creatorId}`, query: { tab: "videos" } }
  : { path: "/references", query: { creator: "0" } });
const backLabel = computed(() => video.value?.creatorId ? "返回博主作品" : "返回参考视频");

async function analyze(): Promise<void> {
  if (analyses.value.length) { await router.push(`/references/${id.value}/analysis`); return; }
  const submittedFrom = route.fullPath;
  const result = await submitAnalysis();
  if (!result?.complete || !result.isCurrent()) return;
  toast.success("已提交视频分析");
  if (!disposed && route.fullPath === submittedFrom) await router.push("/tasks");
}

async function loadComments(): Promise<void> {
  const request = ++commentRequest;
  const mode = filter.value;
  try {
    const pages = await Promise.all(Array.from({ length: Math.ceil(visibleLimit.value / 50) }, (_, index) =>
      referenceApi.comments(id.value, null, mode === "creator", mode === "hot" ? "likes" : "time", index + 1)));
    if (disposed || mode !== filter.value || request !== commentRequest) return;
    comments.value = { ...pages[0]!, list: pages.flatMap(p => p.list) };
    loadedFilter.value = mode;
  } catch (error) {
    if (!disposed && request === commentRequest) throw error;
  } finally {
    if (!disposed && request === commentRequest) commentLoading.value = false;
  }
}
async function changeFilter(mode: typeof filter.value): Promise<void> {
  if (filter.value === mode) return;
  filter.value = mode;
  visibleLimit.value = 50;
  commentLoading.value = true;
  commentError.value = null;
  if (commentViewport.value) commentViewport.value.scrollTop = 0;
  try { await loadComments(); }
  catch (error) { if (!disposed && filter.value === mode) commentError.value = errorMessage(error); }
}
watch(keyword, () => { if (commentViewport.value) commentViewport.value.scrollTop = 0; });
onMounted(() => {
  // 预览、报告和评论独立加载，播放器不等待评论与完整文件下载。
  void referenceApi.get(id.value).then(row => {
    if (disposed) return;
    video.value = row;
    playbackUrl.value = row.mediaUrl;
    if (!row.mediaUrl) void fetchMedia();
  }).catch(e => { if (!disposed) toast.error(errorMessage(e)); });
  void referenceApi.analyses(id.value).then(result => { if (!disposed) analyses.value = result.versions; })
    .catch(e => { if (!disposed) toast.error(errorMessage(e)); });
  void loadComments().then(() => { if (!disposed) void fetchMore(true); })
    .catch(e => { if (!disposed) commentError.value = errorMessage(e); });
});

function pollAvatars(attempt = 0): void {
  if (avatarTimer) clearTimeout(avatarTimer);
  if (disposed || attempt >= 12 || !comments.value?.list.some(c => !c.avatarUrl)) return;
  avatarTimer = setTimeout(async () => { try { await loadComments(); } catch { /* 保留已显示的评论。 */ } finally { pollAvatars(attempt + 1); } }, 2000);
}

async function fetchMore(refresh = false): Promise<void> {
  busy.value = true;
  commentError.value = null;
  try {
    const hasCachedMore = (comments.value?.total ?? 0) > (comments.value?.list.length ?? 0);
    if (refresh || !hasCachedMore) await referenceApi.fetchComments(id.value, null, refresh);
    if (!refresh) visibleLimit.value += 50;
    await loadComments();
    pollAvatars();
  } catch (e) {
    commentError.value = errorMessage(e);
  } finally {
    busy.value = false;
  }
}

async function fetchMedia(refresh = false): Promise<void> {
  if (disposed || mediaBusy.value) return;
  mediaBusy.value = true;
  mediaError.value = null;
  try {
    const playback = await referenceApi.playback(id.value, refresh, mediaAbort.signal);
    if (!disposed) playbackUrl.value = playback.url;
  } catch (e) {
    if (!disposed) mediaError.value = errorMessage(e);
  } finally {
    mediaBusy.value = false;
  }
}

function playbackFailed(): void {
  if (disposed || mediaBusy.value) return;
  playbackUrl.value = null;
  if (playbackRetries++ === 0) void fetchMedia(true);
  else mediaError.value = "视频暂未加载成功，可重试或打开原视频查看";
}

async function downloadVideo(): Promise<void> {
  if (!video.value || downloading.value) return;
  downloading.value = true;
  let objectUrl: string | null = null;
  try {
    const row = video.value.mediaUrl ? video.value : await referenceApi.fetchMedia(id.value);
    if (disposed) return;
    if (!row.mediaUrl) throw new Error("视频暂时无法下载，请稍后重试");
    video.value = row;
    const filename = row.title.replace(/[\\/:*?"<>|]/g, "_").slice(0, 110) + ".mp4";
    if (window.vimixDesktop) {
      const result = await window.vimixDesktop.download(row.mediaUrl, filename, session.settings?.downloadDir);
      if (!result.ok) throw new Error(result.message || "下载失败，请重试");
      if (!disposed) toast.success(`已下载到 ${result.path}`);
    } else {
      const response = await fetch(row.mediaUrl, { signal: mediaAbort.signal });
      if (!response.ok) throw new Error("视频下载失败，请重试");
      const blob = await response.blob();
      if (disposed) return;
      objectUrl = URL.createObjectURL(blob);
      const anchor = document.createElement("a");
      anchor.href = objectUrl;
      anchor.download = filename;
      anchor.click();
      const url = objectUrl;
      setTimeout(() => URL.revokeObjectURL(url), 1000);
      objectUrl = null;
    }
  } catch (error) {
    if (!disposed) toast.error(errorMessage(error));
  } finally {
    if (objectUrl) URL.revokeObjectURL(objectUrl);
    downloading.value = false;
  }
}

const shown = computed(() => loadedFilter.value === filter.value
  ? (comments.value?.list ?? []).filter((c) => !keyword.value || c.content.includes(keyword.value)) : []);
const coverageText = computed(() => {
  const c = comments.value?.coverage;
  if (!c || !c.fetchedAt) return "尚未获取评论";
  return `已取得 ${c.fetchedCount} 条顶层评论${c.reportedTotal !== null ? `（平台显示 ${c.reportedTotal} 条，含回复）` : ""}${c.hasMore ? "，还有更多" : ""}`;
});
const coverageSummary = computed(() => comments.value?.coverage.fetchedAt
  ? `已获取 ${comments.value.coverage.fetchedCount} 条主评论`
  : busy.value || commentLoading.value ? "正在获取评论…" : "尚未获取评论");
</script>

<template>
  <div class="detail-page">
    <header class="detail-header drag">
      <RouterLink :to="backTarget" class="btn back-link no-drag"><VIcon name="arrow-left" />{{ backLabel }}</RouterLink>
      <nav class="crumbs" aria-label="页面位置"><span class="creator-name ellipsis">{{ video?.sourceAuthorName ?? "参考视频" }}</span><span class="faint">/</span><span>视频详情</span></nav>
      <a v-if="video" :href="video.shareUrl" target="_blank" rel="noreferrer" class="original-link no-drag"><span class="dy">抖</span>查看原视频<VIcon name="link" :size="14" /></a>
    </header>
    <div v-if="!video" class="skeleton detail-loading" aria-label="正在加载视频详情" />
    <div v-else class="cols content-reveal">
      <section class="card video-panel" aria-label="视频预览与资料">
        <div class="video-scroll">
          <div class="player-stage">
            <VideoPlayer :src="playbackUrl" :poster="video.coverUrl" :label="video.title" :duration-ms="video.durationMs"
                         :loading="mediaBusy" :error="mediaError" downloadable :downloading="downloading" fit-container
                         @error="playbackFailed" @retry="fetchMedia(true)" @download="downloadVideo" />
          </div>
          <div class="video-info">
            <h1 class="title" :class="{ clamp: !expanded }" :title="video.title">{{ video.title }}</h1>
            <ReferenceRuleAction :video-id="video.id" :analysis-id="analyses[0]?.id" />
            <div class="author">
              <UserAvatar :src="library.creator(video.creatorId)?.avatarUrl" :name="video.sourceAuthorName ?? '?'" :size="32" />
              <div class="author-text grow"><strong class="ellipsis">{{ video.sourceAuthorName ?? "作者未知" }}</strong><span class="muted">{{ dateOnly(video.publishedAt) }} 发布</span></div>
              <button type="button" class="details-toggle" :aria-expanded="expanded" aria-controls="video-extra" @click="expanded = !expanded">{{ expanded ? "收起详情" : "作品详情" }}<VIcon :name="expanded ? 'chevron-up' : 'chevron-down'" :size="14" /></button>
            </div>
            <div class="metrics" aria-label="视频互动数据">
              <span class="m" :title="`点赞 ${count(video.likeCount)}`"><VIcon name="heart" :size="15" />{{ count(video.likeCount) }}</span>
              <span class="m" :title="`评论 ${count(video.commentCount)}`"><VIcon name="message" :size="15" />{{ count(video.commentCount) }}</span>
              <span class="m" :title="`收藏 ${count(video.collectCount)}`"><VIcon name="sparkle" :size="15" />{{ count(video.collectCount) }}</span>
              <span class="m" :title="`分享 ${count(video.shareCount)}`"><VIcon name="arrow-right" :size="15" />{{ count(video.shareCount) }}</span>
            </div>
            <div v-if="expanded" id="video-extra" class="video-extra">
              <template v-if="video.description && video.description !== video.title"><h2>发布文案</h2><p class="desc">{{ video.description }}</p></template>
              <div v-if="analyses[0]?.summary" class="summary"><h2>视频内容摘要</h2><p>{{ analyses[0].summary }}</p></div>
              <a :href="video.shareUrl" target="_blank" rel="noreferrer" class="source-url"><VIcon name="link" :size="14" /><span>{{ video.shareUrl }}</span></a>
              <span class="muted updated">互动数据更新于 {{ dateOnly(video.metricsFetchedAt) }}</span>
            </div>
          </div>
        </div>
        <div v-if="!analyses.length" class="analysis-settings">
          <TextModelSelect v-model="analysisModelId" :active="true" requires-images :disabled="analysisBusy" :locked-value="analysisLockedModelId" />
          <p v-if="analysisMessage" class="analysis-message" role="status">{{ analysisMessage }} <RouterLink to="/tasks">查看任务列表</RouterLink></p>
        </div>
        <footer class="acts">
          <button type="button" class="btn soft" :disabled="!analyses.length && (analysisBusy || (analysisModelId === null && analysisLockedModelId === undefined))" @click="analyze"><VIcon name="wand" :size="17" />{{ analyses.length ? "查看分析报告" : analysisBusy ? "提交中…" : "分析视频" }}</button>
          <button type="button" class="btn primary" @click="router.push({ path: '/workbench/new', query: { reference: String(id), ...(video.creatorId ? { creator: String(video.creatorId) } : {}) } })"><VIcon name="layers" :size="17" />复刻这条视频</button>
        </footer>
      </section>
      <section class="card comments-panel" aria-label="视频评论">
        <div class="comments-top">
          <div class="sh"><h2>评论</h2><button type="button" class="refresh-comments" :disabled="busy" aria-label="更新评论" @click="fetchMore(true)"><VIcon name="refresh" :size="14" :class="{ spinning: busy }" />{{ busy ? "更新中" : "更新" }}</button></div>
          <p class="coverage muted">{{ coverageSummary }}<span class="coverage-info" :title="coverageText" :aria-label="coverageText" tabindex="0"><VIcon name="info" :size="13" /></span></p>
          <div class="filters" role="group" aria-label="评论筛选">
            <button type="button" :class="{ active: filter === 'all' }" :aria-pressed="filter === 'all'" @click="changeFilter('all')">全部<span>{{ comments?.coverage.fetchedCount ?? 0 }}</span></button>
            <button type="button" :class="{ active: filter === 'creator' }" :aria-pressed="filter === 'creator'" @click="changeFilter('creator')">博主评论<span>{{ comments?.creatorTotal ?? 0 }}</span></button>
            <button type="button" :class="{ active: filter === 'hot' }" :aria-pressed="filter === 'hot'" title="按当前已获取评论的点赞数排序" @click="changeFilter('hot')">当前高赞</button>
          </div>
          <label class="search"><VIcon name="search" :size="16" /><input v-model="keyword" placeholder="搜索评论" aria-label="搜索评论" /></label>
        </div>
        <div ref="commentViewport" class="list" :aria-busy="commentLoading">
          <ContentTransition :view-key="filter" :pending="commentLoading">
            <div v-if="commentLoading" class="empty" role="status">正在加载评论…</div>
          <div v-else-if="!shown.length" class="empty"><VIcon name="message" :size="28" />{{ busy ? '正在自动获取评论…' : commentError ? "评论暂未加载成功，请重试" : comments?.coverage.fetchedAt ? "当前范围内没有匹配的评论" : "暂未取得评论" }}</div>
          <template v-else><CommentThread v-for="c in shown" :key="c.id" :comment="c" :video-id="id" /></template>
          </ContentTransition>
        </div>
        <footer class="comments-footer">
          <p v-if="commentError" class="fetch-error" role="status">{{ commentError }} <RouterLink to="/source-accounts">管理抖音账号</RouterLink></p>
          <button type="button" class="btn full" :disabled="busy || commentLoading || (!commentError && comments?.coverage.hasMore === false && comments.total <= comments.list.length)" @click="fetchMore(Boolean(commentError))">
            {{ busy ? "获取中…" : commentError ? '重试获取评论' : comments?.coverage.hasMore === false && comments.total <= comments.list.length ? "已显示当前可获取的评论" : "加载更多评论" }}</button>
        </footer>
      </section>
    </div>
  </div>
</template>

<style scoped>
.detail-page { height: 100%; min-height: 0; display: flex; flex-direction: column; overflow: hidden; padding: 0 20px 20px; }
.detail-header { flex: none; display: flex; align-items: center; gap: 16px; min-height: 82px; padding: 30px 0 14px; }
.back-link { flex: none; color: var(--primary-text); font-weight: 600; text-decoration: none; }
.crumbs { display: flex; flex: 1; align-items: center; gap: 8px; min-width: 0; font-size: 13px; color: var(--muted); white-space: nowrap; }
.creator-name { flex: none; max-width: 180px; }
.original-link { display: inline-flex; align-items: center; gap: 7px; flex: none; color: var(--text-2); font-size: 12px; }
.original-link:hover { color: var(--primary-text); }
.dy { width: 21px; height: 21px; border-radius: 6px; background: #171717; color: #fff; display: grid; place-items: center; font-size: 12px; font-weight: 700; }
.detail-loading { flex: 1; min-height: 0; }
.cols { flex: 1; min-height: 0; display: grid; grid-template-columns: minmax(0, 1fr) clamp(320px, 28vw, 400px); gap: 18px; }
.card { min-width: 0; min-height: 0; box-shadow: none; overflow: hidden; }
.video-panel, .comments-panel { display: flex; flex-direction: column; }
.analysis-settings { flex: none; padding: 0 18px; }
.analysis-settings :deep(.text-model-select) { margin: 10px 0 0; }
.analysis-settings :deep(label) { font-size: 13px; }
.analysis-settings :deep(select) { height: 36px; }
.analysis-message { margin: 8px 0; font-size: 13px; line-height: 1.6; overflow-wrap: anywhere; color: var(--danger); }
.analysis-message a { margin-left: 8px; color: var(--info); }
.video-scroll { flex: 1; min-height: 0; display: flex; flex-direction: column; overflow-y: auto; overscroll-behavior: contain; }
.player-stage { flex: 1; min-height: 240px; display: flex; align-items: center; justify-content: center; padding: 16px; background: var(--surface-muted); }
.video-info { flex: none; padding: 16px 18px 12px; }
.title { font-size: 17px; line-height: 1.6; font-weight: 650; margin: 0 0 10px; overflow-wrap: anywhere; }
.clamp { display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; }
.author { display: flex; align-items: center; gap: 9px; }
.author-text { display: flex; flex-direction: column; gap: 3px; font-size: 13px; }
.author-text > .muted { font-size: 11px; }
.details-toggle { display: inline-flex; align-items: center; gap: 3px; flex: none; border: 0; background: none; padding: 6px 0 6px 8px; font-size: 12px; color: var(--muted); }
.details-toggle:hover { color: var(--primary-text); }
.metrics { display: flex; align-items: center; flex-wrap: wrap; gap: 12px 24px; margin-top: 12px; font-size: 13px; }
.m { display: inline-flex; align-items: center; gap: 5px; color: var(--muted); font-variant-numeric: tabular-nums; }
.video-extra { margin-top: 14px; padding-top: 14px; border-top: 1px solid var(--border); }
.video-extra h2 { margin: 0 0 7px; font-size: 12px; color: var(--muted); font-weight: 500; }
.video-extra p { margin: 0 0 14px; color: var(--text-2); line-height: 1.75; white-space: pre-wrap; overflow-wrap: anywhere; font-size: 13px; }
.source-url { display: flex; align-items: center; gap: 6px; font-size: 12px; }
.source-url span { overflow-wrap: anywhere; min-width: 0; }
.updated { display: block; font-size: 11px; margin-top: 8px; }
.acts { display: grid; grid-template-columns: 1fr 1fr; flex: none; gap: 10px; padding: 12px 18px; border-top: 1px solid var(--border); background: var(--surface); }
.acts .btn { height: 40px; font-size: 14px; }
.comments-top { flex: none; padding: 16px 16px 12px; border-bottom: 1px solid var(--border); }
.sh { display: flex; justify-content: space-between; align-items: center; gap: 10px; }
.sh h2 { font-size: 17px; margin: 0; }
.refresh-comments { display: inline-flex; align-items: center; gap: 5px; padding: 4px 0 4px 6px; border: 0; background: none; color: var(--primary-text); font-size: 12px; }
.refresh-comments:disabled { color: var(--muted); cursor: wait; }
.spinning { animation: spin 1s linear infinite; }
.coverage { display: flex; align-items: center; gap: 6px; margin: 8px 0 14px; font-size: 12px; line-height: 1.5; }
.coverage-info { display: inline-flex; cursor: help; }
.filters { display: grid; grid-template-columns: 1fr 1.3fr 1.1fr; gap: 4px; padding: 3px; background: var(--surface-muted); border-radius: 8px; }
.filters button { display: flex; align-items: center; justify-content: center; gap: 5px; min-width: 0; height: 32px; padding: 0 5px; border: 0; border-radius: 6px; background: none; color: var(--muted); white-space: nowrap; font-size: 12px; }
.filters button span { font-size: 10px; font-variant-numeric: tabular-nums; opacity: .8; }
.filters button.active { background: var(--surface); color: var(--primary-text); font-weight: 600; box-shadow: 0 1px 3px #1717170d; }
.search { display: flex; align-items: center; gap: 8px; height: 36px; padding: 0 10px; border: 1px solid var(--border); border-radius: 8px; margin-top: 10px; color: var(--muted); }
.search:focus-within { border-color: var(--accent); }
.search input { flex: 1; min-width: 0; border: 0; outline: none; background: none; font-size: 12px; }
.list { flex: 1; min-height: 0; overflow-y: auto; overscroll-behavior: contain; scrollbar-gutter: stable; padding: 0 16px; }
.comments-footer { flex: none; padding: 10px 16px 12px; border-top: 1px solid var(--border); }
.fetch-error { margin: 0 0 8px; font-size: 12px; line-height: 1.6; color: var(--warning); overflow-wrap: anywhere; }
.full { width: 100%; height: 32px; font-size: 12px; }
@media (max-width: 1100px) { .detail-page { padding-inline: 14px; } .cols { gap: 12px; grid-template-columns: minmax(0, 1fr) 320px; } .creator-name { max-width: 130px; } .detail-header { gap: 10px; } }
@media (max-width: 900px) {
  .detail-page { overflow-y: auto; }
  .cols { flex: none; grid-template-columns: minmax(0, 1fr); }
  .video-panel { height: 640px; }
  .comments-panel { height: 540px; }
  .crumbs { display: none; }
  .original-link { margin-left: auto; }
}
</style>
