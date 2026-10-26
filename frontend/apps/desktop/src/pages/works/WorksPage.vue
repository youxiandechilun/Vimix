<script setup lang="ts">
import ContentTransition from "@/components/common/ContentTransition.vue";
import PageHeader from "@/components/common/PageHeader.vue";
import CollectionPagination from "@/components/common/CollectionPagination.vue";
import { usePageSize } from "@/composables/usePageSize";
import { computed, onBeforeUnmount, onMounted, ref, watch } from "vue";
import { useReturnRefresh } from "@/composables/useReturnRefresh";
import { useRoute, useRouter } from "vue-router";
import VIcon from "@/components/common/VIcon.vue";
import ModalDialog from "@/components/common/ModalDialog.vue";
import PendingWorkResults from "./PendingWorkResults.vue";
import { billingApi, workApi } from "@/api/modules";
import { errorMessage, getToken } from "@/api/http";
import { useWorkActions } from "@/composables/useWorkActions";
import { useLibrary } from "@/stores/library";
import { useToast } from "@/stores/toast";
import type { PlanVersion } from "@/types/api";
import type { Work } from "@/types/content";
import { dateOnly, duration } from "@/utils/format";
import "@/styles/library.css";

/** UI-18：作品库只保存用户选定的最终结果，按来源分组再按类型浏览；期限按保存时会员权益计算。 */
type WorkType = Work["workType"];
const route = useRoute();
const router = useRouter();
const library = useLibrary();
const toast = useToast();
const actions = useWorkActions();
const { deletionTarget, deleting, deletionError } = actions;
const group = ref<string | null>(route.query.group ? String(route.query.group) : null);
const type = ref<WorkType>(["IMAGE", "VIDEO", "AUDIO", "TEXT"].includes(String(route.query.type)) ? (route.query.type as WorkType) : "VIDEO");
const keyword = ref("");
const retention = ref("ALL");
const sort = ref("SAVED");
const works = ref<Work[]>([]);
const page = ref(1);
const total = ref(0);
const pageSize = usePageSize("vimix.works.pageSize");
const pageViewport = ref<HTMLElement | null>(null);
const contentKey = ref("initial");
const loading = ref(false);
let loadSequence = 0;
const view = ref<"grid" | "list">("grid");
const menuFor = ref<number | null>(null);
const preview = ref<Work | null>(null);
const plan = ref<PlanVersion | null>(null);
const TYPES: { key: WorkType; label: string }[] = [{ key: "IMAGE", label: "图片" }, { key: "VIDEO", label: "视频" }, { key: "AUDIO", label: "音频" }, { key: "TEXT", label: "文案" }];
// 缓存页保留自身来源；从作品详情返回时才接收对应分组和类型。
watch([() => route.path, () => route.query.group, () => route.query.type], ([path, value, kind]) => {
  if (path !== "/works") return;
  group.value = value ? String(value) : null;
  if (kind === "IMAGE" || kind === "VIDEO" || kind === "AUDIO" || kind === "TEXT") type.value = kind;
});

const title = computed(() => {
  if (!group.value) return "全部作品";
  if (group.value === "unassigned") return "未归属博主的作品";
  return `${library.workGroups.find((g) => g.sourceGroupKey === group.value)?.sourceGroupName ?? "博主"}的作品`;
});
const retentionNote = computed(() => {
  const p = plan.value;
  if (!p) return "默认保留 7 天；到期后进入 30 天恢复区，可下载或恢复。";
  if (p.workPermanent) return "当前会员新保存的作品永久保留；已到期作品可在恢复区处理。";
  return `默认保留 ${p.workRetentionDays ?? 7} 天；到期后进入 ${p.recoveryDays} 天恢复区，可下载或恢复。`;
});

async function load(): Promise<void> {
  const request = ++loadSequence;
  const token = getToken();
  const query = { group: group.value, type: type.value, keyword: keyword.value, retention: retention.value, sort: sort.value, page: page.value, pageSize: pageSize.value };
  loading.value = true;
  try {
    const result = await workApi.list(query);
    if (request !== loadSequence || token !== getToken()) return;
    total.value = result.total;
    const lastPage = Math.max(1, Math.ceil(result.total / query.pageSize));
    if (page.value > lastPage) { page.value = lastPage; return; }
    works.value = result.list;
    contentKey.value = JSON.stringify(query);
  } catch (e) {
    if (request === loadSequence && token === getToken()) toast.error(errorMessage(e));
  } finally {
    if (request === loadSequence) loading.value = false;
  }
}
useReturnRefresh(() => load());
onMounted(() => {
  void load();
  void library.refreshWorkGroups().catch(() => undefined);
  void billingApi.membership().then((m) => { plan.value = m.plan; }).catch(() => undefined);
});
function resetPage(): void {
  if (timer) { clearTimeout(timer); timer = null; }
  if (pageViewport.value) pageViewport.value.scrollTop = 0;
  if (page.value !== 1) page.value = 1;
  else void load();
}
watch([group, type, retention, sort, pageSize], resetPage);
watch(page, () => { if (pageViewport.value) pageViewport.value.scrollTop = 0; void load(); });
let timer: ReturnType<typeof setTimeout> | null = null;
watch(keyword, () => { if (timer) clearTimeout(timer); timer = setTimeout(resetPage, 300); });
onBeforeUnmount(() => { loadSequence++; if (timer) clearTimeout(timer); });

function expiringSoon(w: Work): boolean {
  return !w.permanent && !!w.expiresAt && new Date(w.expiresAt).getTime() - Date.now() < 3 * 86_400_000;
}

async function move(w: Work): Promise<void> {
  if (await actions.move(w)) { await load(); await library.refreshWorkGroups(); }
}
async function extend(w: Work): Promise<void> {
  menuFor.value = null;
  if (await actions.extend(w)) await load();
}
async function remove(): Promise<void> {
  const removed = await actions.confirmDeletion();
  if (!removed) return;
  loadSequence++;
  works.value = works.value.filter(w => w.id !== removed.id);
  total.value = Math.max(0, total.value - 1);
  if (preview.value?.id === removed.id) preview.value = null;
  await load();
  void library.refreshWorkGroups().catch(() => undefined);
}
function saved(work: Work): void {
  if (type.value !== work.workType) type.value = work.workType;
  else resetPage();
  void library.refreshWorkGroups().catch(() => undefined);
}
function recoveryLink(): void {
  void router.push({ path: "/works/recovery", query: group.value ? { group: group.value } : {} });
}
</script>

<template>
  <div class="page library-page" @click="menuFor = null">
    <ContentTransition class="works-heading" :view-key="group ?? 'all'" preserve><PageHeader :title="title" description="保存选定的创作成果，随时预览、导出或再次使用。" /></ContentTransition>
    <div ref="pageViewport" class="library-content" role="region" aria-label="作品内容" tabindex="0">
    <PendingWorkResults :group="group" :keyword="keyword" @saved="saved" />
    <h2 class="saved-heading">已保存作品</h2>
      <div class="tools">
        <label class="search"><VIcon name="search" /><input v-model="keyword" placeholder="搜索作品名称或关联项目" aria-label="搜索作品" /></label>
        <div class="filter"><span>保存状态</span>
          <select v-model="retention" aria-label="保存状态"><option value="ALL">全部</option><option value="LIMITED">限期保留</option><option value="EXPIRING">即将到期</option><option value="PERMANENT">永久保存</option></select>
          <select v-model="sort" aria-label="排序"><option value="SAVED">创建时间</option><option value="EXPIRES">到期时间</option></select></div>
        <button type="button" class="link-btn rec" @click="recoveryLink"><VIcon name="clock" />恢复区</button>
        <button type="button" class="vbtn" :aria-label="view === 'grid' ? '切换为列表' : '切换为网格'" @click="view = view === 'grid' ? 'list' : 'grid'"><VIcon :name="view === 'grid' ? 'grid' : 'list'" /></button>
      </div>
    <div class="tabs" role="tablist">
      <button v-for="t in TYPES" :key="t.key" type="button" role="tab" :aria-selected="type === t.key" :class="{ on: type === t.key }" @click="type = t.key">{{ t.label }}</button>
    </div>
    <ContentTransition :view-key="`${contentKey}:${view}`" :pending="loading && !works.length">
      <div v-if="loading && !works.length" class="skeleton" style="height: 520px" />
    <div v-else-if="!works.length" class="empty card">还没有保存的{{ TYPES.find((t) => t.key === type)?.label }}作品。在工作台选中满意的结果后点击“保存到作品库”。</div>
    <div v-else :class="view">
      <article v-for="w in works" :key="w.id" class="work card">
        <div class="thumb" @click="router.push(`/works/${w.id}`)">
          <video v-if="w.workType === 'VIDEO' && w.previewUrl" :src="w.previewUrl + '#t=0.5'" preload="metadata" muted />
          <img v-else-if="w.workType === 'IMAGE' && w.previewUrl" :src="w.previewUrl" :alt="w.title" />
          <div v-else-if="w.workType === 'AUDIO'" class="audio-preview" @click.stop><VIcon name="volume" :size="32" /><audio v-if="w.previewUrl" :src="w.previewUrl" :aria-label="`试听 ${w.title}`" controls preload="none" /><span v-else class="muted">音频暂不可用</span></div>
          <p v-else class="txt">{{ w.textContent }}</p>
          <span v-if="w.durationMs" class="dur">{{ duration(w.durationMs) }}</span>
          <span v-if="w.isDev" class="dev">开发模拟</span>
        </div>
        <div class="info">
          <div class="tr"><strong class="ellipsis">{{ w.title }}</strong>
            <span class="mw"><button type="button" class="more" :aria-label="`${w.title} 更多操作`" @click.stop="menuFor = menuFor === w.id ? null : w.id"><VIcon name="more" :stroke="3" /></button>
              <div v-if="menuFor === w.id" class="menu card" @click.stop>
                <button v-if="!w.permanent" type="button" @click="extend(w)"><VIcon name="clock" />延长保留</button>
                <button type="button" @click="router.push(`/works/${w.id}`)"><VIcon name="file" />查看详情</button>
              </div></span></div>
          <div class="muted src ellipsis">来自：{{ w.sourceGroupName }}<template v-if="w.projectTitle"> · {{ w.projectTitle }}</template></div>
          <template v-if="w.permanent"><div class="perm"><VIcon name="sparkle" />永久保存</div><div class="meta muted"><span>保存时间</span>{{ dateOnly(w.savedAt) }}</div></template>
          <template v-else-if="expiringSoon(w)"><div class="soon"><VIcon name="clock" />即将到期</div>
            <div class="meta muted"><span>保存时间</span>{{ dateOnly(w.savedAt) }}<span class="gap">到期时间</span>{{ dateOnly(w.expiresAt) }}</div></template>
          <template v-else><div class="meta muted"><VIcon name="calendar" :size="16" /><span>保存时间</span>{{ dateOnly(w.savedAt) }}</div>
            <div class="meta muted"><VIcon name="clock" :size="16" /><span>到期时间</span>{{ dateOnly(w.expiresAt) }}</div></template>
          <div class="acts">
            <button type="button" class="btn" @click="w.workType === 'TEXT' ? (preview = w) : router.push(`/works/${w.id}`)"><VIcon name="eye" />预览</button>
            <button type="button" class="btn" @click="actions.download(w)"><VIcon name="download" />导出</button>
            <button v-if="w.workType !== 'TEXT'" type="button" class="btn" @click="move(w)"><VIcon name="folder" />移入素材库</button>
            <button type="button" class="btn danger delete-work" :disabled="deleting" :aria-label="`删除作品：${w.title}`" @click.stop="menuFor = null; actions.requestDeletion(w)"><VIcon name="trash" />删除</button>
          </div>
        </div>
      </article>
    </div>
    </ContentTransition>
    <CollectionPagination v-model="page" v-model:page-size="pageSize" class="work-pagination" :total="total" :loading="loading" label="作品库分页" />
    <div class="note"><VIcon name="volume" />{{ retentionNote }}</div>
    </div>
    <ModalDialog :open="!!deletionTarget" title="删除作品" @close="actions.closeDeletion">
      <p>确定删除“{{ deletionTarget?.title }}”？删除后不再显示在作品库，也无法在恢复区找回。原始素材和进行中任务正在使用的文件不受影响。</p>
      <p v-if="deletionError" class="delete-error" role="alert">{{ deletionError }}</p>
      <template #footer><button type="button" class="btn" :disabled="deleting" @click="actions.closeDeletion">取消</button><button type="button" class="btn danger" :disabled="deleting" @click="remove">{{ deleting ? '删除中…' : '确认删除' }}</button></template>
    </ModalDialog>
    <ModalDialog :open="!!preview" :title="preview?.title ?? ''" :width="640" @close="preview = null">
      <pre class="pre">{{ preview?.textContent }}</pre>
    </ModalDialog>
  </div>
</template>

<style scoped>
.works-heading { flex: none; }
.work-pagination { margin-top: 16px; }
.saved-heading { margin: 0 0 16px; font-size: 18px; }
.delete-error { color: var(--danger); }
.tools { display: flex; flex-wrap: wrap; gap: 10px; align-items: center; margin-bottom: 18px; }
.search { display: flex; align-items: center; gap: 8px; height: 50px; padding: 0 14px; width: 288px; border: 1px solid var(--border); border-radius: 10px; background: var(--surface); color: var(--muted); }
.search input { flex: 1; border: 0; outline: none; font-size: 15px; min-width: 0; }
.filter { display: flex; align-items: center; gap: 8px; height: 50px; padding: 0 8px 0 14px; border: 1px solid var(--border); border-radius: 10px; background: var(--surface); }
.filter select { height: 38px; border: 1px solid var(--border); border-radius: 8px; padding: 0 8px; background: var(--surface); min-width: 100px; }
.rec { display: inline-flex; gap: 6px; align-items: center; color: var(--text); font-weight: 600; }
.vbtn { width: 56px; height: 56px; border-radius: 10px; border: 0; background: var(--primary-soft); color: var(--primary-text); display: grid; place-items: center; }
.tabs { display: flex; gap: 34px; margin-bottom: 14px; }
.tabs button { border: 0; background: none; font-size: 18px; padding: 4px 8px 8px; color: var(--text-2); border-bottom: 3px solid transparent; }
.tabs button.on { color: var(--primary-text); font-weight: 700; border-color: var(--primary); }
.grid { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 14px; }
.list { display: flex; flex-direction: column; gap: 10px; }
.list .work { display: flex; }
.list .thumb { width: 240px; height: 150px; flex: none; }
.list .info { flex: 1; }
.work { min-width: 0; padding: 14px; box-shadow: none; }
.thumb { position: relative; height: 172px; border-radius: 10px; overflow: hidden; background: var(--surface-muted); cursor: pointer; }
.thumb video, .thumb img { width: 100%; height: 100%; object-fit: cover; display: block; }
.audio-preview { display: flex; flex-direction: column; gap: 16px; align-items: center; justify-content: center; width: 100%; height: 100%; padding: 16px; color: var(--text-2); }
.audio-preview audio { width: 100%; max-width: 320px; height: 40px; }
.txt { margin: 0; padding: 14px; font-size: 13px; line-height: 1.6; color: var(--text-2); white-space: pre-wrap; }
.dur { position: absolute; right: 8px; bottom: 8px; background: rgba(0, 0, 0, .55); color: #fff; font-size: 12.5px; padding: 1px 7px; border-radius: 5px; }
.dev { position: absolute; left: 8px; top: 8px; background: var(--surface-overlay); font-size: 12px; padding: 1px 7px; border-radius: 5px; color: var(--warning); }
.info { min-width: 0; padding-top: 12px; display: flex; flex-direction: column; gap: 8px; }
.tr { display: flex; align-items: center; gap: 8px; font-size: 17px; }
.tr strong { flex: 1; }
.mw { position: relative; }
.more { border: 0; background: none; padding: 2px 4px; color: var(--text-2); }
.menu { position: absolute; right: 0; top: 28px; z-index: 5; padding: 6px; min-width: 140px; display: flex; flex-direction: column; }
.menu button { display: flex; gap: 8px; align-items: center; height: 36px; padding: 0 10px; border: 0; background: none; border-radius: 8px; text-align: left; }
.menu button:hover { background: var(--bg-mint); }
.menu .danger { color: var(--danger); }
.src { font-size: 14px; }
.meta { display: flex; align-items: center; gap: 8px; font-size: 14px; }
.meta span { margin-right: 6px; }
.meta .gap { margin-left: 14px; }
.perm, .soon { display: flex; align-items: center; gap: 6px; font-weight: 600; }
.perm { color: var(--primary-text); }
.soon { color: var(--warning); }
.acts { display: flex; flex-wrap: wrap; gap: 8px; margin-top: 4px; }
.acts .btn { flex: 1; white-space: nowrap; padding-inline: 10px; }
.acts .btn { height: 42px; }
.note { display: flex; align-items: center; gap: 10px; margin-top: 14px; padding: 12px 18px; border-radius: 10px; background: var(--bg-mint); color: var(--text-2); }
.empty { padding: 60px; text-align: center; color: var(--muted); box-shadow: none; }
.pre { white-space: pre-wrap; font-family: inherit; line-height: 1.7; margin: 0; }
@media (max-width: 1200px) { .grid { grid-template-columns: repeat(2, minmax(0, 1fr)); } }
@media (max-width: 750px) { .grid { grid-template-columns: 1fr; }.list .thumb { width: 180px; }.tabs { gap: 12px; } }
</style>
