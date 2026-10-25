<script setup lang="ts">
import { computed, onScopeDispose, ref, watch } from "vue";
import { useFrames } from "@/composables/useFrames";
import VIcon from "@/components/common/VIcon.vue";
import FrameThumbnail from "@/components/common/FrameThumbnail.vue";
import ReferenceAnalysisAction from "./ReferenceAnalysisAction.vue";
import { referenceApi } from "@/api/modules";
import { errorMessage } from "@/api/http";
import { useToast } from "@/stores/toast";
import { useSession } from "@/stores/session";
import type { AnalysisReport, Creator, ReferenceVideo, TaskRow } from "@/types/content";
import { count, dateOnly, duration } from "@/utils/format";

/** 复刻模式右上区：选定参考视频的内容与关键片段；未选时可从参考库选择或粘贴具体视频链接（不强制添加博主）。 */
const props = defineProps<{ referenceVideoId: number | null; creator: Creator | null; selectionBusy?: boolean; picking?: boolean;
  modelId?: number | null; modelSupportsImages?: boolean }>();
const emit = defineEmits<{ pick: [id: number]; changeReference: []; cancel: []; analysisCompleted: [] }>();
const toast = useToast();
const session = useSession();
const reference = ref<ReferenceVideo | null>(null);
const report = ref<AnalysisReport | null>(null);
const latestTask = ref<TaskRow | null>(null);
const frameTimes = computed(() => (report.value?.shots ?? []).map((s) => (s.startSec ?? 0) + 0.2));
const frames = useFrames(computed(() => props.referenceVideoId), frameTimes);
const candidates = ref<ReferenceVideo[]>([]);
const link = ref("");
const adding = ref(false);
const mediaBusy = ref(false);
const busy = computed(() => adding.value || mediaBusy.value);
const playing = ref(false);
const playbackUrl = ref<string | null>(null);
const playbackError = ref("");
let mediaController: AbortController | null = null;
let playbackRetries = 0;
const choosing = computed(() => props.picking || props.referenceVideoId === null);
const loading = ref(false);
const listLoading = ref(false);
const analysisLoading = ref(false);
const loadError = ref("");
const reportError = ref("");
const listError = ref("");
let referenceRequest = 0;
let choiceRequest = 0;
onScopeDispose(() => { referenceRequest++; choiceRequest++; mediaController?.abort(); });

async function loadReference(): Promise<void> {
  const current = ++referenceRequest;
  const id = props.referenceVideoId;
  reference.value = null;
  report.value = null;
  latestTask.value = null;
  playing.value = false;
  playbackUrl.value = null;
  playbackError.value = "";
  playbackRetries = 0;
  mediaController?.abort();
  mediaBusy.value = false;
  loadError.value = "";
  reportError.value = "";
  loading.value = id !== null && session.profile !== null;
  analysisLoading.value = false;
  if (!id || session.profile === null) return;
  try {
    const video = await referenceApi.get(id);
    if (current !== referenceRequest) return;
    reference.value = video;
    playbackUrl.value = video.mediaUrl;
  } catch (cause) {
    if (current === referenceRequest) loadError.value = errorMessage(cause);
    return;
  } finally {
    if (current === referenceRequest) loading.value = false;
  }
  analysisLoading.value = true;
  try {
    const list = await referenceApi.analyses(id);
    if (current !== referenceRequest) return;
    latestTask.value = list.latestTask;
    const latest = list.versions[0];
    if (latest) {
      const analysis = await referenceApi.analysis(latest.id);
      if (current === referenceRequest) report.value = analysis.report;
    }
  } catch (cause) {
    if (current === referenceRequest) reportError.value = errorMessage(cause);
  } finally {
    if (current === referenceRequest) analysisLoading.value = false;
  }
}
watch([() => props.referenceVideoId, () => session.profile?.id], () => { void loadReference(); }, { immediate: true, flush: "sync" });
let pickerReferenceId: number | null = null;
watch(choosing, (open, wasOpen) => {
  if (open) pickerReferenceId = props.referenceVideoId;
  else if (wasOpen && props.referenceVideoId !== null && props.referenceVideoId === pickerReferenceId) {
    void loadReference();
  }
}, { immediate: true, flush: "sync" });

async function loadCandidates(): Promise<void> {
  const current = ++choiceRequest;
  candidates.value = [];
  listError.value = "";
  listLoading.value = false;
  adding.value = false;
  if (!choosing.value || session.profile === null) return;
  mediaController?.abort();
  mediaBusy.value = false;
  listLoading.value = true;
  try {
    const result = await referenceApi.list({ creatorId: props.creator?.id ?? null, pageSize: 20 });
    if (current === choiceRequest) candidates.value = result.list;
  } catch (cause) {
    if (current === choiceRequest) listError.value = errorMessage(cause);
  } finally {
    if (current === choiceRequest) listLoading.value = false;
  }
}
watch([choosing, () => props.creator?.id, () => session.profile?.id], () => { void loadCandidates(); }, { immediate: true, flush: "sync" });

async function addLink(): Promise<void> {
  if (!link.value.trim() || busy.value || props.selectionBusy) return;
  const current = choiceRequest;
  adding.value = true;
  try {
    const added = await referenceApi.add(link.value.trim());
    if (current !== choiceRequest || !choosing.value) return;
    link.value = "";
    emit("pick", added.id);
  } catch (e) {
    if (current === choiceRequest) toast.error(errorMessage(e));
  } finally {
    if (current === choiceRequest) adding.value = false;
  }
}

async function play(refresh = false): Promise<void> {
  if (!reference.value || mediaBusy.value) return;
  if (!refresh) playbackRetries = 0;
  const current = referenceRequest;
  playbackError.value = "";
  if (!playbackUrl.value || refresh) {
    mediaController?.abort();
    const controller = new AbortController();
    mediaController = controller;
    mediaBusy.value = true;
    try {
      const playback = await referenceApi.playback(reference.value.id, refresh, controller.signal);
      if (current !== referenceRequest || controller.signal.aborted) return;
      playbackUrl.value = playback.url;
    } catch (e) {
      if (current === referenceRequest && !controller.signal.aborted) playbackError.value = errorMessage(e);
      return;
    } finally {
      if (current === referenceRequest && !controller.signal.aborted) mediaBusy.value = false;
    }
  }
  playing.value = true;
}
function playbackFailed(): void {
  playing.value = false;
  playbackUrl.value = null;
  if (playbackRetries++ === 0) void play(true);
  else playbackError.value = "视频暂未加载成功，请重试播放。";
}
function pick(id: number): void { if (!props.selectionBusy && !busy.value) emit('pick', id); }
function changeReference(): void { if (!props.selectionBusy && !adding.value) emit('changeReference'); }
function cancel(): void { if (!props.selectionBusy) emit('cancel'); }
function analysisCompleted(): void {
  void loadReference();
  emit('analysisCompleted');
}
</script>

<template>
  <div class="ref">
    <div class="head"><h2 class="section-title">参考视频内容</h2><VIcon name="search" class="muted" /></div>
    <template v-if="!choosing">
      <div v-if="loading" class="muted small pad" role="status">正在加载参考视频…</div>
      <div v-else-if="loadError" class="small pad" role="alert">{{ loadError }} <button type="button" class="link-btn" @click="loadReference">重新加载</button></div>
      <template v-if="reference">
      <div class="main">
        <div class="cover">
          <video v-if="playing && playbackUrl" :src="playbackUrl" controls autoplay @error="playbackFailed" />
          <img v-else-if="reference.coverUrl" :src="reference.coverUrl" :alt="reference.title" />
          <span v-if="!playing" class="dur">{{ duration(reference.durationMs) }}</span>
        </div>
        <div class="grow info">
          <div class="t ellipsis2">{{ reference.title }}</div>
          <div class="muted small">{{ reference.sourceAuthorName ?? "作者未知" }}</div>
          <div class="muted small">{{ dateOnly(reference.publishedAt) }} · 点赞 {{ count(reference.likeCount) }}</div>
          <button type="button" class="btn sm" :disabled="busy" @click="play()"><VIcon name="play-fill" :size="14" />{{ mediaBusy ? "连接中…" : playbackError ? "重试播放" : "播放原视频" }}</button>
          <span v-if="playbackError" class="small" role="alert">{{ playbackError }}</span>
        </div>
      </div>
      <h3>视频关键片段</h3>
      <div class="scroll">
        <div v-if="analysisLoading" class="muted small pad" role="status">正在加载分析…</div>
        <div v-else-if="reportError" class="small pad" role="alert">{{ reportError }} <button type="button" class="link-btn" @click="loadReference">重新加载分析</button></div>
        <ReferenceAnalysisAction v-else-if="!report" :reference-video="reference" :latest-task="latestTask" :model-id="modelId ?? null"
                                 :model-supports-images="modelSupportsImages ?? false" :disabled="selectionBusy" @completed="analysisCompleted" />
        <div v-else-if="!report.shots?.length" class="muted small pad">此分析版本没有可展示的关键片段。</div>
        <div v-for="(s, i) in report?.shots ?? []" :key="i" class="seg">
          <span class="fr"><FrameThumbnail :frame="frames.preview((s.startSec ?? 0) + 0.2)" :label="`片段 ${i + 1} 封面`" />
            <small>{{ duration((s.startSec ?? 0) * 1000) }}</small></span>
          <div class="grow"><div class="t">{{ s.subject || s.framing || `片段 ${i + 1}` }}</div><div class="muted small">{{ s.action || s.scene || "未描述" }}</div></div>
        </div>
      </div>
      </template>
      <button type="button" class="link-btn small change" :disabled="selectionBusy || adding" @click="changeReference">更换参考 <VIcon name="arrow-right" :size="14" /></button>
    </template>
    <template v-else>
      <div v-if="referenceVideoId" class="choice-heading"><span class="small">选择新的参考视频</span><button type="button" class="link-btn small" :disabled="selectionBusy" @click="cancel">取消更换</button></div>
      <div class="paste">
        <input v-model="link" class="input" placeholder="粘贴抖音视频链接或分享文案" aria-label="参考视频链接" @keydown.enter="addLink" />
        <button type="button" class="btn primary" :disabled="busy || selectionBusy || !link.trim()" @click="addLink">{{ busy ? "解析中…" : "解析" }}</button>
      </div>
      <p class="muted small">单视频复刻不需要把作者加入博主库；收录不扣积分。</p>
      <div class="scroll">
        <div v-if="listLoading" class="muted small pad" role="status">正在加载参考视频…</div>
        <div v-else-if="listError" class="small pad" role="alert">{{ listError }} <button type="button" class="link-btn" @click="loadCandidates">重新加载</button></div>
        <div v-else-if="!candidates.length" class="muted small pad">参考视频库为空</div>
        <button v-for="v in candidates" :key="v.id" type="button" class="pick" :disabled="selectionBusy || busy" @click="pick(v.id)">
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
.choice-heading { display: flex; align-items: center; justify-content: space-between; gap: 10px; margin-top: 14px; }
.pick { width: 100%; display: flex; align-items: center; gap: 10px; padding: 8px; border: 0; background: none; border-radius: 8px; text-align: left; }
.pick:hover { background: var(--bg-mint); }
.mini { width: 54px; height: 36px; border-radius: 6px; overflow: hidden; background: var(--surface-muted); flex: none; }
.mini img { width: 100%; height: 100%; object-fit: cover; }
</style>
