<script setup lang="ts">
import { computed, onMounted, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import UserAvatar from "@/components/common/UserAvatar.vue";
import VIcon from "@/components/common/VIcon.vue";
import VideoCard from "@/components/creators/VideoCard.vue";
import AnalyzeConfirmDialog from "@/components/creators/AnalyzeConfirmDialog.vue";
import { creatorApi, referenceApi } from "@/api/modules";
import { errorMessage, newKey } from "@/api/http";
import { useShortfall } from "@/composables/useShortfall";
import { useLibrary } from "@/stores/library";
import { useToast } from "@/stores/toast";
import type { AnalysisRow, CreatorDetail, ReferenceVideo, RuleView } from "@/types/content";
import { count, dateOnly, dateTime } from "@/utils/format";

/** UI-10：基本资料、作品与评论、视频分析、创作规则四区，复用已有数据；浏览与整理不自动分析或扣积分。 */
const route = useRoute();
const router = useRouter();
const library = useLibrary();
const toast = useToast();
const handleShortfall = useShortfall();
const id = computed(() => Number(route.params.creatorId));
const detail = ref<CreatorDetail | null>(null);
const tab = ref<"basic" | "videos" | "analysis" | "rules">((route.query.tab as "rules") ?? "videos");
const videos = ref<ReferenceVideo[]>([]);
const analyses = ref<AnalysisRow[]>([]);
const rules = ref<RuleView[]>([]);
const series = ref("");
const status = ref("");
const selected = ref<Set<number>>(new Set());
const analyzeOpen = ref(false);
const editingTags = ref(false);
const tagText = ref("");
const distillSeries = ref("默认系列");
const distillPick = ref<Set<number>>(new Set());

async function load(): Promise<void> {
  const [d, v, a, r] = await Promise.all([creatorApi.get(id.value), referenceApi.list({ creatorId: id.value, seriesName: series.value, analysisStatus: status.value, pageSize: 60 }),
    creatorApi.analyses(id.value), creatorApi.rules(id.value)]);
  detail.value = d;
  videos.value = v.list;
  analyses.value = a;
  rules.value = r;
  tagText.value = d.creator.tags.join(" ");
}
onMounted(() => void load().catch((e) => toast.error(errorMessage(e))));
watch([series, status], () => void load());

const selectedVideos = computed(() => videos.value.filter((v) => selected.value.has(v.id)));
const coverage = computed(() => {
  const job = detail.value?.syncJobs[0];
  if (!job) return "尚未同步";
  return ({ NO_MORE: "已到上游末页（不代表全部历史）", COMPLETED_RANGE: "已完成所选页数", GUEST_LIMITED: "部分作品（访客身份受限）",
    LOGIN_REQUIRED: "部分作品（需登录会话）", CURSOR_STALLED: "部分作品（分页停止）", FAILED: "同步失败" } as Record<string, string>)[job.stopReason ?? ""] ?? job.status;
});

function toggle(set: Set<number>, vid: number): Set<number> {
  const next = new Set(set);
  if (next.has(vid)) next.delete(vid);
  else next.add(vid);
  return next;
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
  try {
    await creatorApi.sync(id.value, 3);
    toast.success("已开始更新作品目录");
    await load();
  } catch (e) {
    toast.error(errorMessage(e));
  }
}

async function remove(): Promise<void> {
  if (!window.confirm("移出博主库会释放容量；已收录的参考视频与已保存作品保留来源快照，不会被删除。确定移出？")) return;
  await creatorApi.remove(id.value);
  await library.refresh();
  void router.replace("/creators");
}

async function distill(): Promise<void> {
  try {
    await creatorApi.distill(id.value, distillSeries.value, [...distillPick.value], newKey());
    toast.success("已开始提炼规则草案，完成后需你确认采用");
    tab.value = "rules";
  } catch (e) {
    if (!handleShortfall(e, route.fullPath)) toast.error(errorMessage(e));
  }
}
</script>

<template>
  <div class="page">
    <div v-if="!detail" class="skeleton" style="height: 180px; margin-top: 60px" />
    <template v-else>
      <section class="profile card">
        <UserAvatar :src="detail.creator.avatarUrl" :name="detail.creator.nickname" :size="158" square />
        <div class="grow info">
          <h1>{{ detail.creator.nickname }}</h1>
          <p class="sig">{{ detail.creator.signature || "（无简介）" }}</p>
          <div class="row">
            <template v-if="!editingTags"><span v-for="t in detail.creator.tags" :key="t" class="chip">{{ t }}</span>
              <button type="button" class="link-btn muted" @click="editingTags = true"><VIcon name="tag" :size="15" />编辑标签</button></template>
            <template v-else><input v-model="tagText" class="input sm" placeholder="用空格分隔标签" aria-label="标签" />
              <button type="button" class="btn sm primary" @click="saveTags">保存</button><button type="button" class="btn sm" @click="editingTags = false">取消</button></template>
          </div>
        </div>
        <div class="facts">
          <div><span class="dy">抖</span>主页来源：抖音 <a :href="detail.creator.homeUrl" target="_blank" rel="noreferrer">打开主页 <VIcon name="link" :size="13" /></a></div>
          <div><VIcon name="users" :size="17" />粉丝 · {{ count(detail.creator.followerCount) }}</div>
          <div><VIcon name="clock" :size="17" />最近同步：{{ dateOnly(detail.creator.syncedAt) }}</div>
          <div><VIcon name="layers" :size="17" />覆盖范围：{{ coverage }}</div>
        </div>
        <button type="button" class="btn primary lg create" @click="router.push({ path: '/workbench/new', query: { creator: String(id) } })"><VIcon name="play-fill" :size="16" />以此博主创作</button>
      </section>
      <div class="tabs" role="tablist">
        <button v-for="t in ([['basic', '基本资料'], ['videos', '作品与评论'], ['analysis', '视频分析'], ['rules', '创作规则']] as const)" :key="t[0]" type="button" role="tab"
                :aria-selected="tab === t[0]" :class="{ on: tab === t[0] }" @click="tab = t[0]">{{ t[1] }}</button>
      </div>
      <section v-if="tab === 'videos'" class="card body">
        <div class="bar">
          <span class="muted">系列</span>
          <select v-model="series" class="input sel" aria-label="系列"><option value="">全部系列</option><option v-for="s in detail.series" :key="s" :value="s">{{ s }}</option></select>
          <span class="muted">分析状态</span>
          <select v-model="status" class="input sel" aria-label="分析状态"><option value="">全部</option><option value="DONE">已分析</option><option value="NONE">未分析</option><option value="RUNNING">分析中</option></select>
          <span class="grow" />
          <span class="muted">已选择 {{ selected.size }} 个视频</span>
          <button type="button" class="btn" :disabled="!selected.size" @click="analyzeOpen = true"><VIcon name="wand" />开始分析</button>
          <button type="button" class="btn" :disabled="selected.size !== 1" @click="router.push(`/references/${[...selected][0]}`)"><VIcon name="message" />查看评论</button>
        </div>
        <div v-if="!videos.length" class="empty">暂无作品。可在“基本资料”中更新目录。</div>
        <div class="grid">
          <VideoCard v-for="v in videos" :key="v.id" :video="v" :selected="selected.has(v.id)" @open="router.push(`/references/${v.id}`)" @toggle="selected = toggle(selected, v.id)" />
        </div>
      </section>
      <section v-else-if="tab === 'basic'" class="card body">
        <h3>同步记录</h3>
        <table class="table"><thead><tr><th>开始</th><th>状态</th><th>取得／新增</th><th>发布时间范围</th><th>停止原因</th></tr></thead>
          <tbody><tr v-for="j in detail.syncJobs" :key="j.id"><td>{{ dateTime(j.startedAt) }}</td><td>{{ j.status }}</td><td>{{ j.fetchedCount }} / {{ j.newCount }}</td>
            <td>{{ dateOnly(j.earliestPublishedAt) }} ~ {{ dateOnly(j.latestPublishedAt) }}</td><td>{{ j.stopReason ?? "—" }}<span v-if="j.errorMessage" class="muted">（{{ j.errorMessage }}）</span></td></tr></tbody></table>
        <p class="muted small">“已到上游末页”只说明本次分页结束，不代表已取得全部历史作品；访客身份通常只能取得首页。</p>
        <div class="row"><button type="button" class="btn" @click="sync"><VIcon name="refresh" />更新目录（3 页）</button>
          <button type="button" class="btn danger" @click="remove"><VIcon name="trash" />移出博主库</button></div>
      </section>
      <section v-else-if="tab === 'analysis'" class="card body">
        <div v-if="!analyses.length" class="empty">还没有分析。在“作品与评论”中选择作品后主动发起分析。</div>
        <button v-for="a in analyses" :key="a.id" type="button" class="arow" @click="router.push(`/references/${a.referenceVideoId}/analysis`)">
          <span class="tag" :class="a.status === 'PARTIAL' ? 'warn' : ''">{{ a.status === "PARTIAL" ? "部分覆盖" : "完整" }}</span>
          <span class="grow ellipsis">{{ a.summary }}</span><span class="muted">v{{ a.versionNo }} · {{ dateOnly(a.createdAt) }}</span><VIcon name="chevron-right" /></button>
      </section>
      <section v-else class="card body">
        <div class="rules">
          <div v-for="r in rules" :key="r.rule.id" class="rule card" @click="router.push(`/rules/${r.rule.id}`)">
            <strong>{{ r.rule.seriesName }}</strong>
            <span class="muted small">{{ r.current ? `已采用 v${r.current.versionNo} · 样本 ${r.current.sampleCount}` : `草案 ${r.versions.length} 版，待确认` }}</span>
          </div>
        </div>
        <h3>提炼新规则</h3>
        <div class="row"><input v-model="distillSeries" class="input sm2" placeholder="系列名称，如：护肤测评" aria-label="系列名称" />
          <button type="button" class="btn primary" :disabled="!distillPick.size" @click="distill"><VIcon name="wand" />提炼规则草案（{{ distillPick.size }} 条样本）</button></div>
        <p class="muted small">从已分析作品中选择样本；样本少时规则标为“初步”。按实际 token 计积分。</p>
        <label v-for="a in analyses" :key="a.id" class="pick"><input type="checkbox" :checked="distillPick.has(a.id)" @change="distillPick = toggle(distillPick, a.id)" />{{ a.summary }}</label>
      </section>
    </template>
    <AnalyzeConfirmDialog :open="analyzeOpen" :videos="selectedVideos" @close="analyzeOpen = false" @started="selected = new Set(); load()" />
  </div>
</template>

<style scoped>
.profile { display: flex; gap: 24px; align-items: center; padding: 16px 22px; margin-top: 60px; box-shadow: none; }
.info h1 { margin: 0 0 8px; font-size: 30px; }
.sig { margin: 0 0 12px; color: var(--text-2); line-height: 1.6; max-width: 480px; }
.facts { display: flex; flex-direction: column; gap: 10px; padding-left: 26px; border-left: 1px solid var(--border); font-size: 15px; }
.facts div { display: flex; align-items: center; gap: 8px; }
.dy { width: 20px; height: 20px; border-radius: 5px; background: #111; color: #fff; font-size: 11px; display: grid; place-items: center; }
.create { align-self: center; margin-left: 10px; }
.input.sm { height: 34px; width: 220px; }
.input.sm2 { height: 38px; width: 260px; }
.tabs { display: flex; gap: 8px; margin: 18px 0 12px; border-bottom: 1px solid var(--border); }
.tabs button { height: 44px; padding: 0 22px; border: 0; background: none; font-size: 17px; border-bottom: 3px solid transparent; }
.tabs button.on { color: var(--primary-text); border-bottom-color: var(--primary); font-weight: 700; }
.body { padding: 18px 20px; box-shadow: none; }
.bar { display: flex; align-items: center; gap: 12px; margin-bottom: 16px; }
.sel { width: 200px; height: 40px; }
.grid { display: grid; grid-template-columns: repeat(3, 1fr); gap: 18px 22px; }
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
