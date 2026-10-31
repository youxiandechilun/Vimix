<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from "vue";
import VIcon from "@/components/common/VIcon.vue";
import { workbenchApi } from "@/api/modules";
import { ApiError, errorMessage, getToken } from "@/api/http";
import type { ProjectImportHistory } from "@/types/project-import";
import { dateTime } from "@/utils/format";

/** Imported projects remain editable; source execution history is a read-only projection. */
const props = defineProps<{ projectId: number | null; ownerId: number | null }>();
const history = ref<ProjectImportHistory | null>(null);
const error = ref("");
const finishedFilms = computed(() => history.value?.tasks.filter(task => task.taskType === 'COMPOSE' && task.status === 'SUCCEEDED').flatMap(task => task.candidates.filter(candidate => candidate.kind === 'VIDEO' && (candidate.workId || candidate.url))).slice(-3) ?? []);
const expanded = ref(false);
const filmOpen = ref(false);
const filmDimensions = ref<Record<number, { width: number; height: number }>>({});
function readDimensions(id: number, event: Event): void {
  const video = event.target as HTMLVideoElement;
  if (video.videoWidth > 0 && video.videoHeight > 0) filmDimensions.value[id] = { width: video.videoWidth, height: video.videoHeight };
}
let controller: AbortController | null = null;
let epoch = 0;
const statuses: Record<string,string> = { SUCCEEDED: "已完成", PARTIAL: "部分完成", FAILED: "失败", CANCELLED: "已取消",
  UNKNOWN: "待核实", RUNNING: "进行中", QUEUED: "排队中", PASS: "通过", REWORK: "需返工", NEEDS_REVIEW: "待核对",
  ACCEPTED: "原用户已接受", PENDING: "待处理", EXPIRED: "已到期", SAVED: "已保存", AVAILABLE: "可查看" };
const taskTypes: Record<string,string> = { GENERATE: "媒体生成", COMPOSE: "视频合成", CHAT: "方案对话", STUDIO: "设定与分镜",
  VIDEO_REVIEW: "视频内容验收", SPEECH: "配音", ANALYSIS: "视频分析" };
const statusText = (value: string) => statuses[value] ?? value;
const taskText = (value: string) => taskTypes[value] ?? value;
const safeUrl = (value: string | null) => value && (/^https?:\/\//i.test(value) || /^\/(?!\/)/.test(value)) ? value : undefined;

async function load(): Promise<void> {
  controller?.abort();
  const currentEpoch = ++epoch, id = props.projectId, owner = props.ownerId, token = getToken();
  history.value = null; error.value = ""; expanded.value = false; filmOpen.value = false; filmDimensions.value = {};
  if (!id || !owner) return;
  controller = new AbortController();
  const signal = controller.signal;
  const current = () => epoch === currentEpoch && !signal.aborted && id === props.projectId
    && owner === props.ownerId && token === getToken();
  try {
    const result = await workbenchApi.importHistory(id, signal);
    if (current()) history.value = result;
  } catch (cause) {
    if (current() && !(cause instanceof ApiError && cause.status === 404)) error.value = errorMessage(cause);
  }
}
watch(() => [props.projectId, props.ownerId], () => { void load(); }, { immediate: true });
onBeforeUnmount(() => { epoch++; controller?.abort(); });
</script>

<template>
  <section v-if="history || error" class="import-history" aria-label="导入前的生成记录">
    <p v-if="error" class="history-error" role="alert">{{ error }} <button class="link-btn" type="button" @click="load">重新读取生成记录</button></p>
    <template v-if="history">
      <section v-if="finishedFilms.length" class="finished-films" aria-label="项目完整成片">
        <header class="film-heading"><VIcon name="film" :size="16" /><strong>完整成片</strong><span class="film-ready"><VIcon name="check-circle" :size="14" />已合成</span><button class="btn sm" type="button" :aria-expanded="filmOpen" @click="filmOpen = !filmOpen"><VIcon :name="filmOpen ? 'chevron-up' : 'play'" :size="14" />{{ filmOpen ? '收起成片' : '播放成片' }}</button><RouterLink v-if="finishedFilms[finishedFilms.length-1]?.workId" class="film-link" :to="'/works/' + finishedFilms[finishedFilms.length-1]!.workId">查看与下载<VIcon name="arrow-right" :size="14" /></RouterLink></header>
        <div v-if="filmOpen" class="film-grid"><article v-for="film in finishedFilms" :key="film.sourceCandidateId" class="film-card">
          <div class="film-preview"><video v-if="safeUrl(film.url)" :src="safeUrl(film.url)" controls preload="metadata" :aria-label="film.title || '完整成片'" @loadedmetadata="readDimensions(film.sourceCandidateId, $event)" /></div>
          <div class="film-copy"><strong :title="film.title">{{ film.title || '完整视频' }}</strong><span v-if="filmDimensions[film.sourceCandidateId]">{{ filmDimensions[film.sourceCandidateId]!.width > filmDimensions[film.sourceCandidateId]!.height ? '横屏' : filmDimensions[film.sourceCandidateId]!.width < filmDimensions[film.sourceCandidateId]!.height ? '竖屏' : '方形' }} · {{ filmDimensions[film.sourceCandidateId]!.width }} × {{ filmDimensions[film.sourceCandidateId]!.height }}</span><RouterLink v-if="film.workId" class="film-link" :to="'/works/' + film.workId">查看成片与下载<VIcon name="arrow-right" :size="14" /></RouterLink></div>
        </article></div>
      </section>
      <button class="history-toggle" type="button" :aria-expanded="expanded" @click="expanded = !expanded">
        <span aria-hidden="true">{{ expanded ? '▾' : '▸' }}</span><strong>导入前的生成记录</strong><span>{{ history.tasks.length }} 项</span>
      </button>
      <div v-if="expanded" class="history-content">
        <p class="history-origin">原项目 #{{ history.sourceProjectId }} · {{ dateTime(history.importedAt) }} 导入</p>
        <p v-if="!history.tasks.length" class="muted">原项目没有生成任务。</p>
        <details v-for="task in history.tasks" :key="task.id" class="source-task">
          <summary><span>{{ taskText(task.taskType) }} · 来源任务 #{{ task.id }}</span><span>{{ statusText(task.status) }}</span></summary>
          <p class="muted">{{ dateTime(task.createdAt) }}<template v-if="task.progressTotal != null"> · 已处理 {{ task.progressDone ?? 0 }} / {{ task.progressTotal }}</template></p>
          <p v-if="task.errorMessage" class="task-error">{{ task.errorMessage }}</p>
          <details v-for="review in task.qualityReviews" :key="review.stepId" class="source-review">
            <summary>内容验收 · {{ statusText(review.state) }}</summary>
            <p v-if="review.summary">{{ review.summary }}</p>
            <p v-for="check in review.checks" :key="check.name"><strong>{{ check.name }} · {{ statusText(check.result) }}</strong><br />{{ check.detail }}</p>
          </details>
          <div v-if="task.candidates.length" class="history-media">
            <figure v-for="media in task.candidates" :key="media.sourceCandidateId">
              <img v-if="safeUrl(media.url) && media.kind === 'IMAGE'" :src="safeUrl(media.url)" :alt="media.title" loading="lazy" />
              <video v-else-if="safeUrl(media.url) && media.kind === 'VIDEO'" :src="safeUrl(media.url)" :aria-label="media.title" controls preload="none" />
              <audio v-else-if="safeUrl(media.url) && media.kind === 'AUDIO'" :src="safeUrl(media.url)" :aria-label="media.title" controls preload="none" />
              <figcaption>{{ media.title }}<span v-if="!safeUrl(media.url)"> · {{ media.unavailableReason || statusText(media.status) }}</span></figcaption>
            </figure>
          </div>
        </details>
      </div>
    </template>
  </section>
</template>

<style scoped>
/* The result entry stays compact; opening it creates an intentional viewing area. */
.finished-films { padding:10px 16px;border-bottom:1px solid var(--border); }
.film-heading { display:flex;align-items:center;gap:10px;min-height:32px;font-size:13px;color:var(--text);flex-wrap:wrap; }
.film-heading>strong { font-weight:500; }.film-ready { display:inline-flex;align-items:center;gap:5px;color:var(--muted);font-size:12px;margin-right:auto; }
.film-grid { display:grid;gap:20px;margin-top:14px;max-height:60vh;overflow:auto; }
.film-card { min-width:0; }
.film-preview { display:flex;justify-content:center;align-items:center;padding:16px;background:var(--surface-soft);border:1px solid var(--border);border-radius:10px; }
.film-preview video { display:block;width:auto;height:auto;max-width:100%;max-height:min(48vh,520px);object-fit:contain;border-radius:6px;background:#111; }
.film-copy { display:flex;align-items:center;gap:12px;padding:10px 0 2px;min-width:0;font-size:12px;flex-wrap:wrap; }.film-copy>strong { min-width:0;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;font-weight:500; }.film-copy>span { color:var(--muted); }.film-copy>.film-link { margin-left:auto; }
.film-link { display:inline-flex;align-items:center;gap:6px;font-size:12px;white-space:nowrap;text-decoration:none;color:var(--text-2); }.film-link:hover { color:var(--text);text-decoration:underline; }
@media(max-width:700px) { .film-heading { gap:8px; }.film-preview { padding:8px; }.film-copy>.film-link { margin-left:0; } }

.import-history{flex:none;margin:12px 24px;border:1px solid var(--border);border-radius:12px;background:var(--surface)}
.history-toggle{display:flex;align-items:center;gap:12px;width:100%;padding:12px 16px;text-align:left;background:none;border:0;color:inherit;cursor:pointer}
.history-toggle>span:last-child,.history-origin{color:var(--muted);font-size:13px}
.history-content{padding:0 16px 16px;max-height:52vh;overflow:auto;scrollbar-width:none}.history-content::-webkit-scrollbar{display:none}
.history-origin{margin:0 0 12px}.source-task{border-top:1px solid var(--border);padding:12px 0}.source-task>summary{display:flex;justify-content:space-between;gap:16px;cursor:pointer}
.source-task p{white-space:pre-wrap;overflow-wrap:anywhere;line-height:1.65}.source-review{margin:12px 0}.source-review summary{cursor:pointer}.source-review p{font-size:13px}
.history-error{padding:0 16px}.history-error,.task-error{color:var(--danger)}
.history-media{display:flex;gap:12px;flex-wrap:wrap}.history-media figure{margin:0;max-width:280px;min-width:120px}.history-media img,.history-media video{display:block;max-width:100%;max-height:320px;border-radius:8px;object-fit:contain}.history-media audio{max-width:100%}.history-media figcaption{margin-top:6px;font-size:13px;overflow-wrap:anywhere}
</style>
