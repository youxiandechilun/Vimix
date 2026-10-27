<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import { workApi, workbenchApi } from "@/api/modules";
import { errorMessage, getToken } from "@/api/http";
import { useReturnRefresh } from "@/composables/useReturnRefresh";
import { usePageSize } from "@/composables/usePageSize";
import { useToast } from "@/stores/toast";
import { useLibrary } from "@/stores/library";
import { useSession } from "@/stores/session";
import PageHeader from "@/components/common/PageHeader.vue";
import ContentTransition from "@/components/common/ContentTransition.vue";
import CollectionPagination from "@/components/common/CollectionPagination.vue";
import VIcon from "@/components/common/VIcon.vue";
import ModalDialog from "@/components/common/ModalDialog.vue";
import type { PendingWorkCandidate } from "@/types/content";
import { dateTime } from "@/utils/format";
import "@/styles/library.css";

const route = useRoute(), router = useRouter(), toast = useToast(), library = useLibrary(), session = useSession();
const rows = ref<PendingWorkCandidate[]>([]), total = ref(0), page = ref(1), kind = ref(""), keyword = ref("");
const pageSize = usePageSize("vimix.pending.pageSize");
const loading = ref(false), error = ref(""), saving = ref<number[]>([]), preview = ref<PendingWorkCandidate | null>(null);
const selected = ref<number[]>([]), deleteOpen = ref(false), deleting = ref(false), deleteError = ref("");
const labels = { IMAGE: "图片", VIDEO: "视频", AUDIO: "音频", TEXT: "文案" };
const selectable = computed(() => rows.value.filter(row => row.canDiscard && !saving.value.includes(row.id)).map(row => row.id));
const allSelected = computed(() => selectable.value.length > 0 && selectable.value.every(id => selected.value.includes(id)));
let request = 0, contextVersion = 0, active = true, deleteToken: string | null = null;
let cacheToken = getToken();
const visible = () => active && route.path === "/works/pending";
function invalidate(): void {
  request++; contextVersion++;
  rows.value = []; total.value = 0; selected.value = []; preview.value = null;
  deleteOpen.value = false; deleting.value = false; deleteError.value = ""; deleteToken = null;
  saving.value = []; loading.value = false; error.value = "";
}
async function load(): Promise<void> {
  const token = getToken();
  if (cacheToken !== token) { invalidate(); cacheToken = token; }
  if (!visible() || !token) return;
  const version = ++request;
  const current = () => visible() && version === request && token === getToken();
  loading.value = true; error.value = "";
  try {
    const result = await workApi.candidates({ keyword: keyword.value, type: kind.value, page: page.value, pageSize: pageSize.value });
    if (!current()) return;
    total.value = result.total;
    const last = Math.max(1, Math.ceil(result.total / pageSize.value));
    if (page.value > last) { page.value = last; return; }
    rows.value = result.list;
    selected.value = selected.value.filter(id => result.list.some(row => row.id === id && row.canDiscard));
  } catch (e) { if (current()) error.value = errorMessage(e); }
  finally { if (current()) loading.value = false; }
}
function reset(): void { selected.value = []; if (page.value !== 1) page.value = 1; else void load(); }
watch([kind, pageSize], reset);
watch(page, () => { selected.value = []; void load(); });
let timer: ReturnType<typeof setTimeout> | undefined;
watch(keyword, () => { clearTimeout(timer); timer = setTimeout(reset, 300); });
watch(() => route.path, path => { if (path !== "/works/pending") invalidate(); }, { flush: "sync" });
watch(() => session.token, () => {
  invalidate(); cacheToken = getToken();
  if (page.value !== 1) page.value = 1;
  else if (visible()) void load();
}, { flush: "sync" });
useReturnRefresh(load);
void load();
onBeforeUnmount(() => { active = false; clearTimeout(timer); invalidate(); });
function toggleAll(): void { selected.value = allSelected.value ? [] : [...selectable.value]; }
async function save(row: PendingWorkCandidate): Promise<void> {
  if (saving.value.includes(row.id) || !row.canSave || deleting.value) return;
  const token = getToken(), version = contextVersion;
  const current = () => visible() && version === contextVersion && token === getToken();
  if (!current()) return;
  saving.value = [...saving.value, row.id];
  try {
    await workbenchApi.saveCandidate(row.id);
    if (!current()) return;
    selected.value = selected.value.filter(id => id !== row.id);
    if (preview.value?.id === row.id) preview.value = null;
    toast.success("已保存到作品库");
    void library.refreshWorkGroups().catch(() => undefined);
    await load();
  } catch (e) { if (current()) toast.error(errorMessage(e)); }
  finally { if (current()) saving.value = saving.value.filter(id => id !== row.id); }
}
function openSource(row: PendingWorkCandidate): void {
  if (row.studio) {
    // 工坊来源只标记到项目，不能从图片/视频类型推断是创作工坊还是影像工坊。
    void router.push({ path: `/studio/${row.projectId}`, query: { section: "overview" } });
  } else void router.push(`/workbench/${row.projectId}`);
}
function requestDelete(): void {
  if (!visible() || !selected.value.length || deleting.value || saving.value.length) return;
  deleteToken = getToken(); deleteError.value = ""; deleteOpen.value = true;
}
function closeDelete(): void { if (!deleting.value) { deleteOpen.value = false; deleteError.value = ""; } }
async function discardSelected(): Promise<void> {
  if (!visible() || deleting.value || !selected.value.length) return;
  if (deleteToken !== getToken()) { closeDelete(); selected.value = []; void load(); return; }
  const token = deleteToken, version = contextVersion, ids = [...selected.value];
  const current = () => visible() && version === contextVersion && token === getToken();
  deleting.value = true; deleteError.value = "";
  let removed = 0; const failures: string[] = [];
  try {
    for (const id of ids) {
      if (!current()) return;
      try {
        await workbenchApi.discard(id);
        if (!current()) return;
        removed++; selected.value = selected.value.filter(value => value !== id);
      } catch (e) { if (!current()) return; failures.push(errorMessage(e)); }
    }
    if (!current()) return;
    if (removed) toast.success(`已移除 ${removed} 条待保存结果`);
    await load();
    if (!current()) return;
    if (failures.length) deleteError.value = `${failures.length} 条未能删除：${failures[0]}`;
    else deleteOpen.value = false;
  } finally { if (current()) deleting.value = false; }
}
</script>

<template>
  <div class="page library-page">
    <PageHeader title="待保存结果" description="生成的结果暂时保留在这里，保存后可在作品库查看；浏览不会延长保留期。">
      <button type="button" class="btn danger" :disabled="!selected.length || deleting || saving.length > 0" @click="requestDelete"><VIcon name="trash" :size="16" />删除<span v-if="selected.length">（{{ selected.length }}）</span></button>
    </PageHeader>
    <div class="toolbar">
      <label class="library-search"><VIcon name="search" :size="16" /><input v-model="keyword" :disabled="deleting" placeholder="搜索结果或项目" aria-label="搜索待保存结果" /></label>
      <select v-model="kind" :disabled="deleting" aria-label="待保存结果类型"><option value="">全部类型</option><option v-for="(label, value) in labels" :key="value" :value="value">{{ label }}</option></select>
      <button type="button" class="btn" :disabled="loading || deleting" @click="load"><VIcon name="refresh" :size="16" />刷新</button>
      <span class="muted">可选择当前页结果</span>
    </div>
    <div class="library-content table-scroll" role="region" aria-label="待保存结果列表" tabindex="0">
      <ContentTransition :view-key="`${kind}:${page}:${pageSize}`" :pending="loading" preserve>
      <p v-if="error" class="error" role="alert">{{ error }} <button type="button" class="link-btn" @click="load">重试</button></p>
      <p v-else-if="loading && !rows.length" class="empty">正在读取临时结果…</p>
      <p v-else-if="!rows.length" class="empty">暂无待保存结果。已保存的结果可在作品库查看。</p>
      <table v-else>
        <thead><tr><th><input type="checkbox" :checked="allSelected" :disabled="!selectable.length || deleting" aria-label="选择当前页全部可删除结果" @change="toggleAll" /></th><th>结果</th><th>类型</th><th>关联项目</th><th>生成时间</th><th>保留至</th><th>操作</th></tr></thead>
        <tbody><tr v-for="row in rows" :key="row.id">
          <td><input v-model="selected" type="checkbox" :value="row.id" :disabled="!row.canDiscard || deleting || saving.includes(row.id)" :aria-label="`选择 ${row.title}`" :title="row.discardUnavailableReason ?? undefined" /></td>
          <td><button type="button" class="result-title" :disabled="!row.previewUrl && row.kind !== 'TEXT'" @click="preview = row">{{ row.title }}</button><small v-if="row.isDev" class="muted">开发模拟</small></td>
          <td>{{ labels[row.kind] }}</td><td>{{ row.projectTitle }}<template v-if="row.shotNo"> · 镜头 {{ row.shotNo }}</template></td><td>{{ dateTime(row.generatedAt) }}</td><td>{{ dateTime(row.expiresAt) }}</td>
          <td><div class="row-actions"><button type="button" class="btn sm" :disabled="saving.includes(row.id) || !row.canSave || deleting" :title="row.unavailableReason ?? undefined" @click="save(row)">{{ saving.includes(row.id) ? '保存中…' : '保存到作品库' }}</button><button type="button" class="btn sm" :disabled="deleting" @click="openSource(row)">{{ row.studio ? '来源项目' : '原会话' }}</button></div><small v-if="!row.canDiscard" class="muted">{{ row.discardUnavailableReason }}</small></td>
        </tr></tbody>
      </table>
      </ContentTransition>
    </div>
    <CollectionPagination v-model="page" v-model:page-size="pageSize" :total="total" :loading="loading || deleting" label="待保存结果分页" />
    <ModalDialog :open="!!preview" :title="preview?.title ?? '预览临时结果'" :width="840" @close="preview = null"><div v-if="preview" class="pending-full"><img v-if="preview.kind === 'IMAGE' && preview.previewUrl" :src="preview.previewUrl" :alt="preview.title" /><video v-else-if="preview.kind === 'VIDEO' && preview.previewUrl" :src="preview.previewUrl" controls /><audio v-else-if="preview.kind === 'AUDIO' && preview.previewUrl" :src="preview.previewUrl" controls /><pre v-else>{{ preview.textContent }}</pre></div></ModalDialog>
    <ModalDialog :open="deleteOpen" title="删除待保存结果" @close="closeDelete">
      <p>确定删除选中的 {{ selected.length }} 条待保存结果？删除后从待保存结果中移除，原保留期限不变；工坊结果目前无法在工坊内找回。</p>
      <p v-if="deleteError" class="error" role="alert">{{ deleteError }}</p>
      <template #footer><button type="button" class="btn" :disabled="deleting" @click="closeDelete">取消</button><button type="button" class="btn danger" :disabled="deleting || !selected.length" @click="discardSelected">{{ deleting ? '删除中…' : '确认删除' }}</button></template>
    </ModalDialog>
  </div>
</template>

<style scoped>
.toolbar { display: flex; align-items: center; flex-wrap: wrap; gap: 10px; padding: 0 0 16px; font-size: 13px; }
.toolbar select { height: 38px; padding: 0 10px; border: 1px solid var(--border); border-radius: 9px; background: var(--surface); color: var(--text); }
.table-scroll { overflow: auto; }
table { width: 100%; min-width: 960px; border-collapse: collapse; text-align: left; font-size: 13px; }
th, td { padding: 13px 10px; border-bottom: 1px solid var(--border); vertical-align: middle; }
th { color: var(--muted); font-weight: 500; white-space: nowrap; }
th:first-child, td:first-child { width: 42px; text-align: center; }
td small { display: block; margin-top: 4px; }
.result-title { max-width: 220px; padding: 0; border: 0; background: none; color: var(--primary-text); text-align: left; overflow-wrap: anywhere; }
.row-actions { display: flex; gap: 6px; white-space: nowrap; }
.empty { padding: 50px; text-align: center; color: var(--muted); }
.error { color: var(--danger); }
.pending-full img, .pending-full video { display: block; width: 100%; max-height: 65vh; object-fit: contain; }
.pending-full audio { width: 100%; }.pending-full pre { white-space: pre-wrap; }
</style>
