<script setup lang="ts">
import { onMounted, ref, watch } from "vue";
import { useReturnRefresh } from "@/composables/useReturnRefresh";
import { useRouter } from "vue-router";
import UserAvatar from "@/components/common/UserAvatar.vue";
import VIcon from "@/components/common/VIcon.vue";
import AnalyzeConfirmDialog from "@/components/creators/AnalyzeConfirmDialog.vue";
import { creatorApi, referenceApi } from "@/api/modules";
import { errorMessage } from "@/api/http";
import { useLibrary } from "@/stores/library";
import { useToast } from "@/stores/toast";
import type { ReferenceVideo } from "@/types/content";
import { dateTime, duration } from "@/utils/format";

/** UI-11：参考视频库。链接收录不扣积分；批量分析前确认预计积分；单视频复刻不强制添加博主。 */
const router = useRouter();
const library = useLibrary();
const toast = useToast();
const link = ref("");
const keyword = ref("");
const creatorId = ref<number | null>(null);
const status = ref("");
const sort = ref("time");
const series = ref("");
const seriesOptions = ref<string[]>([]);
const list = ref<ReferenceVideo[]>([]);
const total = ref(0);
const page = ref(1);
const selected = ref<Set<number>>(new Set());
const busy = ref(false);
const analyzeOpen = ref(false);
let seq = 0;

async function load(): Promise<void> {
  const mine = ++seq;
  const result = await referenceApi.list({ creatorId: creatorId.value, analysisStatus: status.value, seriesName: series.value, keyword: keyword.value, sort: sort.value, page: page.value, pageSize: 20 });
  if (mine !== seq) return;
  list.value = result.list;
  total.value = result.total;
}
useReturnRefresh(() => load());
onMounted(() => void load().catch((e) => toast.error(errorMessage(e))));
watch([creatorId, status, sort, page, series], () => void load());
// 系列来自博主资料：选中博主时取其系列，否则汇总全部博主
watch([creatorId, () => library.creators], async ([id]) => {
  const ids = id ? [id] : library.creators.map((c) => c.id);
  const lists = await Promise.all(ids.map((cid) => creatorApi.get(cid).then((d) => d.series).catch(() => [] as string[])));
  seriesOptions.value = [...new Set(lists.flat())].sort();
  if (series.value && !seriesOptions.value.includes(series.value)) series.value = "";
}, { immediate: true });
let kwTimer: ReturnType<typeof setTimeout> | null = null;
watch(keyword, () => { if (kwTimer) clearTimeout(kwTimer); kwTimer = setTimeout(() => { page.value = 1; void load(); }, 300); });

async function add(): Promise<void> {
  if (!link.value.trim()) return;
  busy.value = true;
  try {
    const v = await referenceApi.add(link.value.trim());
    link.value = "";
    toast.success(`已收录：${v.title.slice(0, 20)}`);
    await load();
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
const STATUS: Record<string, [string, string]> = { DONE: ["已分析", "ok"], NONE: ["已收录未分析", "warn"], RUNNING: ["分析中", "info"], FAILED: ["分析失败", "danger"], PARTIAL: ["部分分析", "warn"] };
</script>

<template>
  <div class="page">
    <h1 class="page-title drag head">参考视频</h1>
    <p class="muted desc">收录并分析博主的参考视频，学习其内容风格与表达方式，为你的创作提供灵感。</p>
    <div class="collect card">
      <label class="field-l"><VIcon name="link" /><input v-model="link" placeholder="粘贴抖音视频链接或分享文案" aria-label="抖音视频链接" @keydown.enter="add" /></label>
      <button type="button" class="btn soft lg" :disabled="busy || !link.trim()" @click="add">{{ busy ? "解析中…" : "收录视频" }}</button>
    </div>
    <div class="filters">
      <label class="field-l search"><VIcon name="search" /><input v-model="keyword" placeholder="搜索视频标题、博主名称" aria-label="搜索" /></label>
      <label class="filter"><span>博主</span><select v-model="creatorId"><option :value="null">全部博主</option><option v-for="c in library.creators" :key="c.id" :value="c.id">{{ c.nickname }}</option></select></label>
      <label class="filter"><span>系列</span><select v-model="series"><option value="">全部系列</option><option v-for="sn in seriesOptions" :key="sn" :value="sn">{{ sn }}</option></select></label>
      <label class="filter"><span>分析状态</span><select v-model="status"><option value="">全部状态</option><option value="DONE">已分析</option><option value="NONE">未分析</option><option value="RUNNING">分析中</option><option value="FAILED">失败</option></select></label>
      <label class="filter"><span>排序</span><select v-model="sort"><option value="time">发布时间</option><option value="likes">点赞数</option><option value="comments">评论数</option></select></label>
    </div>
    <div class="selbar">
      <button type="button" class="check" :class="{ on: selected.size > 0 }" role="checkbox" :aria-checked="selected.size > 0" aria-label="全选" @click="toggleAll"><VIcon v-if="selected.size" name="check" :size="14" :stroke="3" /></button>
      <strong>已选择 {{ selected.size }} 条参考视频</strong><span class="muted">｜ 分析前确认预计积分。</span><span class="grow" />
      <button type="button" class="btn primary lg" :disabled="!selected.size" @click="analyzeOpen = true"><VIcon name="play-fill" :size="15" />分析选中视频</button>
    </div>
    <table class="table card">
      <thead><tr><th class="c0" /><th>视频信息</th><th>博主</th><th>来源</th><th>分析状态</th><th>发布时间</th><th>操作</th></tr></thead>
      <tbody>
        <tr v-if="!list.length"><td colspan="7" class="empty">暂无参考视频，粘贴链接即可收录（不扣积分）</td></tr>
        <tr v-for="v in list" :key="v.id">
          <td class="c0"><button type="button" class="check" :class="{ on: selected.has(v.id) }" role="checkbox" :aria-checked="selected.has(v.id)" :aria-label="`选择 ${v.title}`" @click="toggle(v.id)">
            <VIcon v-if="selected.has(v.id)" name="check" :size="14" :stroke="3" /></button></td>
          <td><div class="vinfo"><span class="cover"><img v-if="v.coverUrl" :src="v.coverUrl" alt="" /><i v-if="v.durationMs">{{ duration(v.durationMs) }}</i></span><span class="title">{{ v.title }}</span></div></td>
          <td><div class="row"><UserAvatar :src="library.creator(v.creatorId)?.avatarUrl" :name="v.sourceAuthorName ?? '?'" :size="38" />
            <div><div>{{ v.sourceAuthorName ?? "作者未知" }}</div><small class="muted">{{ v.creatorId ? "已在博主库" : "未加入博主库" }}</small></div></div></td>
          <td><div class="row"><span class="dy">抖</span><div>抖音<br /><small class="muted">{{ v.creatorId ? "博主目录" : "单视频收录" }}</small></div></div></td>
          <td><span class="st" :class="STATUS[v.analysisStatus]?.[1]"><VIcon :name="v.analysisStatus === 'DONE' ? 'check-circle' : v.analysisStatus === 'FAILED' ? 'alert' : v.analysisStatus === 'RUNNING' ? 'clock' : 'info'" :size="15" />{{ STATUS[v.analysisStatus]?.[0] }}</span></td>
          <td class="muted">{{ dateTime(v.publishedAt) }}</td>
          <td><div class="row"><button type="button" class="btn" @click="router.push(`/references/${v.id}`)">查看</button>
            <button type="button" class="btn soft" @click="router.push({ path: '/workbench/new', query: { reference: String(v.id), ...(v.creatorId ? { creator: String(v.creatorId) } : {}) } })">复刻</button></div></td>
        </tr>
      </tbody>
    </table>
    <div v-if="total > 20" class="pager">
      <button type="button" class="btn sm" :disabled="page <= 1" @click="page--">上一页</button>
      <span class="muted">第 {{ page }} / {{ Math.ceil(total / 20) }} 页，共 {{ total }} 条</span>
      <button type="button" class="btn sm" :disabled="page * 20 >= total" @click="page++">下一页</button>
    </div>
    <AnalyzeConfirmDialog :open="analyzeOpen" :videos="list.filter((v) => selected.has(v.id))" @close="analyzeOpen = false" @started="selected = new Set(); load()" />
  </div>
</template>

<style scoped>
.head { padding-top: 40px; margin-bottom: 4px; }
.desc { margin: 0 0 18px; }
.collect { display: flex; gap: 12px; padding: 16px; box-shadow: none; }
.field-l { flex: 1; display: flex; align-items: center; gap: 10px; height: 50px; padding: 0 16px; border: 1px solid var(--border); border-radius: 10px; background: #fff; color: var(--muted); }
.field-l input { flex: 1; border: 0; outline: none; font-size: 15px; background: transparent; }
.filters { display: flex; gap: 12px; margin: 16px 0; }
.search { flex: none; width: 330px; }
.filter { display: flex; align-items: center; gap: 10px; height: 50px; padding: 0 10px 0 16px; border: 1px solid var(--border); border-radius: 10px; background: #fff; }
.filter select { height: 38px; border: 1px solid var(--border); border-radius: 8px; padding: 0 10px; background: #fff; min-width: 120px; }
.selbar { display: flex; align-items: center; gap: 14px; padding: 12px 16px; border-radius: 12px; background: var(--primary-soft); margin-bottom: 14px; }
.check { width: 22px; height: 22px; border-radius: 5px; border: 1.6px solid var(--border-strong); background: #fff; color: #fff; display: grid; place-items: center; padding: 0; }
.check.on { background: var(--primary); border-color: var(--primary); }
.table { width: 100%; border-collapse: separate; border-spacing: 0; box-shadow: none; overflow: hidden; }
.table th { text-align: left; font-weight: 500; color: var(--muted); padding: 12px 10px; background: var(--surface-soft); border-bottom: 1px solid var(--border); }
.table td { padding: 10px; border-bottom: 1px solid var(--border); vertical-align: middle; }
.c0 { width: 46px; padding-left: 18px !important; }
.vinfo { display: flex; align-items: center; gap: 14px; }
.cover { position: relative; width: 106px; height: 66px; border-radius: 8px; overflow: hidden; background: #e8eeea; flex: none; }
.cover img { width: 100%; height: 100%; object-fit: cover; }
.cover i { position: absolute; right: 4px; bottom: 4px; font-style: normal; background: rgba(0, 0, 0, .55); color: #fff; font-size: 12px; padding: 0 5px; border-radius: 4px; }
.title { font-weight: 500; line-height: 1.5; display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; max-width: 220px; }
.dy { width: 22px; height: 22px; border-radius: 5px; background: #111; color: #fff; font-size: 11px; display: grid; place-items: center; }
.st { display: inline-flex; align-items: center; gap: 6px; padding: 6px 12px; border-radius: 999px; font-size: 13.5px; background: #f0f3f1; }
.st.ok { background: var(--primary-soft); color: var(--primary-text); }
.st.warn { background: var(--warning-soft); color: var(--warning); }
.st.info { background: var(--info-soft); color: var(--info); }
.st.danger { background: var(--danger-soft); color: var(--danger); }
.pager { display: flex; justify-content: center; align-items: center; gap: 16px; margin-top: 14px; }
</style>
