<script setup lang="ts">
import { computed, nextTick, onMounted, onScopeDispose, ref, watch } from "vue";
import UserAvatar from "@/components/common/UserAvatar.vue";
import VIcon from "@/components/common/VIcon.vue";
import { creatorApi } from "@/api/modules";
import { errorMessage, getToken } from "@/api/http";
import { useSession } from "@/stores/session";
import type { Creator, CreatorDetail } from "@/types/content";
import { count, dateTime } from "@/utils/format";

const props = defineProps<{ creator: Creator | null }>();
const emit = defineEmits<{ back: [] }>();
const session = useSession();
const detail = ref<CreatorDetail | null>(null);
const fallback = ref<Creator | null>(null);
const currentCreator = computed(() => detail.value?.creator ?? fallback.value);
const loading = ref(false);
const error = ref("");
const heading = ref<HTMLElement | null>(null);
let request = 0;
let disposed = false;
let fallbackOwner = session.profile?.id;
let detailOwner: number | undefined;
let detailToken: string | null = null;

/** 仅读取当前账号已有资料；不触发同步、模型调用或会话写入。 */
async function load(): Promise<void> {
  const current = ++request;
  const id = props.creator?.id ?? null;
  const owner = session.profile?.id;
  const token = getToken();
  if (detail.value?.creator.id !== id || detailOwner !== owner || detailToken !== token) {
    detail.value = null;
    detailOwner = undefined;
  }
  error.value = "";
  loading.value = false;
  if (disposed || id === null || owner === undefined) return;
  const isCurrent = () => !disposed && current === request && id === props.creator?.id
    && owner === session.profile?.id && token === getToken();
  loading.value = true;
  try {
    const result = await creatorApi.get(id);
    if (!isCurrent()) return;
    if (result?.creator?.id !== id) throw new Error("博主资料与当前选择不匹配，请重新加载");
    detail.value = result;
    detailOwner = owner;
    detailToken = token;
  } catch (cause) {
    if (isCurrent()) error.value = errorMessage(cause);
  } finally {
    if (current === request) loading.value = false;
  }
}

watch([() => props.creator, () => session.profile?.id], ([creator, owner], previous) => {
  fallback.value = owner !== undefined && (owner === fallbackOwner || creator !== previous?.[0]) ? creator : null;
  fallbackOwner = owner;
  void load();
}, { immediate: true, flush: "sync" });
onScopeDispose(() => { disposed = true; request++; });
onMounted(async () => { await nextTick(); if (!disposed) heading.value?.focus(); });
</script>

<template>
  <section class="creator-profile" aria-label="当前博主资料" :aria-busy="loading">
    <div class="profile-heading"><h2 ref="heading" class="section-title" tabindex="-1">博主资料</h2><button type="button" class="link-btn small" @click="emit('back')"><VIcon name="arrow-left" :size="14" />返回创作资料</button></div>
    <div v-if="loading" class="profile-loading" role="status">正在读取博主资料…</div>
    <div v-if="error" class="profile-error" role="alert"><p>资料刷新失败：{{ error }}</p><button type="button" class="btn sm" @click="load">重新加载</button></div>
    <div v-if="currentCreator" class="profile-body">
      <div class="identity"><UserAvatar :src="currentCreator.avatarUrl" :name="currentCreator.nickname" :size="64" /><div class="identity-name"><h3>{{ currentCreator.nickname }}</h3><span class="muted small">{{ currentCreator.category || '未分类' }}</span></div></div>
      <p class="signature">{{ currentCreator.signature || '暂无简介' }}</p>
      <dl class="profile-stats"><div><dt>粉丝</dt><dd>{{ count(currentCreator.followerCount) }}</dd></div><div><dt>主页作品</dt><dd>{{ count(currentCreator.videoCount) }}</dd></div></dl>
      <div class="profile-section"><h4>标签</h4><div v-if="currentCreator.tags.length" class="profile-tags"><span v-for="tag in currentCreator.tags" :key="tag" class="tag gray">{{ tag }}</span></div><p v-else class="muted small">暂无标签</p></div>
      <dl class="profile-facts"><div><dt>已收录视频</dt><dd>{{ count(currentCreator.referenceCount) }}</dd></div><div><dt>已分析视频</dt><dd>{{ count(currentCreator.analyzedCount) }}</dd></div><div><dt>创作规则</dt><dd>{{ count(currentCreator.ruleCount) }}</dd></div><div><dt>最近同步</dt><dd>{{ dateTime(currentCreator.syncedAt) }}</dd></div></dl>
      <div v-if="detail" class="profile-section"><h4>作品系列</h4><div v-if="detail.series.length" class="profile-tags"><span v-for="series in detail.series" :key="series" class="series">{{ series }}</span></div><p v-else class="muted small">暂无系列</p></div>
    </div>
    <div v-else-if="!loading && !error" class="empty profile-empty">{{ creator ? '博主资料暂不可用。' : '尚未选择博主，请先在工作台选择博主。' }}</div>
  </section>
</template>

<style scoped>
.creator-profile { height: 100%; min-height: 0; display: flex; flex-direction: column; }
.profile-heading { display: flex; align-items: center; justify-content: space-between; gap: 12px; flex: none; }
.profile-heading button { display: inline-flex; align-items: center; gap: 4px; white-space: nowrap; }
.profile-body { overflow: auto; scrollbar-gutter: stable; min-height: 0; margin: 14px -6px 0; padding: 0 6px; }
.identity { display: flex; align-items: center; gap: 14px; }
.identity-name { min-width: 0; }
h3 { font-size: 18px; font-weight: 600; line-height: 1.4; overflow-wrap: anywhere; margin: 0 0 6px; }
.signature { margin: 16px 0; color: var(--text-2); font-size: 13px; line-height: 1.7; white-space: pre-wrap; overflow-wrap: anywhere; }
.small { font-size: 12px; }
.profile-stats { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); margin: 0 0 18px; padding: 12px 0; border-top: 1px solid var(--border); border-bottom: 1px solid var(--border); gap: 14px; }
dt { color: var(--muted); font-size: 12px; }
dd { margin: 5px 0 0; color: var(--text); }
.profile-stats dd { font-size: 20px; font-weight: 600; }
.profile-section { margin-top: 18px; }
h4 { margin: 0 0 9px; font-size: 13px; font-weight: 500; }
.profile-section p { margin: 0; }
.profile-tags { display: flex; flex-wrap: wrap; gap: 7px; }
.profile-tags span { max-width: 100%; overflow-wrap: anywhere; }
.series { color: var(--text-2); font-size: 12px; padding: 2px 0; }
.series + .series::before { content: "·"; color: var(--muted); padding-right: 7px; }
.profile-facts { margin: 18px 0 0; display: flex; flex-direction: column; gap: 10px; }
.profile-facts > div { display: flex; justify-content: space-between; align-items: baseline; gap: 16px; }
.profile-facts dd { margin: 0; text-align: right; font-size: 13px; }
.profile-loading, .profile-error { padding: 12px 0; color: var(--muted); font-size: 13px; line-height: 1.6; }
.profile-error { color: var(--danger); }
.profile-empty { font-size: 13px; padding: 24px 8px; }
</style>
