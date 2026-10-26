<script setup lang="ts">
import { computed, nextTick, onActivated, onBeforeUnmount, onMounted, ref, watch } from "vue";
import { onBeforeRouteLeave, useRoute, useRouter } from "vue-router";
import UserAvatar from "@/components/common/UserAvatar.vue";
import VIcon from "@/components/common/VIcon.vue";
import VideoCollection from "@/components/creators/VideoCollection.vue";
import CollectionLayoutSwitch from "@/components/common/CollectionLayoutSwitch.vue";
import CollectionPagination from "@/components/common/CollectionPagination.vue";
import TextModelSelect from "@/components/common/TextModelSelect.vue";
import { useDirectAnalysis } from "@/components/creators/use-direct-analysis";
import { creatorApi, referenceApi } from "@/api/modules";
import { errorMessage, newKey } from "@/api/http";
import { useShortfall } from "@/composables/useShortfall";
import { useLibrary } from "@/stores/library";
import { useToast } from "@/stores/toast";
import { useSession } from "@/stores/session";
import { useSyncPolling } from "@/composables/useSyncPolling";
import { useReturnRefresh } from "@/composables/useReturnRefresh";
import { useCollectionLayout } from "@/composables/useCollectionLayout";
import { useVideoPageSize } from "@/composables/useVideoPageSize";
import { useTitleSearch } from "@/composables/use-title-search";
import type { AnalysisRow, CreatorDetail, ReferenceVideo, RuleView } from "@/types/content";
import { count, dateOnly, dateTime } from "@/utils/format";

/** UI-10：基本资料、作品与评论、视频分析、创作规则四区，复用已有数据；浏览与整理不自动分析或扣积分。 */
const route = useRoute();
const router = useRouter();
const library = useLibrary();
const toast = useToast();
const session = useSession();
const handleShortfall = useShortfall();
// 每位博主按路由路径独立缓存，离开后不跟随其他页面的 params 改变。
const id = ref(Number(route.params.creatorId));
const detail = ref<CreatorDetail | null>(null);
type CreatorTab = "basic" | "videos" | "analysis" | "rules";
const initialTab = String(route.query.tab ?? "basic");
const tab = ref<CreatorTab>(["basic", "videos", "analysis", "rules"].includes(initialTab) ? initialTab as CreatorTab : "basic");
const pageElement = ref<HTMLElement | null>(null);
const worksViewport = ref<HTMLElement | null>(null);
const layout = useCollectionLayout("vimix.videos.layout");
let savedScroll = 0;
let savedWorksScroll = 0;
onBeforeRouteLeave(() => {
  savedScroll = pageElement.value?.scrollTop ?? 0;
  if (tab.value === "videos" && worksViewport.value) savedWorksScroll = worksViewport.value.scrollTop;
});
onActivated(async () => {
  const requested = route.query.tab;
  if (requested === "basic" || requested === "videos" || requested === "analysis" || requested === "rules") tab.value = requested;
  await nextTick();
  if (pageElement.value) pageElement.value.scrollTop = savedScroll;
  if (tab.value === "videos" && worksViewport.value) worksViewport.value.scrollTop = savedWorksScroll;
});
watch(tab, async (current, previous) => {
  if (previous === "videos" && worksViewport.value) savedWorksScroll = worksViewport.value.scrollTop;
  if (current === "videos") {
    await nextTick();
    if (worksViewport.value) worksViewport.value.scrollTop = savedWorksScroll;
  }
});
const updating = ref(false);
const videos = ref<ReferenceVideo[]>([]);
const contentKey = ref("initial");
const worksPage = ref(1);
const worksTotal = ref(0);
const worksLoading = ref(false);
const worksPageSize = useVideoPageSize();
const { draft: worksKeyword, keyword: appliedWorksKeyword, search: searchWorks, reset: resetWorksSearch } = useTitleSearch(worksPage, refreshWorks);
let loadSequence = 0;
const analyses = ref<AnalysisRow[]>([]);
const rules = ref<RuleView[]>([]);
const series = ref("");
const status = ref("");
const selected = ref<Set<number>>(new Set());
const analysisModelId = ref<number | null>(null);
const editingTags = ref(false);
const tagText = ref("");
const distillSeries = ref("默认系列");
const distillModelId = ref<number | null>(null);
const distilling = ref(false);
const distillPick = ref<Set<number>>(new Set());

async function load(): Promise<void> {
  const request = ++loadSequence;
  const query = { creatorId: id.value, seriesName: series.value, analysisStatus: status.value, titleKeyword: appliedWorksKeyword.value, page: worksPage.value, pageSize: worksPageSize.value };
  worksLoading.value = true;
  try {
    const [d, v, a, r] = await Promise.all([creatorApi.get(id.value), referenceApi.list(query),
      creatorApi.analyses(id.value), creatorApi.rules(id.value)]);
    if (request !== loadSequence) return;
    detail.value = d;
    worksTotal.value = v.total;
    const lastPage = Math.max(1, Math.ceil(v.total / worksPageSize.value));
    if (worksPage.value > lastPage) { worksPage.value = lastPage; return; }
    videos.value = v.list;
    contentKey.value = JSON.stringify(query);
    analyses.value = a;
    rules.value = r;
    if (!editingTags.value) tagText.value = d.creator.tags.join(" ");
  } finally { if (request === loadSequence) worksLoading.value = false; }
}
onBeforeUnmount(() => { loadSequence++; });
function refreshWorks(): void {
  selected.value = new Set();
  savedWorksScroll = 0;
  if (worksViewport.value) worksViewport.value.scrollTop = 0;
  void load().catch((e) => toast.error(errorMessage(e)));
}
async function analysisDeleted(videoId: number): Promise<void> {
  selected.value = new Set([...selected.value].filter(id => id !== videoId));
  distillPick.value = new Set();
  try { await Promise.all([load(), library.refresh()]); }
  catch (cause) { toast.error(`报告已删除，刷新列表失败：${errorMessage(cause)}`); }
}
useSyncPolling(() => detail.value?.creator.syncStatus === "SYNCING", async () => { await load(); await library.refresh(); });
useReturnRefresh(load);
onMounted(() => void load().catch((e) => toast.error(errorMessage(e))));
watch([series, status, worksPageSize], () => {
  selected.value = new Set();
  savedWorksScroll = 0;
  if (worksViewport.value) worksViewport.value.scrollTop = 0;
  if (worksPage.value !== 1) worksPage.value = 1;
  else void load().catch((e) => toast.error(errorMessage(e)));
});
watch(worksPage, () => {
  selected.value = new Set();
  savedWorksScroll = 0;
  if (worksViewport.value) worksViewport.value.scrollTop = 0;
  void load().catch((e) => toast.error(errorMessage(e)));
});
watch(layout, () => {
  savedWorksScroll = 0;
  if (worksViewport.value) worksViewport.value.scrollTop = 0;
});

const selectedVideos = computed(() => videos.value.filter((v) => selected.value.has(v.id)));
const { busy: analysisBusy, message: analysisMessage, lockedModelId: analysisLockedModelId, start: submitAnalysis } =
  useDirectAnalysis(selectedVideos, analysisModelId, computed(() => session.profile?.id ?? null));
const latestJob = computed(() => detail.value?.syncJobs[0]);
const coverage = computed(() => {
  const job = latestJob.value;
  if (!job) return "尚未同步";
  if (job.status === "RUNNING") return `正在获取作品，本次新增 ${job.newCount} 条`;
  return ({ NO_MORE: "已获取当前可见作品", COMPLETED_RANGE: job.hasMore ? "还有更多作品，可继续获取" : "本次获取结束", GUEST_LIMITED: "部分作品（访客身份受限）",
    UPSTREAM_LIMITED: "上游暂未提供其余作品", LOGIN_REQUIRED: "需到抖音账号管理重新登录", VERIFICATION_REQUIRED: "需到抖音账号管理完成验证", RATE_LIMITED: "请求受限，已保留获取进度", ACCOUNT_PAUSED: "采集账号已暂停，已保留进度",
    CURSOR_STALLED: "上游分页暂未继续", FAILED: "获取中断，可重试", INTERRUPTED: "上次获取中断，可继续" } as Record<string, string>)[job.stopReason ?? ""] ?? ({ DONE: "已更新", PARTIAL: "部分作品", FAILED: "获取失败" } as Record<string, string>)[job.status] ?? "待更新";
});

function toggle(set: Set<number>, vid: number): Set<number> {
  const next = new Set(set);
  if (next.has(vid)) next.delete(vid);
  else next.add(vid);
  return next;
}

function toggleAllVideos(): void {
  selected.value = selected.value.size === videos.value.length ? new Set() : new Set(videos.value.map(video => video.id));
}

async function saveTags(): Promise<void> {
  try {
    detail.value = await creatorApi.updateTags(id.value, tagText.value.split(/[,，\s]+/).filter(Boolean), detail.value?.creator.category ?? null);
    editingTags.value = false;
    await library.refresh();
  } catch (e) {
    toast.error(errorMessage(e));
  }
}

async function sync(): Promise<void> {
  updating.value = true;
  try {
    await creatorApi.sync(id.value);
    toast.success("正在获取作品目录，会自动获取后续分页");
    await load();
  } catch (e) {
    toast.error(errorMessage(e));
  } finally {
    updating.value = false;
  }
}

async function remove(): Promise<void> {
  if (!window.confirm("移出博主库会释放容量；已收录的参考视频与已保存作品保留来源快照，不会被删除。确定移出？")) return;
  await creatorApi.remove(id.value);
  await library.refresh();
  void router.replace("/creators");
}

async function distill(): Promise<void> {
  if (distillModelId.value === null || distilling.value) return;
  const submittedFrom = route.fullPath;
  distilling.value = true;
  try {
    await creatorApi.distill(id.value, distillSeries.value, [...distillPick.value], newKey(), undefined, distillModelId.value);
    distillPick.value = new Set();
    toast.success("规则提炼任务已提交，可在任务列表查看进度");
    if (route.fullPath === submittedFrom) await router.push("/tasks");
  } catch (e) {
    if (!handleShortfall(e, route.fullPath)) toast.error(errorMessage(e));
  } finally { distilling.value = false; }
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
  <div ref="pageElement" class="page creator-page">
    <div v-if="!detail" class="skeleton" style="height: 180px; margin-top: 60px" />
    <template v-else>
      <section class="profile card content-reveal">
        <UserAvatar :src="detail.creator.avatarUrl" :name="detail.creator.nickname" :size="52" square />
        <div class="grow info">
          <h1 :title="detail.creator.nickname">{{ detail.creator.nickname }}</h1>
          <div class="compact-meta">
            <span>粉丝 {{ count(detail.creator.followerCount) }}</span><span>主页作品 {{ count(detail.creator.videoCount) }}</span>
            <a :href="detail.creator.homeUrl" target="_blank" rel="noreferrer">抖音主页<VIcon name="link" :size="12" /></a>
            <button v-if="!editingTags" type="button" class="link-btn" @click="editingTags = true"><VIcon name="tag" :size="13" />编辑标签</button>
          </div>
          <div v-if="editingTags" class="row tag-editor">
            <input v-model="tagText" class="input sm" placeholder="用空格分隔标签" aria-label="标签" />
            <button type="button" class="btn sm primary" @click="saveTags">保存</button><button type="button" class="btn sm" @click="editingTags = false">取消</button>
          </div>
        </div>
        <div class="profile-actions">
        <button type="button" class="btn" :disabled="updating || detail.creator.syncStatus === 'SYNCING'" @click="sync"><VIcon name="refresh" />{{ updating || detail.creator.syncStatus === 'SYNCING' ? '获取中…' : latestJob?.hasMore ? '继续获取' : '更新资料' }}</button>
        <button type="button" class="btn primary lg create" @click="router.push({ path: '/workbench/new', query: { creator: String(id) } })"><VIcon name="play-fill" :size="16" />以此博主创作</button>
        </div>
      </section>
      <div class="update-note muted" :title="latestJob?.errorMessage || undefined"><VIcon name="clock" :size="14" /><span>已收录 {{ detail.creator.referenceCount }} 条<template v-if="detail.creator.videoCount !== null"> / 主页 {{ detail.creator.videoCount }} 条</template></span><span>· {{ coverage }}</span><span v-if="detail.creator.syncStatus !== 'SYNCING'">· 最近更新 {{ dateTime(detail.creator.syncedAt) }}</span></div>
      <div class="tab-row content-reveal">
      <div class="tabs" role="tablist">
        <button v-for="t in ([['basic', '基本资料'], ['videos', '作品与评论'], ['analysis', '视频分析'], ['rules', '创作规则']] as const)" :key="t[0]" type="button" role="tab"
                :id="`creator-tab-${id}-${t[0]}`" :aria-controls="`creator-panel-${id}-${t[0]}`"
                :aria-selected="tab === t[0]" :class="{ on: tab === t[0] }" @click="tab = t[0]">{{ t[1] }}</button>
      </div>
      <div class="layout-tools" :class="{ hidden: tab !== 'videos' }" :aria-hidden="tab !== 'videos'" :inert="tab !== 'videos'">
        <CollectionLayoutSwitch v-model="layout" label="视频排列方式" />
      </div>
      </div>
      <div class="panel-stack content-reveal">
      <section class="card body tab-panel videos-body" role="tabpanel" :id="`creator-panel-${id}-videos`"
               :aria-labelledby="`creator-tab-${id}-videos`" :aria-hidden="tab !== 'videos'" :inert="tab !== 'videos'">
        <div class="works-controls">
        <form class="works-search" role="search" aria-label="搜索博主作品标题" @submit.prevent="searchWorks">
          <label class="works-title-search"><VIcon name="search" :size="16" /><input v-model="worksKeyword" type="search" placeholder="按作品标题搜索" aria-label="作品标题" maxlength="300" /></label>
          <button type="submit" class="btn primary">查询</button>
          <button type="button" class="btn" @click="resetWorksSearch">重置</button>
        </form>
        <div class="bar">
          <span class="muted">系列</span>
          <select v-model="series" class="input sel" aria-label="系列"><option value="">全部系列</option><option v-for="s in detail.series" :key="s" :value="s">{{ s }}</option></select>
          <span class="muted">分析状态</span>
          <select v-model="status" class="input sel" aria-label="分析状态"><option value="">全部</option><option value="DONE">已分析</option><option value="NONE">未分析</option><option value="RUNNING">分析中</option></select>
          <span class="grow" />
          <button type="button" class="video-check" :class="{ on: selected.size > 0 }" role="checkbox"
                  :aria-checked="selected.size === 0 ? false : selected.size === videos.length ? true : 'mixed'" aria-label="全选博主作品" :disabled="!videos.length" @click="toggleAllVideos">
            <VIcon v-if="selected.size" name="check" :size="13" :stroke="3" />
          </button>
          <span class="muted">已选择 {{ selected.size }} 个视频</span>
          <TextModelSelect v-model="analysisModelId" class="analysis-model" :active="tab === 'videos'" requires-images :disabled="analysisBusy" :locked-value="analysisLockedModelId" />
          <button type="button" class="btn" :disabled="analysisBusy || !selected.size || (analysisModelId === null && analysisLockedModelId === undefined)" @click="analyze"><VIcon name="wand" />{{ analysisBusy ? '提交中…' : '开始分析' }}</button>
          <button type="button" class="btn" :disabled="selected.size !== 1" @click="router.push(`/references/${[...selected][0]}`)"><VIcon name="message" />查看评论</button>
        </div>
        <p v-if="analysisMessage" class="analysis-message" role="status">{{ analysisMessage }} <RouterLink to="/tasks">查看任务列表</RouterLink></p>
        </div>
        <div ref="worksViewport" class="works-viewport" role="region" aria-label="博主作品列表" :aria-busy="worksLoading" tabindex="0">
          <div v-if="!videos.length" class="empty"><template v-if="appliedWorksKeyword || series || status">没有符合筛选条件的作品，可调整标题或点击“重置”。</template><template v-else-if="detail.creator.syncStatus === 'SYNCING'">正在获取博主作品，稍后会自动显示…</template><template v-else>暂无可见作品。可点击上方“更新资料”重试。</template></div>
          <VideoCollection v-else :videos="videos" :selected="selected" :layout="layout" :view-key="contentKey" @toggle="selected = toggle(selected, $event)" @analysis-deleted="analysisDeleted" />
        </div>
        <CollectionPagination v-model="worksPage" v-model:page-size="worksPageSize" :total="worksTotal" :loading="worksLoading" label="博主作品分页" />
      </section>
      <section class="card body tab-panel" role="tabpanel" :id="`creator-panel-${id}-basic`"
               :aria-labelledby="`creator-tab-${id}-basic`" :aria-hidden="tab !== 'basic'" :inert="tab !== 'basic'">
        <h3>博主基本资料</h3>
        <dl class="basic-fields">
          <div><dt>昵称</dt><dd>{{ detail.creator.nickname }}</dd></div>
          <div><dt>来源平台</dt><dd>抖音</dd></div>
          <div><dt>粉丝数量</dt><dd>{{ count(detail.creator.followerCount) }}</dd></div>
          <div><dt>主页作品</dt><dd>{{ count(detail.creator.videoCount) }}</dd></div>
          <div><dt>分类</dt><dd>{{ detail.creator.category || '未设置' }}</dd></div>
          <div><dt>标签</dt><dd>{{ detail.creator.tags.join('、') || '未设置' }}</dd></div>
          <div class="full-field"><dt>个人简介</dt><dd>{{ detail.creator.signature || '暂无简介' }}</dd></div>
          <div class="full-field"><dt>抖音主页</dt><dd><a :href="detail.creator.homeUrl" target="_blank" rel="noreferrer">{{ detail.creator.homeUrl }}</a></dd></div>
        </dl>
        <div class="basic-footer"><span class="muted">已收录 {{ detail.creator.referenceCount }} 个作品 · 已分析 {{ detail.creator.analyzedCount }} 个 · {{ detail.creator.ruleCount }} 条创作规则</span>
          <button type="button" class="link-btn danger" @click="remove"><VIcon name="trash" :size="15" />移出博主库</button></div>
      </section>
      <section class="card body tab-panel" role="tabpanel" :id="`creator-panel-${id}-analysis`"
               :aria-labelledby="`creator-tab-${id}-analysis`" :aria-hidden="tab !== 'analysis'" :inert="tab !== 'analysis'">
        <div v-if="!analyses.length" class="empty">还没有分析。在“作品与评论”中选择作品后主动发起分析。</div>
        <button v-for="a in analyses" :key="a.id" type="button" class="arow" @click="router.push(`/references/${a.referenceVideoId}/analysis`)">
          <span class="tag" :class="a.status === 'PARTIAL' ? 'warn' : ''">{{ a.status === "PARTIAL" ? "部分覆盖" : "完整" }}</span>
          <span class="grow ellipsis">{{ a.summary }}</span><span class="muted">v{{ a.versionNo }} · {{ dateOnly(a.createdAt) }}</span><VIcon name="chevron-right" /></button>
      </section>
      <section class="card body tab-panel" role="tabpanel" :id="`creator-panel-${id}-rules`"
               :aria-labelledby="`creator-tab-${id}-rules`" :aria-hidden="tab !== 'rules'" :inert="tab !== 'rules'">
        <div class="rules">
          <div v-for="r in rules" :key="r.rule.id" class="rule card" @click="router.push(`/rules/${r.rule.id}`)">
            <strong>{{ r.rule.seriesName }}</strong>
            <span class="muted small">{{ r.current ? `已采用 v${r.current.versionNo} · 样本 ${r.current.sampleCount}` : `草案 ${r.versions.length} 版，待确认` }}</span>
          </div>
        </div>
        <h3>提炼新规则</h3>
        <TextModelSelect v-model="distillModelId" :active="tab === 'rules'" :disabled="distilling" />
        <div class="row"><input v-model="distillSeries" class="input sm2" placeholder="系列名称，如：护肤测评" aria-label="系列名称" />
          <button type="button" class="btn primary" :disabled="!distillPick.size || distillModelId === null || distilling" @click="distill"><VIcon name="wand" />提炼规则草案（{{ distillPick.size }} 条样本）</button></div>
        <p class="muted small">从已分析作品中选择样本；样本少时规则标为“初步”。按实际 token 计积分。</p>
        <label v-for="a in analyses" :key="a.id" class="pick"><input type="checkbox" :checked="distillPick.has(a.id)" @change="distillPick = toggle(distillPick, a.id)" />{{ a.summary }}</label>
      </section>
      </div>
    </template>
  </div>
</template>

<style scoped>
/* 四个页签共用固定的资料栏和内容视口；只有当前页签的内容区域滚动。 */
.creator-page { display: flex; flex-direction: column; min-height: 0; overflow: hidden; padding-bottom: 16px; scrollbar-gutter: auto; }
.creator-page > .profile, .creator-page > .update-note, .creator-page > .tab-row { flex: none; }
/* 页签脱离内容尺寸计算，由剩余窗口高度约束，避免作品撑开父容器后被裁切。 */
.panel-stack { flex: 1 1 0; height: 0; min-height: 0; min-width: 0; position: relative; overflow: hidden; isolation: isolate; }
/* 隐藏页签保留尺寸与滚动位置，避免 display:none 与页面缓存、过渡交接共同折叠作品视口。 */
.tab-panel { position: absolute; inset: 0; min-height: 0; min-width: 0; overflow: auto; overscroll-behavior: contain; opacity: 0; visibility: hidden; pointer-events: none; z-index: 2; transition: opacity .18s ease-out, visibility 0s linear .18s; }
.tab-panel[aria-hidden="false"] { opacity: 1; visibility: visible; pointer-events: auto; z-index: 1; transition: none; animation: creator-panel-enter .22s cubic-bezier(.22, 1, .36, 1); }
.videos-body { display: grid; grid-template-rows: auto minmax(0, 1fr) auto; overflow: hidden; }
.works-controls { min-width: 0; }
.works-search { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; margin-bottom: 10px; }
.works-title-search { display: flex; align-items: center; gap: 8px; flex: 1 1 220px; min-width: 0; max-width: 420px; height: 34px; padding: 0 10px; border: 1px solid var(--border); border-radius: 8px; color: var(--muted); background: var(--surface); }
.works-title-search:focus-within { border-color: var(--primary); box-shadow: 0 0 0 2px var(--primary-soft); }
.works-title-search input { width: 100%; min-width: 0; border: 0; padding: 0; outline: none; background: transparent; color: var(--text); font: inherit; }
.works-search .btn { height: 34px; padding-inline: 14px; font-size: 13px; }
.works-viewport { min-height: 0; min-width: 0; overflow-y: auto; overflow-x: hidden; overscroll-behavior: contain; scrollbar-gutter: stable; padding-right: 8px; }
.works-viewport > .empty { min-height: 100%; padding: 24px 16px; }
.profile { display: flex; gap: 14px; align-items: center; padding: 12px 16px; margin-top: 32px; box-shadow: none; }
.profile-actions { display: flex; gap: 8px; flex: none; margin-left: auto; }
.profile-actions .btn { height: 34px; padding: 0 12px; font-size: 13px; }
.update-note { display: flex; align-items: center; gap: 8px; padding: 8px 4px 0; font-size: 11px; line-height: 16px; }
.basic-fields { display: grid; grid-template-columns: 1fr 1fr; gap: 24px 40px; padding: 12px 0 24px; }
.basic-fields div { display: grid; grid-template-columns: 90px minmax(0, 1fr); gap: 16px; line-height: 1.7; }
.basic-fields dt { color: var(--muted); }
.basic-fields dd { margin: 0; overflow-wrap: anywhere; }
.full-field { grid-column: 1 / -1; }
.basic-footer { display: flex; justify-content: space-between; gap: 20px; border-top: 1px solid var(--border); padding-top: 18px; font-size: 13px; }
.danger { color: var(--danger); }
@media (max-width: 1400px) { .bar { flex-wrap: wrap; } }
.info h1 { margin: 0 0 6px; font-size: 22px; line-height: 1.3; overflow: hidden; white-space: nowrap; text-overflow: ellipsis; }
.create { align-self: center; }
.input.sm { height: 34px; width: 220px; }
.input.sm2 { height: 38px; width: 260px; }
.tab-row { display: flex; align-items: center; gap: 12px; margin: 8px 0; border-bottom: 1px solid var(--border); }
.tabs { display: flex; flex: 1; gap: 8px; min-width: 0; }
.tabs button { height: 40px; padding: 0 18px; border: 0; background: none; font-size: 15px; border-bottom: 3px solid transparent; transition: color .16s ease, border-color .16s ease; }
.tabs button.on { color: var(--primary-text); border-bottom-color: var(--primary); font-weight: 700; }
.body { padding: 12px 14px; box-shadow: none; }
.bar { display: flex; align-items: center; gap: 8px; margin-bottom: 10px; font-size: 13px; }
.bar .btn { height: 34px; padding: 0 10px; font-size: 13px; }
.analysis-model { margin: 0; max-width: 320px; }
.analysis-model :deep(label) { flex-wrap: nowrap; gap: 8px; font-size: 13px; }
.analysis-model :deep(select) { height: 34px; }
.analysis-message { margin: 0 0 10px; font-size: 13px; line-height: 1.6; overflow-wrap: anywhere; color: var(--danger); }
.analysis-message a { margin-left: 8px; color: var(--info); }
.sel { width: 150px; height: 34px; }
.video-check { display: grid; place-items: center; flex: none; width: 22px; height: 22px; padding: 0; border: 1.5px solid var(--border-strong); border-radius: 5px; background: var(--surface); color: #fff; }
.video-check.on { background: var(--primary); border-color: var(--primary); color: var(--on-primary); }
.video-check:disabled { cursor: default; opacity: .5; }
.compact-meta { display: flex; align-items: center; flex-wrap: wrap; gap: 6px 14px; color: var(--muted); font-size: 12px; line-height: 1.5; }
.compact-meta > span, .compact-meta a, .compact-meta .link-btn { display: inline-flex; align-items: center; gap: 4px; white-space: nowrap; }
.compact-meta .link-btn { font-size: 12px; font-weight: 500; }
.tag-editor { margin-top: 8px; flex-wrap: wrap; }
.layout-tools { flex: none; transition: opacity .16s ease; }
.layout-tools.hidden { opacity: 0; visibility: hidden; pointer-events: none; }
/* 新页签立即成为完整滚动层，旧页签在上方渐退，交接期间始终有不透明内容。 */
@keyframes creator-panel-enter { from { opacity: 0; transform: translateY(6px); } to { opacity: 1; transform: none; } }
@media (max-width: 1100px) { .tabs button { padding-inline: 12px; } .profile-actions { flex-direction: column; } }
@media (prefers-reduced-motion: reduce) { .tab-panel, .layout-tools, .tabs button { transition: none; } .tab-panel[aria-hidden="false"] { animation: none; } }
.table { width: 100%; border-collapse: collapse; font-size: 14px; margin-bottom: 12px; }
.table th, .table td { text-align: left; padding: 10px 8px; border-bottom: 1px solid var(--border); }
.table th { color: var(--muted); font-weight: 500; }
.arow { width: 100%; display: flex; align-items: center; gap: 12px; padding: 12px; border: 0; border-bottom: 1px solid var(--border); background: none; text-align: left; }
.rules { display: grid; grid-template-columns: repeat(3, 1fr); gap: 12px; margin-bottom: 14px; }
.rule { padding: 14px; cursor: pointer; display: flex; flex-direction: column; gap: 6px; box-shadow: none; }
.pick { display: flex; gap: 8px; align-items: center; padding: 6px 0; font-size: 14px; }
.small { font-size: 13px; }
h3 { font-size: 16px; }
</style>
