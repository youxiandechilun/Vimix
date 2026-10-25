<script setup lang="ts">
import { computed, onScopeDispose, ref, watch } from "vue";
import VIcon from "@/components/common/VIcon.vue";
import ReplaceModeBar from "./ReplaceModeBar.vue";
import { referenceApi } from "@/api/modules";
import { useSession } from "@/stores/session";
import type { ReferenceVideo, ReplaceMode } from "@/types/content";
import { duration } from "@/utils/format";

/** UI-05：参考视频复刻会话顶部的参考卡片：所选参考、保留与修改范围、替换子模式。 */
const props = defineProps<{ referenceVideoId: number | null; replaceMode: ReplaceMode; busy?: boolean }>();
const emit = defineEmits<{ replace: [mode: ReplaceMode]; changeReference: [] }>();
const video = ref<ReferenceVideo | null>(null);
const session = useSession();
let request = 0;
onScopeDispose(() => { request++; });

watch([() => props.referenceVideoId, () => session.profile?.id], async ([id, owner]) => {
  const current = ++request;
  video.value = null;
  if (!id || owner === undefined) return;
  const result = await referenceApi.get(id).catch(() => null);
  if (current === request) video.value = result;
}, { immediate: true, flush: "sync" });

const change = computed(() => ({ NONE: "主题与文案", PERSON: "出镜人物", PRODUCT: "商品与结尾", BOTH: "人物与商品" })[props.replaceMode]);
const ANALYSIS: Record<string, string> = { DONE: "已分析", PARTIAL: "部分分析", RUNNING: "分析中", FAILED: "分析失败", NONE: "未分析" };
</script>

<template>
  <div class="brief">
    <div v-if="!referenceVideoId" class="card ref empty-ref"><VIcon name="link" />尚未选择参考视频
      <button type="button" class="link-btn" :disabled="busy" @click="emit('changeReference')">选择参考 <VIcon name="arrow-right" :size="14" /></button></div>
    <div v-else class="card ref">
      <span class="cover"><img v-if="video?.coverUrl" :src="video.coverUrl" :alt="video.title" /><small v-if="video?.durationMs">{{ duration(video.durationMs) }}</small></span>
      <div class="grow meta"><strong class="ellipsis">{{ video?.title ?? "参考视频" }}</strong>
        <span class="muted">{{ video?.sourceAuthorName ?? "" }}<span class="st" :class="{ ok: video?.analysisStatus === 'DONE' }">
          <VIcon :name="video?.analysisStatus === 'DONE' ? 'check-circle' : 'info'" :size="14" />{{ ANALYSIS[video?.analysisStatus ?? "NONE"] }}</span></span></div>
      <button type="button" class="link-btn" :disabled="busy" @click="emit('changeReference')">更换参考 <VIcon name="arrow-right" :size="14" /></button>
    </div>
    <div class="chips"><span class="chip">保留：镜头节奏与结构</span><span class="chip">修改：{{ change }}</span></div>
    <ReplaceModeBar :value="replaceMode" @change="(m) => emit('replace', m)" />
  </div>
</template>

<style scoped>
.brief { display: flex; flex-direction: column; gap: 12px; margin: 0 0 18px 64px; max-width: 700px; }
.ref { display: flex; align-items: center; gap: 16px; padding: 12px 18px 12px 12px; box-shadow: none; }
.empty-ref { gap: 10px; color: var(--text-2); }
.empty-ref .link-btn { margin-left: auto; }
.cover { position: relative; width: 120px; height: 66px; border-radius: 8px; overflow: hidden; background: var(--surface-muted); flex: none; }
.cover img { width: 100%; height: 100%; object-fit: cover; }
.cover small { position: absolute; right: 4px; bottom: 4px; background: rgba(0, 0, 0, .55); color: #fff; font-size: 11.5px; padding: 0 5px; border-radius: 4px; }
.meta { display: flex; flex-direction: column; gap: 8px; min-width: 0; }
.st { display: inline-flex; gap: 4px; align-items: center; margin-left: 24px; font-size: 13px; }
.st.ok { color: var(--primary-text); }
.chips { display: flex; gap: 10px; }
</style>
