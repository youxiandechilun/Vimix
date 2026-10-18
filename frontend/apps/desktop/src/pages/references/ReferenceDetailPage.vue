<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import { useRoute, useRouter } from "vue-router";
import UserAvatar from "@/components/common/UserAvatar.vue";
import VIcon from "@/components/common/VIcon.vue";
import AnalyzeConfirmDialog from "@/components/creators/AnalyzeConfirmDialog.vue";
import CommentThread from "@/components/creators/CommentThread.vue";
import { referenceApi } from "@/api/modules";
import { errorMessage } from "@/api/http";
import { useLibrary } from "@/stores/library";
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
const toast = useToast();
const id = computed(() => Number(route.params.videoId));
const video = ref<ReferenceVideo | null>(null);
const comments = ref<CommentList | null>(null);
const filter = ref<"all" | "creator" | "hot">("all");
const keyword = ref("");
const analyses = ref<AnalysisRow[]>([]);
const busy = ref(false);
const expanded = ref(false);
const analyzeOpen = ref(false);

async function loadComments(): Promise<void> {
  comments.value = await referenceApi.comments(id.value, null, filter.value === "creator", filter.value === "hot" ? "likes" : "time");
}
onMounted(async () => {
  try {
    video.value = await referenceApi.get(id.value);
    analyses.value = (await referenceApi.analyses(id.value)).versions;
    await loadComments();
  } catch (e) {
    toast.error(errorMessage(e));
  }
});

async function fetchMore(): Promise<void> {
  busy.value = true;
  try {
    comments.value = await referenceApi.fetchComments(id.value, null);
    await loadComments();
  } catch (e) {
    toast.error(errorMessage(e));
  } finally {
    busy.value = false;
  }
}

async function fetchMedia(): Promise<void> {
  busy.value = true;
  try {
    video.value = await referenceApi.fetchMedia(id.value);
  } catch (e) {
    toast.error(errorMessage(e));
  } finally {
    busy.value = false;
  }
}

const shown = computed(() => (comments.value?.list ?? []).filter((c) => !keyword.value || c.content.includes(keyword.value)));
const coverageText = computed(() => {
  const c = comments.value?.coverage;
  if (!c || !c.fetchedAt) return "尚未获取评论";
  return `已取得 ${c.fetchedCount} 条顶层评论${c.reportedTotal !== null ? `（平台显示 ${c.reportedTotal} 条，含回复）` : ""}${c.hasMore ? "，还有更多" : ""}`;
});
</script>

<template>
  <div class="page">
    <div class="crumbs drag"><VIcon name="panel" class="muted" /><span>{{ video?.sourceAuthorName ?? "参考视频" }}</span><span class="faint">/</span><span class="ellipsis">{{ video?.title }}</span></div>
    <div v-if="!video" class="skeleton" style="height: 400px" />
    <div v-else class="cols">
      <section class="card main">
        <h1 class="h">视频详情与评论</h1>
        <div class="player">
          <video v-if="video.mediaUrl" :src="video.mediaUrl" controls :poster="video.coverUrl ?? undefined" />
          <div v-else class="poster"><img v-if="video.coverUrl" :src="video.coverUrl" alt="" />
            <div class="ov"><p>{{ video.mediaStatus === "FAILED" || video.mediaStatus === "UNAVAILABLE" ? "媒体暂不可用（可能为图集或下载受限），可打开原链接查看" : "媒体尚未获取" }}</p>
              <button type="button" class="btn" :disabled="busy" @click="fetchMedia">{{ busy ? "获取中…" : "获取视频（不扣积分）" }}</button></div></div>
        </div>
        <h2 class="title">{{ video.title }}</h2>
        <div class="author">
          <UserAvatar :src="library.creator(video.creatorId)?.avatarUrl" :name="video.sourceAuthorName ?? '?'" :size="56" />
          <div class="grow"><strong>{{ video.sourceAuthorName ?? "作者未知" }}</strong> <span v-if="video.creatorId" class="tag">博主</span><div class="muted small">{{ dateOnly(video.publishedAt) }} 发布</div></div>
          <span class="m"><VIcon name="heart" />{{ count(video.likeCount) }}</span><span class="m"><VIcon name="message" />{{ count(video.commentCount) }}</span>
          <span class="m"><VIcon name="sparkle" />{{ count(video.collectCount) }}</span><span class="m"><VIcon name="arrow-right" />{{ count(video.shareCount) }}</span>
        </div>
        <p class="desc" :class="{ clamp: !expanded }">{{ video.description || "（无发布文案）" }}</p>
        <button v-if="(video.description?.length ?? 0) > 80" type="button" class="link-btn right" @click="expanded = !expanded">{{ expanded ? "收起" : "展开" }}<VIcon :name="expanded ? 'chevron-up' : 'chevron-down'" :size="15" /></button>
        <div class="src"><span class="dy">抖</span><div class="grow">来源平台：抖音<br /><a :href="video.shareUrl" target="_blank" rel="noreferrer">{{ video.shareUrl.replace("https://", "") }} <VIcon name="link" :size="13" /></a></div>
          <div class="muted small">互动获取时间<br />{{ dateOnly(video.metricsFetchedAt) }}</div></div>
        <div class="acts">
          <button type="button" class="btn soft lg" @click="analyses.length ? router.push(`/references/${id}/analysis`) : (analyzeOpen = true)"><VIcon name="wand" />{{ analyses.length ? "查看分析报告" : "分析视频" }}</button>
          <button type="button" class="btn primary lg" @click="router.push({ path: '/workbench/new', query: { reference: String(id), ...(video.creatorId ? { creator: String(video.creatorId) } : {}) } })"><VIcon name="layers" />复刻这条视频</button>
        </div>
        <div v-if="analyses[0]" class="summary"><strong><VIcon name="text" :size="16" /> 视频内容摘要</strong><p>{{ analyses[0].summary }}</p></div>
      </section>
      <section class="card side">
        <div class="sh"><h2 class="h nowrap">已获取范围内的评论</h2><span class="muted small cov ellipsis" :title="coverageText">{{ coverageText }}</span></div>
        <div class="filters">
          <button type="button" class="chip" :class="{ active: filter === 'all' }" @click="filter = 'all'; loadComments()">全部（{{ comments?.total ?? 0 }}）</button>
          <button type="button" class="chip" :class="{ active: filter === 'creator' }" @click="filter = 'creator'; loadComments()">博主评论（{{ comments?.creatorComments.length ?? 0 }}）</button>
          <button type="button" class="chip" :class="{ active: filter === 'hot' }" @click="filter = 'hot'; loadComments()">当前范围高赞</button>
        </div>
        <label class="search"><VIcon name="search" /><input v-model="keyword" placeholder="搜索评论关键词" aria-label="搜索评论" /></label>
        <div class="list">
          <div v-if="!shown.length" class="empty">{{ comments?.coverage.fetchedAt ? "当前范围内没有匹配的评论" : "尚未获取评论" }}</div>
          <CommentThread v-for="c in shown" :key="c.id" :comment="c" :video-id="id" />
        </div>
        <button type="button" class="btn full" :disabled="busy || comments?.coverage.hasMore === false" @click="fetchMore">
          {{ busy ? "获取中…" : comments?.coverage.hasMore === false ? "已到当前可获取范围末尾" : comments?.coverage.fetchedAt ? "加载更多评论" : "获取评论（不扣积分）" }}</button>
      </section>
    </div>
    <AnalyzeConfirmDialog :open="analyzeOpen" :videos="video ? [video] : []" @close="analyzeOpen = false" @started="router.push(`/references/${id}/analysis`)" />
  </div>
</template>

<style scoped>
.crumbs { display: flex; align-items: center; gap: 10px; height: 100px; padding-top: 24px; font-size: 17px; font-weight: 600; max-width: 900px; }
.cols { display: grid; grid-template-columns: 1fr 600px; gap: 14px; align-items: start; }
.card { box-shadow: none; padding: 18px 20px; }
.h { font-size: 22px; margin: 0 0 14px; }
.player { border-radius: 12px; overflow: hidden; background: #111; aspect-ratio: 2 / 1; }
.player video { width: 100%; height: 100%; object-fit: contain; display: block; }
.poster { position: relative; width: 100%; height: 100%; }
.poster img { width: 100%; height: 100%; object-fit: cover; opacity: .55; }
.ov { position: absolute; inset: 0; display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 10px; color: #fff; text-align: center; padding: 20px; }
.title { font-size: 20px; margin: 14px 0; }
.author { display: flex; align-items: center; gap: 14px; }
.m { display: inline-flex; align-items: center; gap: 4px; color: var(--text-2); margin-left: 10px; }
.small { font-size: 13px; }
.desc { color: var(--text-2); line-height: 1.75; margin: 14px 0 0; white-space: pre-wrap; }
.clamp { display: -webkit-box; -webkit-line-clamp: 3; -webkit-box-orient: vertical; overflow: hidden; }
.right { float: right; }
.src { clear: both; display: flex; align-items: center; gap: 14px; padding: 14px; border-radius: 10px; background: var(--surface-soft); margin: 14px 0; font-size: 14px; }
.dy { width: 40px; height: 40px; border-radius: 9px; background: #111; color: #fff; display: grid; place-items: center; font-weight: 700; }
.acts { display: grid; grid-template-columns: 1fr 1fr; gap: 14px; }
.summary { margin-top: 14px; padding: 14px; border-radius: 10px; background: var(--surface-soft); }
.summary p { margin: 8px 0 0; color: var(--text-2); line-height: 1.7; font-size: 14px; }
.sh { display: flex; justify-content: space-between; align-items: baseline; }
.filters { display: grid; grid-template-columns: repeat(3, 1fr); gap: 10px; }
.filters .chip { height: 40px; justify-content: center; border: 0; background: #f2f5f3; font-size: 15px; }
.filters .chip.active { background: var(--primary-soft); }
.search { display: flex; align-items: center; gap: 8px; height: 44px; padding: 0 14px; border: 1px solid var(--border); border-radius: 10px; margin: 12px 0; color: var(--muted); }
.search input { flex: 1; border: 0; outline: none; font-size: 14px; }
.list { max-height: 560px; overflow: auto; }
.full { width: 100%; margin-top: 10px; }
.nowrap { white-space: nowrap; flex: none; }
.cov { min-width: 0; margin-left: 12px; }
</style>
