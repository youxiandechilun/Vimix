<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import { ApiError, errorMessage, getToken } from "@/api/http";
import { workbenchApi } from "@/api/modules";
import { usePageSize } from "@/composables/usePageSize";
import { useReturnRefresh } from "@/composables/useReturnRefresh";
import { useLibrary } from "@/stores/library";
import { useSession } from "@/stores/session";
import { useToast } from "@/stores/toast";
import type { Project } from "@/types/content";
import { dateTime } from "@/utils/format";
import PageHeader from "@/components/common/PageHeader.vue";
import ContentTransition from "@/components/common/ContentTransition.vue";
import CollectionPagination from "@/components/common/CollectionPagination.vue";
import ModalDialog from "@/components/common/ModalDialog.vue";
import VIcon from "@/components/common/VIcon.vue";
import "@/styles/library.css";

const route = useRoute(), router = useRouter(), library = useLibrary(), session = useSession(), toast = useToast();
const rows = ref<Project[]>([]), total = ref(0), page = ref(1), archived = ref(false), keyword = ref("");
const pageSize = usePageSize("vimix.studio.projects.pageSize");
const loading = ref(false), error = ref(""), actionError = ref(""), busy = ref(false), creationUncertain = ref(false);
const dialog = ref<"create" | "rename" | "delete" | null>(null), target = ref<Project | null>(null);
const selected = ref(new Set<number>()), deleteTargets = ref<Project[]>([]);
const deleteFailures = ref<{ id: number; title: string; reason: string }[]>([]), deleteUncertain = ref(false);
const title = ref(""), destination = ref<"creative" | "media">("creative");
let sequence = 0, contextVersion = 0, active = true, searchTimer: ReturnType<typeof setTimeout> | undefined;
let abort: AbortController | null = null;
const visible = () => active && route.path === "/studio/projects";
const actionCurrent = (version: number, token: string | null) => visible() && contextVersion === version && token === getToken();
const pageTitle = computed(() => archived.value ? "已归档项目" : "项目管理");
const allSelected = computed(() => rows.value.length > 0 && rows.value.every(row => selected.value.has(row.id)));
const someSelected = computed(() => selected.value.size > 0 && !allSelected.value);
function invalidate(): void {
  sequence++; contextVersion++; abort?.abort(); rows.value = []; total.value = 0; loading.value = false; error.value = "";
  busy.value = false; dialog.value = null; target.value = null; actionError.value = ""; creationUncertain.value = false;
  selected.value = new Set(); deleteTargets.value = []; deleteFailures.value = []; deleteUncertain.value = false;
}
async function load(): Promise<void> {
  if (!visible() || !getToken()) return;
  abort?.abort(); abort = new AbortController();
  const signal = abort.signal, request = ++sequence, token = getToken();
  const current = () => visible() && !signal.aborted && request === sequence && token === getToken();
  loading.value = true; error.value = "";
  try {
    const result = await workbenchApi.manageProjects(keyword.value.trim(), archived.value, page.value, pageSize.value, signal);
    if (!current()) return;
    total.value = result.total;
    const last = Math.max(1, Math.ceil(result.total / pageSize.value));
    if (page.value > last) { page.value = last; return; }
    rows.value = result.list;
    selected.value = new Set([...selected.value].filter(id => result.list.some(row => row.id === id)));
  } catch (cause) { if (current()) { rows.value = []; total.value = 0; error.value = errorMessage(cause); } }
  finally { if (current()) loading.value = false; }
}
function reset(): void { selected.value = new Set(); if (page.value !== 1) page.value = 1; else void load(); }
watch([archived, pageSize], reset);
watch(page, () => { selected.value = new Set(); void load(); });
watch(keyword, () => { selected.value = new Set(); sequence++; abort?.abort(); loading.value = false; clearTimeout(searchTimer); searchTimer = setTimeout(reset, 300); });
watch(() => session.token, () => { invalidate(); if (page.value !== 1) page.value = 1; else void load(); }, { flush: "sync" });
watch(() => route.path, path => { if (path !== "/studio/projects") invalidate(); }, { flush: "sync" });
useReturnRefresh(load);
void load();
onBeforeUnmount(() => { active = false; clearTimeout(searchTimer); invalidate(); });
function openCreate(): void { if (busy.value) return; title.value = ""; destination.value = "creative"; actionError.value = ""; creationUncertain.value = false; dialog.value = "create"; }
function openRename(row: Project): void { if (busy.value) return; target.value = row; title.value = row.title; actionError.value = ""; dialog.value = "rename"; }
function toggle(id: number): void { const next = new Set(selected.value); next.has(id) ? next.delete(id) : next.add(id); selected.value = next; }
function toggleAll(): void { selected.value = allSelected.value ? new Set() : new Set(rows.value.map(row => row.id)); }
function openDelete(items: Project[]): void {
  if (busy.value || loading.value || !items.length) return;
  deleteTargets.value = [...items]; deleteFailures.value = []; deleteUncertain.value = false; actionError.value = ""; dialog.value = "delete";
}
function closeDialog(): void { if (!busy.value) { const reload = creationUncertain.value || deleteUncertain.value; dialog.value = null; target.value = null; actionError.value = ""; creationUncertain.value = false; deleteTargets.value = []; deleteFailures.value = []; deleteUncertain.value = false; if (reload) { selected.value = new Set(); void load(); } } }
async function refreshLibrary(): Promise<void> { try { await library.refresh(); } catch { /* The action succeeded; the page remains the authoritative list. */ } }
async function deleteProjects(): Promise<void> {
  if (busy.value || deleteUncertain.value || !deleteTargets.value.length) return;
  const token = getToken(), version = contextVersion, items = [...deleteTargets.value];
  if (!actionCurrent(version, token)) return;
  busy.value = true; deleteFailures.value = []; actionError.value = "";
  let removed = 0; const failed: typeof deleteFailures.value = [];
  try {
    for (const item of items) {
      if (!actionCurrent(version, token)) return;
      try {
        await workbenchApi.remove(item.id);
        if (!actionCurrent(version, token)) return;
        removed++;
        library.studioProjects = library.studioProjects.filter(row => row.id !== item.id);
        library.projects = library.projects.filter(row => row.id !== item.id);
        deleteTargets.value = deleteTargets.value.filter(row => row.id !== item.id);
        const next = new Set(selected.value); next.delete(item.id); selected.value = next;
      } catch (cause) {
        if (!actionCurrent(version, token)) return;
        const unknown = !(cause instanceof ApiError) || cause.status === 0 || cause.status >= 500 || cause.code === "BAD_RESPONSE";
        if (unknown) {
          deleteUncertain.value = true;
          actionError.value = `“${item.title}”的删除结果暂未确认，后续项目未继续删除。请关闭弹窗并刷新列表核实后再操作。`;
          break;
        }
        failed.push({ id: item.id, title: item.title, reason: errorMessage(cause) });
      }
    }
    if (!actionCurrent(version, token)) return;
    deleteFailures.value = failed;
    if (removed) { toast.success(`已删除 ${removed} 个项目`); void refreshLibrary(); }
    if (deleteUncertain.value) return;
    if (failed.length) {
      deleteTargets.value = deleteTargets.value.filter(row => failed.some(item => item.id === row.id));
      await load();
    } else {
      dialog.value = null; deleteTargets.value = []; selected.value = new Set();
      await load();
    }
  } finally { if (actionCurrent(version, token)) busy.value = false; }
}
async function submit(): Promise<void> {
  if (busy.value || !dialog.value || creationUncertain.value) return;
  if (dialog.value === "delete") { await deleteProjects(); return; }
  const name = title.value.trim(), action = dialog.value, item = target.value, token = getToken(), version = contextVersion;
  if (!name || name.length > 100) { actionError.value = "请输入 1–100 字的项目名称。"; return; }
  if (action !== "create" && !item) return;
  busy.value = true; actionError.value = "";
  try {
    if (action === "create") {
      const result = await workbenchApi.create({ creatorId: null, mode: "SAME_STYLE", replaceMode: "NONE", title: name, workspace: "STUDIO" });
      if (!actionCurrent(version, token)) return;
      const section = destination.value;
      dialog.value = null;
      void refreshLibrary();
      await router.push({ path: `/studio/${result.project.id}`, query: { section, tab: section === "media" ? "image" : "write" } });
      return;
    }
    await workbenchApi.renameProject(item!.id, name);
    if (!actionCurrent(version, token)) return;
    dialog.value = null; target.value = null;
    toast.success("项目名称已更新");
    void refreshLibrary(); await load();
  } catch (cause) {
    if (!actionCurrent(version, token)) return;
    const uncertain = action === "create" && (!(cause instanceof ApiError) || cause.status === 0 || cause.status >= 500 || cause.code === "BAD_RESPONSE");
    creationUncertain.value = uncertain;
    actionError.value = uncertain ? "创建结果暂未确认，请先关闭弹窗并刷新项目列表，确认后再操作，避免重复创建。" : errorMessage(cause);
  } finally { if (actionCurrent(version, token)) busy.value = false; }
}
async function changeArchive(row: Project): Promise<void> {
  if (busy.value || dialog.value) return;
  const token = getToken(), version = contextVersion, willArchive = !archived.value;
  busy.value = true; actionError.value = "";
  try {
    await workbenchApi.archive(row.id, willArchive);
    if (!actionCurrent(version, token)) return;
    toast.success(willArchive ? "项目已归档，可在已归档项目中恢复" : "项目已恢复");
    void refreshLibrary(); await load();
  } catch (cause) { if (actionCurrent(version, token)) toast.error(errorMessage(cause)); }
  finally { if (actionCurrent(version, token)) busy.value = false; }
}
</script>

<template>
  <div class="page library-page project-management">
    <PageHeader :title="pageTitle">
      <button type="button" class="btn danger" :disabled="busy || loading || !selected.size" @click="openDelete(rows.filter(row => selected.has(row.id)))"><VIcon name="trash" :size="16" />批量删除<span v-if="selected.size">（{{ selected.size }}）</span></button>
      <button type="button" class="btn primary" :disabled="busy" @click="openCreate"><VIcon name="plus" :size="16" />新建项目</button>
    </PageHeader>
    <div class="library-toolbar">
      <div class="library-filters" role="group" aria-label="项目状态"><button type="button" :class="{ active: !archived }" :aria-pressed="!archived" :disabled="busy" @click="archived = false">未归档</button><button type="button" :class="{ active: archived }" :aria-pressed="archived" :disabled="busy" @click="archived = true">已归档</button></div>
      <label class="library-search"><VIcon name="search" :size="16" /><input v-model="keyword" :disabled="busy" aria-label="搜索项目名称" placeholder="搜索项目名称" /></label>
      <button type="button" class="btn" :disabled="loading || busy" @click="load"><VIcon name="refresh" :size="16" />刷新</button>
    </div>
    <div class="library-summary"><span>共 {{ total }} 个项目<span v-if="selected.size">，已选择 {{ selected.size }} 个（当前页）</span></span></div>
    <div class="library-content projects-scroll" role="region" aria-label="项目列表" tabindex="0" :aria-busy="loading">
      <ContentTransition :view-key="`${archived}:${page}:${pageSize}`" :pending="loading" preserve>
      <p v-if="error" class="error" role="alert">{{ error }} <button type="button" class="btn sm" @click="load">重试</button></p>
      <p v-else-if="loading && !rows.length" class="empty" role="status">正在读取项目…</p>
      <p v-else-if="!rows.length" class="empty">{{ keyword ? '没有找到匹配的项目。' : archived ? '暂无已归档项目。' : '还没有项目，创建一个开始创作。' }}</p>
      <table v-else>
        <thead><tr><th class="select-cell"><input type="checkbox" aria-label="选择当前页全部项目" :checked="allSelected" :indeterminate="someSelected" :disabled="busy || loading || !rows.length" @change="toggleAll" /></th><th>项目名称</th><th>关联博主</th><th>创建时间</th><th>最近更新</th><th>操作</th></tr></thead>
        <tbody><tr v-for="row in rows" :key="row.id">
          <td class="select-cell"><input type="checkbox" :aria-label="`选择项目：${row.title}`" :checked="selected.has(row.id)" :disabled="busy || loading" @change="toggle(row.id)" /></td>
          <td class="project-name"><strong>{{ row.title || '未命名项目' }}</strong><small>项目 #{{ row.id }}</small></td>
          <td>{{ library.creator(row.creatorId)?.nickname || (row.creatorId ? `博主 #${row.creatorId}` : '未关联') }}</td>
          <td>{{ dateTime(row.createdAt) }}</td><td>{{ dateTime(row.updatedAt) }}</td>
          <td><div class="row-actions">
            <template v-if="!archived"><RouterLink v-if="row.workspace === 'WORKBENCH'" class="btn sm" :to="`/workbench/${row.id}`">打开工作台</RouterLink><template v-else><RouterLink class="btn sm" :to="{ path: `/studio/${row.id}`, query: { section: 'creative', tab: 'script' } }">创作工坊</RouterLink><RouterLink class="btn sm" :to="{ path: `/studio/${row.id}`, query: { section: 'media', tab: 'image' } }">影像工坊</RouterLink></template><button type="button" class="btn sm" :disabled="busy" :aria-label="`重命名项目：${row.title}`" @click="openRename(row)">重命名</button></template>
            <button type="button" class="btn sm" :disabled="busy" :aria-label="`${archived ? '恢复' : '归档'}项目：${row.title}`" @click="changeArchive(row)">{{ archived ? '恢复' : '归档' }}</button>
            <button type="button" class="btn danger sm" :disabled="busy || loading" :aria-label="`删除项目：${row.title}`" @click="openDelete([row])">删除</button>
          </div></td>
        </tr></tbody>
      </table>
      </ContentTransition>
    </div>
    <CollectionPagination v-model="page" v-model:page-size="pageSize" :total="total" :loading="loading || busy" label="项目管理分页" />
    <ModalDialog :open="dialog !== null" :title="dialog === 'create' ? '新建项目' : dialog === 'rename' ? '重命名项目' : '删除项目'" :width="480" @close="closeDialog">
      <form v-if="dialog === 'create' || dialog === 'rename'" id="project-title-form" @submit.prevent="submit">
        <label class="field"><span>项目名称</span><input v-model="title" class="input" maxlength="100" required :disabled="busy" placeholder="输入项目名称" /></label>
        <fieldset v-if="dialog === 'create'" class="destination"><legend>创建后进入</legend><label><input v-model="destination" type="radio" value="creative" :disabled="busy" />创作工坊</label><label><input v-model="destination" type="radio" value="media" :disabled="busy" />影像工坊</label></fieldset>
      </form>
      <div v-else-if="dialog === 'delete'" class="delete-copy">
        <p>确定永久删除以下 {{ deleteTargets.length }} 个项目？</p>
        <ul class="delete-targets"><li v-for="item in deleteTargets" :key="item.id">{{ item.title || '未命名项目' }}（#{{ item.id }}）</li></ul>
        <p>创作空间项目、工坊草稿与 AI 结果、创作方案、画布与音轨设置以及项目选用关系将被删除，无法恢复。删除后未保存的结果无法在待保存目录查看或保存，请先将需要的结果保存到作品库。</p>
        <p>素材库原素材、已保存作品、任务和账单保留。项目有进行中的任务时无法删除。</p>
        <ul v-if="deleteFailures.length" class="error"><li v-for="failure in deleteFailures" :key="failure.id">{{ failure.title }}（#{{ failure.id }}）：{{ failure.reason }}</li></ul>
      </div>
      <p v-if="actionError" class="error" role="alert">{{ actionError }}</p>
      <template #footer><button type="button" class="btn" :disabled="busy" @click="closeDialog">{{ creationUncertain || deleteUncertain ? '关闭并刷新' : '取消' }}</button><button type="button" class="btn" :class="dialog === 'delete' ? 'danger' : 'primary'" :disabled="busy || creationUncertain || deleteUncertain || dialog === 'delete' && !deleteTargets.length" @click="submit">{{ busy ? '处理中…' : dialog === 'delete' ? deleteFailures.length ? '重试未删除项目' : '确认删除' : dialog === 'create' ? '创建项目' : '保存' }}</button></template>
    </ModalDialog>
  </div>
</template>

<style scoped>
.projects-scroll { overflow: auto; }
table { width: 100%; min-width: 850px; border-collapse: collapse; text-align: left; font-size: 13px; }
th, td { padding: 15px 12px; border-bottom: 1px solid var(--border); vertical-align: middle; }
th { color: var(--muted); font-weight: 500; white-space: nowrap; }
th.select-cell, td.select-cell { width: 42px; text-align: center; }
th:nth-child(2) { width: 27%; } th:last-child { width: 360px; }
.project-name strong { display: block; font-weight: 500; overflow-wrap: anywhere; }
.project-name small { display: block; color: var(--muted); margin-top: 5px; }
.row-actions { display: flex; gap: 6px; flex-wrap: wrap; }
.empty { padding: 60px 20px; text-align: center; color: var(--muted); }
.error { color: var(--danger); line-height: 1.6; }
.field { display: flex; flex-direction: column; gap: 8px; font-size: 13px; }
.destination { display: flex; gap: 20px; border: 0; padding: 0; margin: 20px 0 0; font-size: 13px; }
.destination legend { color: var(--muted); margin-bottom: 10px; }.destination label { display: flex; align-items: center; gap: 6px; }
.delete-copy { line-height: 1.8; color: var(--text-2); font-size: 13px; }
.delete-targets { max-height: 180px; overflow: auto; padding-left: 22px; overflow-wrap: anywhere; }
</style>
