<script setup lang="ts">
import { computed, onMounted, ref, watch } from "vue";
import { useReturnRefresh } from "@/composables/useReturnRefresh";
import { useRoute, useRouter } from "vue-router";
import VIcon from "@/components/common/VIcon.vue";
import UploadPanel from "@/components/assets/UploadPanel.vue";
import ModalDialog from "@/components/common/ModalDialog.vue";
import { assetApi, workbenchApi } from "@/api/modules";
import { errorMessage } from "@/api/http";
import { useLibrary } from "@/stores/library";
import { useToast } from "@/stores/toast";
import type { CapacityUsage } from "@/types/api";
import type { Asset, AssetType } from "@/types/content";
import { dateOnly, duration, fileSize } from "@/utils/format";

/** UI-15：永久素材库。图片／视频／音频／文本共用列表与筛选；空间与数量按会员权益，超额只限制新增。 */
const route = useRoute();
const router = useRouter();
const library = useLibrary();
const toast = useToast();
const type = computed<AssetType>(() => (["IMAGE", "VIDEO", "AUDIO", "TEXT"].includes(String(route.query.type)) ? (route.query.type as AssetType) : "IMAGE"));
const assets = ref<Asset[]>([]);
const keyword = ref("");
const view = ref<"grid" | "list">("grid");
const selected = ref<Set<number>>(new Set());
const uploadOpen = ref(false);
const usage = ref<CapacityUsage | null>(null);
const textOpen = ref(false);
const textName = ref("");
const textBody = ref("");
const loading = ref(false);
const LABEL: Record<AssetType, string> = { IMAGE: "图片", VIDEO: "视频", AUDIO: "音频", TEXT: "文本" };

async function load(): Promise<void> {
  loading.value = true;
  try {
    const [list, spec] = await Promise.all([assetApi.list(type.value, keyword.value, 1, 100), assetApi.spec()]);
    assets.value = list.list;
    usage.value = spec.usage;
  } catch (e) {
    toast.error(errorMessage(e));
  } finally {
    loading.value = false;
  }
}
useReturnRefresh(() => load());
onMounted(load);
watch(type, () => { selected.value = new Set(); void load(); });
let timer: ReturnType<typeof setTimeout> | null = null;
watch(keyword, () => { if (timer) clearTimeout(timer); timer = setTimeout(load, 300); });

const chosen = computed(() => assets.value.filter((a) => selected.value.has(a.id)));
const storagePct = computed(() => usage.value ? Math.min(100, (usage.value.storageBytes / Math.max(1, usage.value.storageLimit)) * 100) : 0);
const countInfo = computed(() => {
  const u = usage.value;
  if (!u) return "";
  const map: Record<AssetType, [number, number]> = { IMAGE: [u.images, u.imageLimit], VIDEO: [u.videos, u.videoLimit], AUDIO: [u.audios, u.audioLimit], TEXT: [u.texts, u.textLimit] };
  const [n, max] = map[type.value];
  return `${LABEL[type.value]} ${n} / ${max}`;
});

function toggle(id: number): void {
  const next = new Set(selected.value);
  if (next.has(id)) next.delete(id);
  else next.add(id);
  selected.value = next;
}

async function addToCreation(): Promise<void> {
  try {
    let projectId = library.projects[0]?.id;
    if (!projectId) projectId = (await workbenchApi.create({ creatorId: null, mode: "SAME_STYLE" })).project.id;
    for (const a of chosen.value) await workbenchApi.select(projectId, "ASSET", a.id, true);
    await library.refresh();
    toast.success(`已加入创作：${library.projects.find((p) => p.id === projectId)?.title ?? ""}`);
    void router.push(`/workbench/${projectId}`);
  } catch (e) {
    toast.error(errorMessage(e));
  }
}

async function createText(): Promise<void> {
  try {
    await assetApi.createText(textName.value || "文本素材", textBody.value);
    textOpen.value = false;
    textName.value = "";
    textBody.value = "";
    await load();
  } catch (e) {
    toast.error(errorMessage(e));
  }
}
</script>

<template>
  <div class="layout">
    <div class="page">
      <div class="top drag">
        <div><h1 class="page-title">我的素材</h1><p class="muted desc">上传并管理你自己的{{ LABEL[type] }}素材，永久保留，可用于所有创作。</p></div>
        <div class="space card no-drag">
          <span class="db"><VIcon name="layers" :size="22" /></span>
          <div class="grow"><div>空间已用 {{ fileSize(usage?.storageBytes) }} / {{ fileSize(usage?.storageLimit) }} <span class="muted small">· {{ countInfo }}</span></div>
            <div class="bar"><span :style="{ width: storagePct + '%' }" :class="{ over: usage?.assetOver }" /></div>
            <div v-if="usage?.assetOver" class="warn small">已超出当前容量：已有素材可查看、下载和删除，新增与移入暂停</div></div>
        </div>
      </div>
      <div class="toolbar">
        <button v-if="type !== 'TEXT'" type="button" class="btn primary lg" @click="uploadOpen = true"><VIcon name="upload" />上传素材</button>
        <button v-else type="button" class="btn primary lg" @click="textOpen = true"><VIcon name="plus" />新建文本素材</button>
        <label class="search"><VIcon name="search" /><input v-model="keyword" placeholder="搜索素材名称" aria-label="搜索素材" /></label>
        <span class="grow" />
        <button type="button" class="vbtn" :class="{ on: view === 'grid' }" aria-label="网格视图" @click="view = 'grid'"><VIcon name="grid" /></button>
        <button type="button" class="vbtn" :class="{ on: view === 'list' }" aria-label="列表视图" @click="view = 'list'"><VIcon name="list" /></button>
      </div>
      <div class="body">
        <div v-if="loading && !assets.length" class="skeleton" style="height: 300px; flex: 1" />
        <div v-else-if="!assets.length" class="empty card grow">还没有{{ LABEL[type] }}素材<button v-if="type !== 'TEXT'" type="button" class="btn primary" @click="uploadOpen = true">上传素材</button></div>
        <div v-else :class="view === 'grid' ? 'grid' : 'rows'">
          <article v-for="a in assets" :key="a.id" class="item card" :class="{ on: selected.has(a.id) }">
            <div class="thumb" @click="router.push(`/assets/${a.id}`)">
              <img v-if="a.assetType === 'IMAGE' && a.url" :src="a.url" :alt="a.name" />
              <video v-else-if="a.assetType === 'VIDEO' && a.url" :src="a.url + '#t=0.5'" preload="metadata" muted />
              <span v-else-if="a.assetType === 'AUDIO'" class="wave"><i v-for="n in 28" :key="n" :style="{ height: 8 + ((n * 41) % 34) + 'px' }" /></span>
              <p v-else class="txt">{{ a.textPreview }}</p>
              <span v-if="a.durationMs" class="dur">{{ duration(a.durationMs) }}</span>
            </div>
            <button type="button" class="ck" :class="{ on: selected.has(a.id) }" role="checkbox" :aria-checked="selected.has(a.id)" :aria-label="`选择 ${a.name}`" @click="toggle(a.id)">
              <VIcon v-if="selected.has(a.id)" name="check" :size="14" :stroke="3" /></button>
            <button type="button" class="more" :aria-label="`${a.name} 详情`" @click="router.push(`/assets/${a.id}`)"><VIcon name="more" :size="16" :stroke="3" /></button>
            <div class="info"><div class="name ellipsis">{{ a.name }}</div>
              <div class="row"><span class="chip">{{ LABEL[a.assetType] }}</span><span v-if="a.source === 'WORK_MOVE'" class="chip">作品移入</span></div>
              <div class="muted small">{{ fileSize(a.sizeBytes) }}<span class="faint"> | </span>{{ dateOnly(a.createdAt) }}</div></div>
          </article>
        </div>
        <aside class="sel card">
          <div class="sh"><strong>选择 {{ chosen.length }} 项</strong><button type="button" class="link-btn muted" @click="selected = new Set()">清空</button></div>
          <div v-for="a in chosen.slice(0, 4)" :key="a.id" class="srow"><span class="mini"><img v-if="a.assetType === 'IMAGE' && a.url" :src="a.url" alt="" /></span>
            <div><div class="ellipsis">{{ a.name }}</div><small class="muted">{{ fileSize(a.sizeBytes) }} | {{ dateOnly(a.createdAt) }}</small></div></div>
          <button type="button" class="btn primary lg full" :disabled="!chosen.length" @click="addToCreation"><VIcon name="plus" />加入当前创作</button>
          <div class="sh2"><strong>快速操作</strong><button type="button" class="link-btn small" @click="router.push('/assets/profiles')">人物与商品资料 <VIcon name="arrow-right" :size="14" /></button></div>
          <button type="button" class="quick" @click="router.push('/assets/profiles?type=PERSON')"><VIcon name="user" /><div><strong>管理人物素材</strong><small class="muted">关联演员或本人多角度图片</small></div></button>
          <button type="button" class="quick" @click="router.push('/assets/profiles?type=PRODUCT')"><VIcon name="bag" /><div><strong>管理商品素材</strong><small class="muted">关联商品图与包装图、事实说明</small></div></button>
        </aside>
      </div>
    </div>
    <UploadPanel v-if="uploadOpen" @close="uploadOpen = false" @uploaded="load" />
    <ModalDialog :open="textOpen" title="新建文本素材" @close="textOpen = false">
      <div class="col"><input v-model="textName" class="input" placeholder="名称" aria-label="名称" />
        <textarea v-model="textBody" class="input" rows="10" placeholder="粘贴口播稿、商品卖点等文本" aria-label="文本内容" /></div>
      <template #footer><button type="button" class="btn" @click="textOpen = false">取消</button><button type="button" class="btn primary" :disabled="!textBody.trim()" @click="createText">保存</button></template>
    </ModalDialog>
  </div>
</template>

<style scoped>
.layout { display: flex; height: 100%; }
.page { flex: 1; }
.top { display: flex; justify-content: space-between; align-items: flex-start; padding-top: 36px; gap: 20px; }
.desc { margin: -12px 0 18px; }
.space { display: flex; gap: 14px; align-items: center; width: 478px; padding: 16px 20px; margin-right: 140px; box-shadow: none; }
.db { width: 46px; height: 46px; border-radius: 50%; background: var(--primary-soft); display: grid; place-items: center; color: var(--primary); }
.bar { height: 10px; border-radius: 6px; background: #e8eeea; margin-top: 8px; overflow: hidden; }
.bar span { display: block; height: 100%; background: var(--primary); }
.bar span.over { background: var(--warning); }
.small { font-size: 12.5px; }
.warn { color: var(--warning); margin-top: 4px; }
.toolbar { display: flex; gap: 12px; align-items: center; margin-bottom: 16px; }
.search { display: flex; align-items: center; gap: 8px; height: 46px; padding: 0 14px; width: 420px; border: 1px solid var(--border); border-radius: 10px; background: #fff; color: var(--muted); }
.search input { flex: 1; border: 0; outline: none; font-size: 15px; }
.vbtn { width: 46px; height: 46px; border-radius: 10px; border: 1px solid var(--border); background: #fff; display: grid; place-items: center; }
.vbtn.on { border-color: var(--accent); color: var(--primary); background: var(--primary-soft); }
.body { display: flex; gap: 16px; align-items: flex-start; }
.grid { flex: 1; display: grid; grid-template-columns: repeat(3, 1fr); gap: 16px; }
.rows { flex: 1; display: flex; flex-direction: column; gap: 10px; }
.rows .item { display: flex; align-items: center; }
.rows .thumb { width: 140px; height: 90px; }
.item { position: relative; padding: 4px; box-shadow: none; }
.item.on { border-color: var(--accent); box-shadow: 0 0 0 1px var(--accent); }
.thumb { position: relative; height: 214px; border-radius: 10px; overflow: hidden; background: #eef2ef; cursor: pointer; }
.thumb img, .thumb video { width: 100%; height: 100%; object-fit: cover; display: block; }
.wave { display: flex; align-items: center; justify-content: center; gap: 4px; height: 100%; }
.wave i { width: 4px; background: #4aa978; border-radius: 2px; }
.txt { margin: 0; padding: 14px; font-size: 13.5px; line-height: 1.6; color: var(--text-2); }
.dur { position: absolute; right: 8px; bottom: 8px; background: rgba(0, 0, 0, .55); color: #fff; font-size: 12px; padding: 0 6px; border-radius: 4px; }
.ck { position: absolute; top: 14px; left: 14px; width: 26px; height: 26px; border-radius: 50%; border: 1.6px solid #fff; background: rgba(0, 0, 0, .15); color: #fff; display: grid; place-items: center; }
.ck.on { background: var(--primary); border-color: var(--primary); }
.more { position: absolute; top: 14px; right: 14px; width: 30px; height: 30px; border-radius: 8px; border: 0; background: #fff; display: grid; place-items: center; }
.info { padding: 10px; }
.name { font-weight: 600; font-size: 16px; margin-bottom: 8px; }
.info .row { margin-bottom: 8px; }
.sel { width: 306px; flex: none; padding: 18px; box-shadow: none; display: flex; flex-direction: column; gap: 12px; }
.sh, .sh2 { display: flex; justify-content: space-between; align-items: center; }
.sh2 { margin-top: 10px; padding-top: 14px; border-top: 1px solid var(--border); }
.srow { display: flex; gap: 12px; align-items: center; }
.mini { width: 80px; height: 70px; border-radius: 8px; overflow: hidden; background: #eef2ef; flex: none; }
.mini img { width: 100%; height: 100%; object-fit: cover; }
.full { width: 100%; }
.quick { display: flex; gap: 12px; align-items: center; padding: 14px; border: 1px solid var(--border); border-radius: 12px; background: #fff; text-align: left; }
.quick small { display: block; margin-top: 4px; }
</style>
