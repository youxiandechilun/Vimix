<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { useFrames } from "@/composables/useFrames";
import VIcon from "@/components/common/VIcon.vue";
import { referenceApi } from "@/api/modules";
import { errorMessage } from "@/api/http";
import { useToast } from "@/stores/toast";
import type { AnalysisReport, Creator, ReferenceVideo } from "@/types/content";
import { count, dateOnly, duration } from "@/utils/format";

/** 复刻模式右上区：选定参考视频的内容与关键片段；未选时可从参考库选择或粘贴具体视频链接（不强制添加博主）。 */
const props = defineProps<{ referenceVideoId: number | null; creator: Creator | null; selectionBusy?: boolean }>();
const emit = defineEmits<{ pick: [id: number] }>();
const toast = useToast();
const reference = ref<ReferenceVideo | null>(null);
const report = ref<AnalysisReport | null>(null);
const frameTimes = computed(() => (report.value?.shots ?? []).slice(0, 12).map((s) => (s.startSec ?? 0) + 0.2));
const frames = useFrames(computed(() => props.referenceVideoId), frameTimes);
const candidates = ref<ReferenceVideo[]>([]);
const link = ref("");
const busy = ref(false);
const playing = ref(false);

watch(() => props.referenceVideoId, async (id) => {
  reference.value = null;
  report.value = null;
  playing.value = false;
  if (id) {
    reference.value = await referenceApi.get(id);
    const list = await referenceApi.analyses(id);
    const latest = list.versions[0];
    if (latest) report.value = (await referenceApi.analysis(latest.id)).report;
  } else {
    candidates.value = (await referenceApi.list({ creatorId: props.creator?.id ?? null, pageSize: 20 })).list;
  }
}, { immediate: true });

async function addLink(): Promise<void> {
  if (!link.value.trim() || busy.value || props.selectionBusy) return;
  busy.value = true;
  try {
    const added = await referenceApi.add(link.value.trim());
    link.value = "";
    emit("pick", added.id);
  } catch (e) {
    toast.error(errorMessage(e));
  } finally {
    busy.value = false;
  }
}

async function play(): Promise<void> {
  if (!reference.value) return;
  if (!reference.value.mediaUrl) {
    busy.value = true;
    try {
      reference.value = await referenceApi.fetchMedia(reference.value.id);
    } catch (e) {
      toast.error(errorMessage(e));
      return;
    } finally {
      busy.value = false;
    }
  }
  playing.value = true;
}
function pick(id: number): void { if (!props.selectionBusy) emit('pick', id); }
</script>

<template>
  <div class="ref">
    <div class="head"><h2 class="section-title">参考视频内容</h2><VIcon name="search" class="muted" /></div>
    <template v-if="reference">
      <div class="main">
        <div class="cover">
          <video v-if="playing && reference.mediaUrl" :src="reference.mediaUrl" controls autoplay />
          <img v-else-if="reference.coverUrl" :src="reference.coverUrl" :alt="reference.title" />
          <span v-if="!playing" class="dur">{{ duration(reference.durationMs) }}</span>
        </div>
        <div class="grow info">
          <div class="t ellipsis2">{{ reference.title }}</div>
          <div class="muted small">{{ reference.sourceAuthorName ?? "作者未知" }}</div>
          <div class="muted small">{{ dateOnly(reference.publishedAt) }} · 点赞 {{ count(reference.likeCount) }}</div>
          <button type="button" class="btn sm" :disabled="busy" @click="play"><VIcon name="play-fill" :size="14" />{{ reference.mediaUrl ? "播放原视频" : busy ? "获取中…" : "获取并播放" }}</button>
        </div>
      </div>
      <h3>视频关键片段</h3>
      <div class="scroll">
        <div v-if="!report?.shots?.length" class="muted small pad">尚无分析版本；可在参考视频库主动发起分析（按实际 token 计积分）。</div>
        <div v-for="(s, i) in report?.shots ?? []" :key="i" class="seg">
          <span class="fr"><img v-if="frames.at((s.startSec ?? 0) + 0.2)" :src="frames.at((s.startSec ?? 0) + 0.2)!" alt="" />
            <small>{{ duration((s.startSec ?? 0) * 1000) }}</small></span>
          <div class="grow"><div class="t">{{ s.subject || s.framing || `片段 ${i + 1}` }}</div><div class="muted small">{{ s.action || s.scene || "未描述" }}</div></div>
        </div>
      </div>
      <button type="button" class="link-btn small change" :disabled="selectionBusy" @click="pick(0)">更换参考 <VIcon name="arrow-right" :size="14" /></button>
    </template>
    <template v-else>
      <div class="paste">
        <input v-model="link" class="input" placeholder="粘贴抖音视频链接或分享文案" aria-label="参考视频链接" @keydown.enter="addLink" />
        <button type="button" class="btn primary" :disabled="busy || selectionBusy || !link.trim()" @click="addLink">{{ busy ? "解析中…" : "解析" }}</button>
      </div>
      <p class="muted small">单视频复刻不需要把作者加入博主库；收录不扣积分。</p>
      <div class="scroll">
        <div v-if="!candidates.length" class="muted small pad">参考视频库为空</div>
        <button v-for="v in candidates" :key="v.id" type="button" class="pick" :disabled="selectionBusy" @click="pick(v.id)">
          <span class="mini"><img v-if="v.coverUrl" :src="v.coverUrl" alt="" /></span>
          <span class="grow ellipsis">{{ v.title }}</span><span class="tag" :class="v.analysisStatus === 'DONE' ? '' : 'gray'">{{ v.analysisStatus === "DONE" ? "已分析" : "未分析" }}</span>
        </button>
      </div>
    </template>
  </div>
</template>

<style scoped>
.ref { display: flex; flex-direction: column; min-height: 0; height: 100%; }
.head { display: flex; justify-content: space-between; align-items: center; }
.main { display: flex; gap: 14px; margin-top: 14px; }
.cover { position: relative; width: 168px; height: 118px; border-radius: 10px; overflow: hidden; background: var(--surface-muted); flex: none; }
.cover img, .cover video { width: 100%; height: 100%; object-fit: cover; }
.dur { position: absolute; right: 6px; bottom: 6px; background: rgba(0, 0, 0, .55); color: #fff; font-size: 12px; padding: 0 6px; border-radius: 4px; }
.info { display: flex; flex-direction: column; gap: 4px; }
.t { font-weight: 600; font-size: 15px; }
.ellipsis2 { display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; }
.small { font-size: 12.5px; }
h3 { font-size: 16px; margin: 16px 0 6px; }
.scroll { flex: 1; overflow: auto; min-height: 0; }
.seg { display: flex; gap: 12px; align-items: center; padding: 8px 0; border-bottom: 1px dashed var(--border); }
.fr { position: relative; width: 104px; height: 60px; border-radius: 8px; overflow: hidden; background: var(--bg-mint); flex: none; }
.fr img { width: 100%; height: 100%; object-fit: cover; }
.fr small { position: absolute; right: 4px; bottom: 4px; background: rgba(0, 0, 0, .55); color: #fff; font-size: 11px; padding: 0 5px; border-radius: 4px; }
.pad { padding: 12px 0; }
.change { align-self: flex-end; margin-top: 6px; }
.paste { display: flex; gap: 8px; margin-top: 14px; }
.pick { width: 100%; display: flex; align-items: center; gap: 10px; padding: 8px; border: 0; background: none; border-radius: 8px; text-align: left; }
.pick:hover { background: var(--bg-mint); }
.mini { width: 54px; height: 36px; border-radius: 6px; overflow: hidden; background: var(--surface-muted); flex: none; }
.mini img { width: 100%; height: 100%; object-fit: cover; }
</style>
