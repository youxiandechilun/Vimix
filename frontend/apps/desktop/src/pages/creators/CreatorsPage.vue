<script setup lang="ts">
import ContentTransition from "@/components/common/ContentTransition.vue";
import PageHeader from "@/components/common/PageHeader.vue";
import { computed, onMounted, ref, watch } from "vue";
import { useReturnRefresh } from "@/composables/useReturnRefresh";
import { useSyncPolling } from "@/composables/useSyncPolling";
import { useRoute, useRouter } from "vue-router";
import ModalDialog from "@/components/common/ModalDialog.vue";
import UserAvatar from "@/components/common/UserAvatar.vue";
import VIcon from "@/components/common/VIcon.vue";
import CollectionLayoutSwitch from "@/components/common/CollectionLayoutSwitch.vue";
import { useCollectionLayout } from "@/composables/useCollectionLayout";
import { billingApi, creatorApi } from "@/api/modules";
import { errorMessage } from "@/api/http";
import { useLibrary } from "@/stores/library";
import { useToast } from "@/stores/toast";
import type { CapacityUsage } from "@/types/api";
import type { ConnectionStatus, CreatorPreview, Tag } from "@/types/content";
import { dateTime } from "@/utils/format";

/** UI-09：我的博主。添加主页抽屉三步：解析 → 确认 → 加入（核容量、重复不占位）；整理与同步不分析、不扣积分。 */
const route = useRoute();
const router = useRouter();
const library = useLibrary();
const toast = useToast();
const keyword = ref("");
const tags = ref<Tag[]>([]);
const tagId = ref<number | null>(null);
const drawer = ref(route.query.add === "1");
function closeAdd(): void {
  drawer.value = false;
  if (route.query.add) void router.replace("/creators");
}
const link = ref("");
const preview = ref<CreatorPreview | null>(null);
const newTags = ref("");
const busy = ref(false);
const usage = ref<CapacityUsage | null>(null);
const connection = ref<ConnectionStatus | null>(null);
const layout = useCollectionLayout("vimix.creators.layout");
useSyncPolling(() => library.creators.some(c => c.syncStatus === "SYNCING"), () => library.refresh());

const list = computed(() => library.creators.filter((c) => (!keyword.value || c.nickname.includes(keyword.value) || c.tags.some((t) => t.includes(keyword.value)))
  && (!tagId.value || c.tags.includes(tags.value.find((t) => t.id === tagId.value)?.name ?? ""))));

async function refresh(): Promise<void> {
  const [t, m, conn] = await Promise.all([creatorApi.tags(), billingApi.membership(), creatorApi.connection(), library.refresh()]);
  tags.value = t;
  usage.value = m.usage;
  connection.value = conn;
}
useReturnRefresh(() => refresh());
onMounted(() => void refresh().catch((e) => toast.error(errorMessage(e))));
watch(() => route.query.add, (v) => { if (v === "1") drawer.value = true; });

async function parse(): Promise<void> {
  if (!link.value.trim()) return;
  busy.value = true;
  preview.value = null;
  try {
    preview.value = await creatorApi.preview(link.value.trim());
  } catch (e) {
    toast.error(errorMessage(e));
  } finally {
    busy.value = false;
  }
}

async function add(): Promise<void> {
  if (!preview.value) return;
  busy.value = true;
  try {
    const detail = await creatorApi.add(link.value.trim(), newTags.value.split(/[,，\s]+/).filter(Boolean));
    toast.success(preview.value.existingCreatorId ? "该博主已在博主库，未重复占用容量" : "已加入博主库，正在同步作品目录");
    link.value = "";
    preview.value = null;
    drawer.value = false;
    await refresh();
    void router.push(`/creators/${detail.creator.id}?tab=videos`);
  } catch (e) {
    toast.error(errorMessage(e));
  } finally {
    busy.value = false;
  }
}

async function sync(id: number): Promise<void> {
  try {
    await creatorApi.sync(id);
    toast.success("正在获取作品目录，会自动获取后续分页");
    await refresh();
  } catch (e) {
    toast.error(errorMessage(e));
  }
}

async function connect(): Promise<void> {
  closeAdd();
  await router.push('/source-accounts');
}

const coverage = (status: string) => ({ NEVER: "待更新", SYNCING: "更新中", DONE: "已更新", PARTIAL: "部分作品", FAILED: "更新失败" } as Record<string, string>)[status] ?? status;
</script>

<template>
  <div class="layout">
    <div class="page">
      <PageHeader title="我的博主" description="统一整理参考博主与创作资料，便于后续生成视频内容。"><button type="button" class="btn primary" @click="drawer = true"><VIcon name="plus" :size="16" />添加博主</button></PageHeader>
      <div class="filters">
        <label class="search"><VIcon name="search" /><input v-model="keyword" placeholder="搜索博主名称或标签" aria-label="搜索博主" /></label>
        <button type="button" class="chip" :class="{ active: tagId === null }" @click="tagId = null">全部</button>
        <button v-for="t in tags" :key="t.id" type="button" class="chip" :class="{ active: tagId === t.id }" @click="tagId = t.id">{{ t.name }}</button>
      </div>
      <div class="listbar"><p class="muted">共 {{ list.length }} 位博主</p>
        <CollectionLayoutSwitch v-model="layout" label="博主排列方式" />
      </div>
      <ContentTransition :view-key="`${layout}:${tagId ?? 'all'}`" :pending="!library.loaded">
        <div v-if="!library.loaded" class="skeleton" style="height: 200px" />
      <div v-else-if="!list.length" class="empty card"><VIcon name="creator" :size="32" />还没有博主，粘贴抖音主页链接即可添加<button type="button" class="btn primary" @click="drawer = true">添加博主</button></div>
      <div class="creator-list" :class="layout">
      <article v-for="c in list" :key="c.id" class="creator card" role="link" tabindex="0" :aria-label="`查看 ${c.nickname} 的资料`" @click="router.push(`/creators/${c.id}`)" @keydown.enter.self="router.push(`/creators/${c.id}`)" @keydown.space.self.prevent="router.push(`/creators/${c.id}`)">
        <UserAvatar :src="c.avatarUrl" :name="c.nickname" :size="layout === 'compact' ? 44 : 72" />
        <div class="who">
          <h2>{{ c.nickname }}</h2>
          <div class="row"><span v-for="t in c.tags" :key="t" class="chip">{{ t }}</span><span v-if="!c.tags.length" class="muted">未设置标签</span></div>
          <a :href="c.homeUrl" target="_blank" rel="noreferrer" class="row src" @click.stop><span class="dy">抖</span>抖音主页<VIcon name="link" :size="14" /></a>
        </div>
        <div class="stats">
          <div><span class="muted"><VIcon name="film" :size="15" /> 已收录作品</span><strong>{{ c.referenceCount }}</strong></div>
          <div><span class="muted"><VIcon name="check-circle" :size="15" /> 已分析</span><strong>{{ c.analyzedCount }}</strong></div>
          <div class="wide muted"><VIcon name="clock" :size="15" /> 最近同步 {{ dateTime(c.syncedAt) }}</div>
          <div class="wide muted"><VIcon name="layers" :size="15" /> 覆盖 {{ coverage(c.syncStatus) }}<template v-if="c.videoCount !== null"> · 主页显示 {{ c.videoCount }} 条</template></div>
        </div>
        <div class="ops" @click.stop>
          <button type="button" class="btn soft" @click="router.push({ path: '/workbench/new', query: { creator: String(c.id) } })"><VIcon name="play" />以此博主创作</button>
          <button type="button" class="btn" :disabled="c.syncStatus === 'SYNCING'" @click="sync(c.id)"><VIcon name="refresh" />{{ c.syncStatus === "SYNCING" ? "同步中…" : "更新目录" }}</button>
        </div>
      </article>
      </div>
      </ContentTransition>
    </div>
    <ModalDialog :open="drawer" title="添加博主" :width="820" @close="closeAdd">
      <div class="add">
      <div class="steps">
      <h3><span class="step">1</span>填写抖音主页链接</h3>
      <label class="search big"><VIcon name="link" /><input v-model="link" placeholder="请粘贴博主的抖音主页链接" aria-label="抖音主页链接" @keydown.enter="parse" /></label>
      <button type="button" class="btn primary lg full" :disabled="busy || !link.trim()" @click="parse">{{ busy && !preview ? "解析中…" : "解析主页" }}</button>
      <h3><span class="step">2</span>确认博主信息</h3>
      <div v-if="preview" class="pv">
        <UserAvatar :src="preview.avatarUrl" :name="preview.nickname" :size="88" />
        <div><strong class="pvname">{{ preview.nickname }}</strong>
          <p class="muted small">{{ preview.signature || "（无简介）" }}</p>
          <p class="muted small">粉丝 {{ preview.followerCount ?? "未获取" }} · 作品 {{ preview.videoCount ?? "未获取" }}</p>
          <span v-if="preview.existingCreatorId" class="tag">已在博主库，不重复占位</span>
          <span v-if="preview.guest" class="tag warn">访客身份：仅能取得部分作品</span></div>
      </div>
      <div v-else class="pv muted">解析成功后在此确认</div>
      <input v-model="newTags" class="input" placeholder="标签（可选，用空格分隔，如：美妆护肤 测评）" aria-label="标签" />
      <h3><span class="step">3</span>添加到博主库</h3>
      <button type="button" class="btn primary lg full" :disabled="busy || !preview" @click="add">添加到博主库</button>
      </div>
      <div class="side">
      <div v-if="usage" class="cap">
        <div class="row"><VIcon name="creator" /> 博主容量 <strong>{{ usage.creators }} / {{ usage.creatorLimit }}</strong></div>
        <div class="bar"><span :style="{ width: Math.min(100, (usage.creators / Math.max(1, usage.creatorLimit)) * 100) + '%' }" /></div>
        <p class="muted small">{{ usage.creators >= usage.creatorLimit ? "已达上限：可移出部分博主或升级会员；已有资料仍可查看" : `可继续添加 ${usage.creatorLimit - usage.creators} 位博主` }}</p>
      </div>
      <div class="cap">
        <div class="row"><VIcon name="shield" /> 抖音账号：<strong>{{ connection?.availableCount ? `${connection.availableCount} 个可用` : connection?.accountCount ? '需要登录或验证' : '未连接（访客）' }}</strong></div>
        <p class="muted small">在账号管理中扫码或使用账号密码登录。多个可用账号可按任务轮流分配。</p>
        <button type="button" class="btn sm" @click="connect">管理抖音账号</button>
      </div>
      </div>
      </div>
    </ModalDialog>
  </div>
</template>

<style scoped>
.layout { display: flex; height: 100%; }
.page { flex: 1; }
.filters { display: flex; gap: 10px; align-items: center; flex-wrap: wrap; margin-bottom: 10px; }
.search { display: flex; align-items: center; gap: 8px; height: 46px; padding: 0 14px; width: 320px; border: 1px solid var(--border); border-radius: 10px; background: var(--surface); color: var(--muted); }
.search input { border: 0; outline: none; flex: 1; font-size: 15px; background: transparent; }
.search.big { width: 100%; height: 50px; }
.listbar { display: flex; align-items: center; justify-content: space-between; gap: 16px; margin: 14px 0; }
.creator-list { display: grid; gap: 14px; padding-bottom: 16px; }
.creator { display: grid; grid-template-columns: 72px minmax(150px, 1fr) minmax(200px, 1.2fr) 168px; align-items: center; gap: 20px; padding: 22px 24px; box-shadow: none; cursor: pointer; transition: border-color .18s, box-shadow .18s; }
.creator:hover { border-color: var(--accent); box-shadow: var(--shadow); }
.who { min-width: 0; }
.who h2 { overflow-wrap: anywhere; }
.cards { grid-template-columns: repeat(auto-fill, minmax(280px, 1fr)); }
.cards .creator { display: flex; flex-direction: column; align-items: flex-start; gap: 16px; }
.cards .who, .cards .stats, .cards .ops { width: 100%; }
.cards .stats { border-left: 0; border-top: 1px solid var(--border); padding: 16px 0 0; }
.cards .ops { flex-direction: row; margin-top: auto; flex-wrap: wrap; }
.compact .creator { grid-template-columns: 44px minmax(160px, 1fr) minmax(200px, 1fr) auto; padding: 14px 18px; gap: 16px; }
.compact .who h2 { font-size: 17px; }
.compact .src, .compact .wide { display: none; }
.compact .stats strong { display: inline; font-size: 18px; margin-left: 8px; }
.compact .ops { flex-direction: row; }
@media (max-width: 1250px) { .list .creator { grid-template-columns: 72px 1fr auto; } .list .stats { grid-column: 2; border: 0; padding: 0; } .list .ops { grid-column: 3; grid-row: 1 / 3; } .compact .stats { display: none; } }
.who h2 { margin: 0 0 8px; font-size: 21px; }
.src { color: var(--text-2); margin-top: 10px; font-size: 14px; }
.dy { width: 20px; height: 20px; border-radius: 5px; background: #111; color: #fff; font-size: 11px; display: grid; place-items: center; }
.stats { display: grid; grid-template-columns: 1fr 1fr; gap: 10px 20px; padding-left: 22px; border-left: 1px solid var(--border); }
.stats strong { display: block; font-size: 24px; margin-top: 4px; }
.stats span { display: inline-flex; align-items: center; gap: 4px; }
.wide { grid-column: span 2; display: flex; align-items: center; gap: 4px; font-size: 13.5px; }
.ops { display: flex; flex-direction: column; gap: 8px; }
.add { display: grid; grid-template-columns: 1.35fr 1fr; gap: 22px; }
.steps, .side { display: flex; flex-direction: column; gap: 12px; }
h3 { display: flex; align-items: center; gap: 10px; font-size: 16px; margin: 4px 0 0; }
.step { width: 28px; height: 28px; border-radius: 50%; background: var(--primary-soft); color: var(--primary-text); display: grid; place-items: center; font-size: 14px; }
.full { width: 100%; }
.pv { display: flex; gap: 16px; padding: 16px; border-radius: 12px; background: var(--surface-soft); min-height: 90px; align-items: center; }
.pvname { font-size: 18px; }
.small { font-size: 13px; margin: 4px 0; }
.cap { border: 1px solid var(--border); border-radius: 12px; padding: 14px; }
.bar { height: 10px; border-radius: 6px; background: var(--surface-muted); margin: 10px 0 6px; overflow: hidden; }
.bar span { display: block; height: 100%; background: var(--accent); }
</style>
