<script setup lang="ts">
import LazyVideoThumbnail from "@/components/common/LazyVideoThumbnail.vue";
import ContentTransition from "@/components/common/ContentTransition.vue";
import { computed, onBeforeUnmount, onDeactivated, onMounted, ref, watch } from "vue";
import { useReturnRefresh } from "@/composables/useReturnRefresh";
import { useRoute, useRouter } from "vue-router";
import PageHeader from "@/components/common/PageHeader.vue";
import LibraryEmpty from "@/components/common/LibraryEmpty.vue";
import VIcon from "@/components/common/VIcon.vue";
import CollectionLayoutSwitch from "@/components/common/CollectionLayoutSwitch.vue";
import CollectionPagination from "@/components/common/CollectionPagination.vue";
import { useCollectionLayout } from "@/composables/useCollectionLayout";
import { usePageSize } from "@/composables/usePageSize";
import ModalDialog from "@/components/common/ModalDialog.vue";
import { assetApi, workbenchApi } from "@/api/modules";
import { errorMessage, getToken } from "@/api/http";
import { useLibrary } from "@/stores/library";
import { useToast } from "@/stores/toast";
import type { Asset, ProfileView } from "@/types/content";
import "@/styles/library.css";

type ProfileType = "PERSON" | "PRODUCT";
const route = useRoute();
const pagePath = route.path;
const router = useRouter();
const library = useLibrary();
const toast = useToast();
function queryType(value: unknown): ProfileType | null { return value === "PERSON" || value === "PRODUCT" ? value : null; }
const type = ref<ProfileType | null>(queryType(route.query.type));
const categories: { key: ProfileType | null; label: string; icon: string }[] = [{ key: null, label: "全部资料", icon: "folder" }, { key: "PERSON", label: "人物", icon: "user" }, { key: "PRODUCT", label: "商品", icon: "box" }];
const profiles = ref<ProfileView[]>([]);
const keyword = ref("");
const layout = useCollectionLayout("vimix.profiles.layout");
const listViewport = ref<HTMLElement | null>(null);
watch([type, layout], () => { if (listViewport.value) listViewport.value.scrollTop = 0; });
const loading = ref(false);
const loadError = ref("");
const editorOpen = ref(false);
const currentId = ref<number | null>(null);
const editType = ref<ProfileType>("PERSON");
const name = ref("");
const description = ref("");
const facts = ref("");
const items = ref<ProfileView["items"]>([]);
const saving = ref(false);
const using = ref(false);
type DeleteTarget = { id: number; name: string; type: ProfileType };
const deleteTarget = ref<DeleteTarget | null>(null);
const deleteError = ref("");
const deleting = ref(false);
let deleteToken: string | null = null;
let loadRequest = 0;
let profileRequest = 0;
const pickerOpen = ref(false);
const pickable = ref<Asset[]>([]);
const pickerType = ref<"IMAGE" | "VIDEO">("IMAGE");
const pickerPage = ref(1);
const pickerPageSize = usePageSize("vimix.assetPicker.pageSize");
const pickerTotal = ref(0);
const pickerLoading = ref(false);
const pickerError = ref("");
let pickerRequest = 0;
const shown = computed(() => profiles.value.filter((p) => (!type.value || p.profile.profileType === type.value) && (!keyword.value.trim() || `${p.profile.name} ${p.profile.description ?? ''}`.toLocaleLowerCase().includes(keyword.value.trim().toLocaleLowerCase()))));
async function load(): Promise<void> {
  const request = ++loadRequest;
  loading.value = true;
  loadError.value = "";
  try { const result = await assetApi.profiles(); if (request === loadRequest) profiles.value = result; }
  catch (e) { if (request === loadRequest) loadError.value = errorMessage(e); }
  finally { if (request === loadRequest) loading.value = false; }
}
async function openRouteProfile(): Promise<void> {
  if (route.path !== pagePath || !route.params.profileId || !route.path.startsWith("/assets/profiles")) return;
  const id = Number(route.params.profileId);
  const request = ++profileRequest;
  try {
    const profile = profiles.value.find((p) => p.profile.id === id) ?? await assetApi.profile(id);
    if (request === profileRequest && route.path === pagePath && Number(route.params.profileId) === id) select(profile);
  }
  catch (e) { if (request === profileRequest && route.path === pagePath) toast.error(errorMessage(e)); }
}
onMounted(async () => { await load(); await openRouteProfile(); });
useReturnRefresh(() => { if (!editorOpen.value) return load(); });
watch([() => route.path, () => route.query.type], ([path, value]) => { if (path === "/assets/profiles") type.value = queryType(value); });
watch(() => route.params.profileId, () => { void openRouteProfile(); });
onDeactivated(() => { editorOpen.value = false; pickerOpen.value = false; if (!deleting.value) deleteTarget.value = null; });
onBeforeUnmount(() => { pickerRequest++; loadRequest++; profileRequest++; });
function select(p: ProfileView): void {
  if (deleting.value) return;
  currentId.value = p.profile.id;
  editType.value = p.profile.profileType;
  name.value = p.profile.name;
  description.value = p.profile.description ?? "";
  facts.value = p.profile.factsText ?? "";
  items.value = p.items.map((i) => ({ ...i }));
  pickerOpen.value = false;
  editorOpen.value = true;
}
function selectType(value: ProfileType | null): void {
  type.value = value;
  void router.replace({ path: "/assets/profiles", query: { ...route.query, type: value ?? undefined } });
}
function startNew(): void {
  if (deleting.value) return;
  currentId.value = null;
  editType.value = type.value ?? "PERSON";
  name.value = ""; description.value = ""; facts.value = ""; items.value = [];
  pickerOpen.value = false;
  editorOpen.value = true;
}
function closeEditor(): void {
  if (saving.value || deleting.value || deleteTarget.value) return;
  editorOpen.value = false;
  pickerOpen.value = false;
  if (route.params.profileId) void router.replace({ path: "/assets/profiles", query: route.query });
}
async function save(): Promise<void> {
  if (!name.value.trim() || saving.value || deleting.value || deleteTarget.value) return;
  saving.value = true;
  try {
    await assetApi.saveProfile(currentId.value, { profileType: editType.value, name: name.value.trim(), description: description.value.trim() || null, factsText: facts.value.trim() || null, items: items.value.map((i) => ({ assetId: i.assetId, angleLabel: i.angleLabel?.trim() || null })) });
    toast.success("资料已保存");
    if (type.value && type.value !== editType.value) selectType(editType.value);
    keyword.value = "";
    saving.value = false;
    closeEditor();
    await load();
  } catch (e) { toast.error(errorMessage(e)); }
  finally { saving.value = false; }
}
async function loadPicker(): Promise<void> {
  const request = ++pickerRequest;
  pickerLoading.value = true;
  pickerError.value = "";
  try {
    const result = await assetApi.list(pickerType.value, "", pickerPage.value, pickerPageSize.value);
    if (request !== pickerRequest) return;
    pickerTotal.value = result.total;
    const lastPage = Math.max(1, Math.ceil(result.total / pickerPageSize.value));
    if (pickerPage.value > lastPage) { pickerPage.value = lastPage; return; }
    pickable.value = result.list;
  }
  catch (e) { if (request === pickerRequest) pickerError.value = errorMessage(e); }
  finally { if (request === pickerRequest) pickerLoading.value = false; }
}
function resetPicker(): void {
  if (!pickerOpen.value) return;
  if (pickerPage.value !== 1) pickerPage.value = 1;
  else void loadPicker();
}
function openPicker(): void { pickerOpen.value = true; resetPicker(); }
watch([pickerType, pickerPageSize], resetPicker);
watch(pickerPage, () => { if (pickerOpen.value) void loadPicker(); });
function pick(a: Asset): void {
  const index = items.value.findIndex((i) => i.assetId === a.id);
  if (index >= 0) items.value.splice(index, 1);
  else items.value.push({ assetId: a.id, angleLabel: "", url: a.url, assetName: a.name, assetType: a.assetType });
}
async function useInCreation(): Promise<void> {
  if (!currentId.value || using.value || saving.value || deleting.value || deleteTarget.value) return;
  using.value = true;
  try {
    const projectId = library.projects[0]?.id ?? (await workbenchApi.create({ creatorId: null, mode: "SAME_STYLE" })).project.id;
    await workbenchApi.select(projectId, "PROFILE", currentId.value, true);
    await library.refresh();
    closeEditor();
    void router.push(`/workbench/${projectId}`);
  } catch (e) { toast.error(errorMessage(e)); }
  finally { using.value = false; }
}
function requestDelete(profile: ProfileView): void {
  if (saving.value || using.value || deleting.value) return;
  deleteError.value = "";
  deleteToken = getToken();
  deleteTarget.value = { id: profile.profile.id, name: profile.profile.name, type: profile.profile.profileType };
}
function requestDeleteCurrent(): void {
  if (currentId.value === null || saving.value || using.value || deleting.value) return;
  const saved = profiles.value.find(p => p.profile.id === currentId.value);
  deleteError.value = "";
  deleteToken = getToken();
  deleteTarget.value = { id: currentId.value, name: saved?.profile.name ?? name.value, type: editType.value };
}
function dismissDelete(): void {
  if (deleting.value) return;
  deleteTarget.value = null;
  deleteError.value = "";
}
async function confirmDelete(): Promise<void> {
  const target = deleteTarget.value;
  if (!target || deleting.value) return;
  if (deleteToken !== getToken()) { dismissDelete(); return; }
  const token = getToken();
  deleting.value = true;
  deleteError.value = "";
  try { await assetApi.removeProfile(target.id); }
  catch (error) { if (token === getToken()) deleteError.value = errorMessage(error); return; }
  finally { deleting.value = false; }
  if (token !== getToken()) { deleteTarget.value = null; return; }
  // 作废删除前的列表／详情读取，避免迟到响应把已删除资料放回界面。
  loadRequest++; profileRequest++;
  loading.value = false;
  loadError.value = "";
  profiles.value = profiles.value.filter(profile => profile.profile.id !== target.id);
  if (currentId.value === target.id) {
    currentId.value = null; editorOpen.value = false; pickerOpen.value = false; items.value = [];
  }
  deleteTarget.value = null;
  if (Number(route.params.profileId) === target.id && route.path.startsWith("/assets/profiles/")) {
    void router.replace({ path: "/assets/profiles", query: route.query });
  }
  window.dispatchEvent(new CustomEvent("vimix:profile-deleted", { detail: { profileId: target.id } }));
  toast.success("资料已删除，原始素材和已生成结果已保留");
  try { await library.refresh(); }
  catch (error) { toast.error(`资料已删除，创作列表刷新失败：${errorMessage(error)}`); }
}
</script>

<template>
  <div class="page library-page">
    <PageHeader title="人物与商品" description="整理人物形象、商品信息和多角度素材，让每次创作都有据可依。"><button type="button" class="btn primary" @click="startNew"><VIcon name="plus" :size="16" />新建资料</button></PageHeader>
    <div class="library-toolbar"><div class="library-filters" role="group" aria-label="资料类型"><button v-for="c in categories" :key="c.key ?? 'ALL'" type="button" :class="{ active: type === c.key }" :aria-pressed="type === c.key" @click="selectType(c.key)"><VIcon :name="c.icon" :size="16" />{{ c.label }}</button></div><label class="library-search"><VIcon name="search" :size="17" /><input v-model="keyword" placeholder="搜索人物或商品" aria-label="搜索资料" /></label><CollectionLayoutSwitch v-model="layout" label="资料排列方式" /></div>
    <div class="library-summary"><span>共 {{ shown.length }} 份资料</span><span>点击卡片查看或编辑</span></div>
    <div ref="listViewport" class="library-content" role="region" aria-label="人物与商品资料列表" :aria-busy="loading" tabindex="0">
      <ContentTransition :view-key="`${type ?? 'ALL'}:${layout}`" :pending="loading && !profiles.length">
        <div v-if="loading && !profiles.length" class="skeleton" style="height: 280px" />
      <LibraryEmpty v-else-if="loadError" icon="alert" title="暂时无法加载资料" :description="loadError"><button type="button" class="btn" @click="load">重新加载</button></LibraryEmpty>
      <LibraryEmpty v-else-if="!shown.length" :icon="keyword ? 'search' : 'users'" :title="keyword ? '没有找到相关资料' : '建立你的创作资料库'" :description="keyword ? '换个名称搜索，或查看其他类型的资料。' : '把人物形象、商品特点和参考素材放在一起，创作时直接选用。'"><button v-if="keyword" type="button" class="btn" @click="keyword = ''">清空搜索</button><button v-else type="button" class="btn primary" @click="startNew"><VIcon name="plus" :size="16" />新建资料</button></LibraryEmpty>
      <div v-else class="library-collection" :class="layout"><article v-for="p in shown" :key="p.profile.id" class="profile-card card"><button type="button" class="profile-open" :disabled="deleting" :aria-label="`编辑${p.profile.profileType === 'PERSON' ? '人物' : '商品'}资料：${p.profile.name}`" @click="select(p)"><span class="profile-cover"><img v-if="p.items.find(i => i.assetType === 'IMAGE' && i.url)?.url" :src="p.items.find(i => i.assetType === 'IMAGE' && i.url)!.url!" :alt="p.profile.name" loading="lazy" /><VIcon v-else :name="p.profile.profileType === 'PERSON' ? 'user' : 'box'" :size="44" :stroke="1.4" /><span class="profile-kind tag">{{ p.profile.profileType === 'PERSON' ? '人物' : '商品' }}</span></span><span class="profile-info"><strong class="profile-name">{{ p.profile.name }}</strong><span class="profile-desc">{{ p.profile.description || p.profile.factsText || '尚未填写文字说明' }}</span><span class="profile-meta"><span>{{ p.items.length }} 个关联素材</span><VIcon name="arrow-right" :size="16" /></span></span></button><button type="button" class="btn profile-delete" :aria-label="`删除${p.profile.profileType === 'PERSON' ? '人物' : '商品'}资料：${p.profile.name}`" :disabled="deleting || saving || using" @click.stop="requestDelete(p)"><VIcon name="trash" :size="15" />删除</button></article></div>
      </ContentTransition>
    </div>
    <ModalDialog :open="editorOpen && !deleteTarget" :title="pickerOpen ? '选择已有素材' : `${currentId ? '编辑' : '新建'}${editType === 'PERSON' ? '人物' : '商品'}资料`" :width="760" @close="closeEditor">
      <ContentTransition :view-key="pickerOpen ? 'picker' : 'editor'">
        <template v-if="pickerOpen">
          <div class="picker-toolbar">
            <div class="library-filters" role="group" aria-label="参考素材类型">
              <button type="button" :class="{ active: pickerType === 'IMAGE' }" @click="pickerType = 'IMAGE'">图片</button>
              <button type="button" :class="{ active: pickerType === 'VIDEO' }" @click="pickerType = 'VIDEO'">视频</button>
            </div>
            <span class="muted">已选 {{ items.length }} 个</span>
          </div>
          <ContentTransition :view-key="`${pickerType}:${pickerPage}:${pickerPageSize}`" :pending="pickerLoading">
            <p v-if="pickerLoading" class="muted">正在加载素材…</p>
            <p v-else-if="pickerError" class="muted">{{ pickerError }} <button type="button" class="link-btn" @click="loadPicker">重试</button></p>
            <div v-else class="picker-grid">
              <button v-for="a in pickable" :key="a.id" type="button" class="pick-asset" :class="{ chosen: items.some(i => i.assetId === a.id) }" :aria-pressed="items.some(i => i.assetId === a.id)" @click="pick(a)">
                <img loading="lazy" decoding="async" v-if="a.assetType === 'IMAGE' && a.url" :src="a.url" :alt="a.name" />
                <LazyVideoThumbnail v-else-if="a.url" :src="a.url + '#t=0.1'" preload="metadata" muted />
                <span class="ellipsis">{{ a.name }}</span>
                <VIcon v-if="items.some(i => i.assetId === a.id)" name="check-circle" class="picked" :size="20" />
              </button>
              <p v-if="!pickable.length" class="picker-empty muted">还没有{{ pickerType === 'IMAGE' ? '图片' : '视频' }}素材，可先到素材库上传。</p>
            </div>
          </ContentTransition>
          <CollectionPagination v-model="pickerPage" v-model:page-size="pickerPageSize" class="picker-pagination" :total="pickerTotal" :loading="pickerLoading" label="资料素材分页" />
        </template>
      <form v-else id="profile-form" class="profile-form" @submit.prevent="save">
        <div v-if="!currentId" class="type-choices" role="group" aria-label="新建资料类型"><button type="button" :class="{ active: editType === 'PERSON' }" :aria-pressed="editType === 'PERSON'" @click="editType = 'PERSON'"><VIcon name="user" :size="17" />人物</button><button type="button" :class="{ active: editType === 'PRODUCT' }" :aria-pressed="editType === 'PRODUCT'" @click="editType = 'PRODUCT'"><VIcon name="box" :size="17" />商品</button></div>
        <label class="field">{{ editType === 'PERSON' ? '人物名称' : '商品名称' }}<input v-model="name" class="input" maxlength="50" placeholder="为这份资料起个名字" required /></label>
        <label class="field">文字说明<textarea v-model="description" class="input" rows="2" maxlength="200" placeholder="简要介绍，方便之后查找和使用" /></label>
        <label class="field">{{ editType === 'PRODUCT' ? '商品特点与使用说明' : '外貌与表现特征' }}<textarea v-model="facts" class="input" rows="3" maxlength="500" :placeholder="editType === 'PRODUCT' ? '填写真实的规格、卖点和使用方式' : '填写外貌、穿着、气质等需要保持的特征'" /></label>
        <div><div class="media-heading"><strong>参考素材 <span class="muted">{{ items.length }}</span></strong><button type="button" class="link-btn" @click="openPicker"><VIcon name="plus" :size="15" />选择已有素材</button></div><div class="angles"><div v-for="(i, idx) in items" :key="i.assetId" class="angle"><div class="angle-image"><img loading="lazy" decoding="async" v-if="i.url && i.assetType === 'IMAGE'" :src="i.url" :alt="i.assetName" /><LazyVideoThumbnail v-else-if="i.url" :src="i.url + '#t=0.1'" preload="metadata" muted /><button type="button" class="remove-angle" :aria-label="`移除 ${i.assetName}`" @click="items.splice(idx, 1)"><VIcon name="close" :size="13" /></button></div><input v-model="i.angleLabel" class="input angle-label" placeholder="角度，如：正面" :aria-label="`${i.assetName} 的角度`" maxlength="50" /></div><button v-if="!items.length" type="button" class="add-media" @click="openPicker"><VIcon name="image" :size="24" /><span>添加图片或视频，补充不同角度</span><VIcon name="plus" :size="18" /></button></div></div>
      </form>
      </ContentTransition>
      <template #footer><button v-if="pickerOpen" type="button" class="btn primary" @click="pickerOpen = false">完成选择</button><template v-else><button v-if="currentId" type="button" class="btn profile-delete-detail" :disabled="using || saving || deleting" @click="requestDeleteCurrent"><VIcon name="trash" :size="16" />删除资料</button><button v-if="currentId" type="button" class="btn soft use-button" :disabled="using || saving" @click="useInCreation">{{ using ? '正在加入…' : '用于创作' }}</button><button type="button" class="btn" :disabled="saving" @click="closeEditor">取消</button><button type="submit" form="profile-form" class="btn primary" :disabled="saving || !name.trim()">{{ saving ? '保存中…' : '保存资料' }}</button></template></template>
    </ModalDialog>
    <ModalDialog :open="deleteTarget !== null" title="删除资料" :width="480" @close="dismissDelete">
      <p class="delete-question">确定删除{{ deleteTarget?.type === 'PERSON' ? '人物' : '商品' }}资料“{{ deleteTarget?.name }}”吗？</p>
      <p class="delete-impact">删除后无法恢复，创作中已选用的这份资料会取消选用；元素替换需要重新选择资料。原始素材和已生成结果会保留。</p>
      <p v-if="deleteError" class="delete-error" role="alert">{{ deleteError }}</p>
      <p v-if="deleting" class="muted" role="status">正在删除，请稍候…</p>
      <template #footer><button type="button" class="btn" :disabled="deleting" @click="dismissDelete">取消</button><button type="button" class="btn danger" :disabled="deleting || !deleteTarget" @click="confirmDelete">{{ deleting ? '删除中…' : '确认删除' }}</button></template>
    </ModalDialog>
  </div>
</template>

<style scoped>
.picker-pagination { margin-top: 16px; }
.profile-card { position: relative; padding: 0; display: flex; flex-direction: column; min-width: 0; overflow: hidden; text-align: left; box-shadow: none; transition: border-color .15s; }
.profile-open { display: flex; flex: 1; flex-direction: column; width: 100%; min-width: 0; padding: 0; border: 0; background: transparent; text-align: left; color: inherit; border-radius: inherit; }
.profile-open:focus-visible { outline: 2px solid var(--primary); outline-offset: -2px; }
.profile-delete { position: absolute; right: 10px; top: 10px; min-height: 30px; padding: 5px 9px; background: var(--surface); box-shadow: var(--shadow-sm); font-size: 12px; }
.profile-delete-detail { color: var(--danger); margin-right: auto; }
.delete-question { overflow-wrap: anywhere; }
.delete-impact { color: var(--text-2); line-height: 1.7; }
.delete-error { color: var(--danger); line-height: 1.6; }
.profile-card:hover { border-color: var(--primary); }
.profile-cover { position: relative; width: 100%; aspect-ratio: 16 / 10; display: flex; align-items: center; justify-content: center; color: var(--muted); background: var(--surface-muted); overflow: hidden; }
.profile-cover img { width: 100%; height: 100%; object-fit: cover; }
.profile-kind { position: absolute; left: 12px; top: 12px; background: var(--surface-overlay); color: var(--primary-text); }
.profile-info { display: flex; flex-direction: column; width: 100%; min-width: 0; padding: 16px; gap: 10px; }
.profile-name { font-size: 15px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.profile-desc { font-size: 12px; line-height: 1.7; color: var(--muted); display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; min-height: 40px; }
.profile-meta { display: flex; align-items: center; justify-content: space-between; font-size: 11px; color: var(--muted); margin-top: 4px; }
.list .profile-card, .compact .profile-card { flex-direction: row; align-items: center; padding: 12px; gap: 16px; }
.list .profile-open, .compact .profile-open { flex-direction: row; align-items: center; gap: 16px; }
.list .profile-delete, .compact .profile-delete { position: static; flex: none; box-shadow: none; }
.list .profile-cover { width: 120px; height: 96px; flex: none; border-radius: 8px; }
.list .profile-info { padding: 0; gap: 6px; }
.list .profile-desc { min-height: 0; }
.list .profile-kind, .compact .profile-kind { display: none; }
.compact .profile-cover { width: 48px; height: 48px; flex: none; border-radius: 7px; }
.compact .profile-cover :deep(svg) { width: 24px; height: 24px; }
.compact .profile-info { flex-direction: row; align-items: center; gap: 24px; padding: 0; }
.compact .profile-name { flex: 1; }
.compact .profile-desc { flex: 1; min-height: 0; -webkit-line-clamp: 1; }
.compact .profile-meta { gap: 24px; margin: 0; }
.profile-form { display: grid; gap: 18px; padding: 6px 0; }
.profile-form .field { font-size: 13px; color: var(--text-2); gap: 8px; }
.type-choices { display: flex; gap: 10px; }
.type-choices button { display: flex; align-items: center; justify-content: center; gap: 8px; width: 112px; height: 40px; border: 1px solid var(--border); border-radius: 9px; background: var(--surface); }
.type-choices button.active { background: var(--primary-soft); border-color: var(--primary); color: var(--primary-text); }
.media-heading { display: flex; justify-content: space-between; align-items: center; gap: 12px; margin-bottom: 12px; font-size: 13px; }
.media-heading strong span { font-weight: 400; margin-left: 6px; }
.angles { display: flex; flex-wrap: wrap; gap: 12px; }
.angle { width: 148px; }
.angle-image { position: relative; height: 112px; border-radius: 8px; overflow: hidden; background: var(--surface-soft); }
.angle-image img, .angle-image video { width: 100%; height: 100%; object-fit: cover; }
.remove-angle { position: absolute; top: 6px; right: 6px; display: grid; place-items: center; width: 22px; height: 22px; padding: 0; border: 0; border-radius: 6px; background: #0008; color: white; }
.angle-label { height: 32px; font-size: 12px; margin-top: 6px; padding: 0 8px; }
.add-media { width: 100%; min-height: 84px; display: flex; justify-content: center; align-items: center; flex-wrap: wrap; gap: 12px; border: 1px dashed var(--border-strong); border-radius: 10px; background: var(--surface-soft); color: var(--muted); font-size: 13px; }
.use-button { margin-right: auto; }
.profile-delete-detail + .use-button { margin-right: 0; }
.picker-toolbar { display: flex; align-items: center; margin-bottom: 16px; font-size: 13px; }
.picker-grid { display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 12px; }
.pick-asset { display: flex; flex-direction: column; position: relative; gap: 8px; padding: 5px; border: 1px solid var(--border); border-radius: 10px; background: var(--surface); min-width: 0; text-align: left; }
.pick-asset img, .pick-asset video { width: 100%; aspect-ratio: 4 / 3; object-fit: cover; border-radius: 6px; }
.pick-asset>span { width: 100%; padding: 0 4px 3px; font-size: 12px; }
.pick-asset.chosen { border-color: var(--primary); background: var(--primary-soft); }
.picked { position: absolute; right: 10px; top: 10px; color: var(--primary-text); background: var(--surface); border-radius: 50%; }
.picker-empty { grid-column: 1 / -1; text-align: center; padding: 40px 12px; }
@media (max-width: 1000px) { .compact .profile-desc { display: none; } }
</style>
