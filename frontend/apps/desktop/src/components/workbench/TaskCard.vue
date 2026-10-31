<script setup lang="ts">
import { computed, ref, watch } from "vue";
import VIcon from "@/components/common/VIcon.vue";
import CandidateTile from "./CandidateTile.vue";
import DiscardedCandidates from "./DiscardedCandidates.vue";
import VideoQualityReviews from "./VideoQualityReviews.vue";
import AudioTimingRepairNote from "./AudioTimingRepairNote.vue";
import AutomaticRepairAction from "./AutomaticRepairAction.vue";
import { canRepairAudioPlan, terminalQualityPause } from "@/utils/generation-guard";
import type { CandidateView, TaskView } from "@/types/content";
import type { TaskRecoveryFeedback } from "@/composables/use-task-result-recovery";

/** 原会话中的任务卡：处理进度与成功交付分开呈现，依赖失败不得冒充已经提交。 */
const props = withDefaults(defineProps<{ task: TaskView; candidateBusyIds?: number[]; recoveryBusy?: boolean; recoveryFeedback?: TaskRecoveryFeedback }>(), { candidateBusyIds: () => [], recoveryBusy: false });
const emit = defineEmits<{ cancel: []; save: [c: CandidateView]; discard: [c: CandidateView]; select: [c: CandidateView, selected: boolean];
  restore: [c: CandidateView]; restoreAll: [candidates: CandidateView[]]; modify: [c: CandidateView]; optimize: [c: CandidateView]; chooseImage: [c: CandidateView];
  reference: [c: CandidateView]; addAudio: [c: CandidateView];
  discardRest: []; compose: []; adjust: []; adjustPlan: []; continueVideo: []; resume: []; recover: []; repairChanged: []; openPlan: [planId: number]; viewTask: [taskId: number] }>();
const expanded = ref(false), stepPage = ref(0), resultPage = ref(0);
const resultKind = ref('ALL');
const stepPages = computed(() => Math.max(1, Math.ceil(props.task.steps.length / 8)));
const pageSteps = computed(() => props.task.steps.slice(stepPage.value * 8, (stepPage.value + 1) * 8));
watch(() => props.task.id, () => { expanded.value = false; stepPage.value = 0; resultPage.value = 0; resultKind.value = 'ALL'; });
watch(stepPages, n => { stepPage.value = Math.min(stepPage.value, n - 1); });
const notSubmitted = (step: TaskView["steps"][number]) => ["DEPENDENCY_FAILED", "MEDIA_NOT_SUBMITTED", "VIDEO_QUALITY_BLOCKED", "AUDIO_TIMING_BLOCKED"].includes(step.errorCode ?? "");

const running = computed(() => ["QUEUED", "RUNNING", "CANCEL_REQUESTED"].includes(props.task.status));
const recovering = computed(() => props.recoveryBusy || props.task.recoveryInProgress === true);
const automatic = computed(() => ["AUTO", "CONTINUOUS", "SMART"].includes(props.task.generationStage ?? ''));
const audioRepair = computed(() => canRepairAudioPlan(props.task));
const qualityRepair = computed(() => terminalQualityPause(props.task));
const isImageDesign = computed(() => ["IMAGE", "POSTER", "PRODUCT_IMAGE"].includes(props.task.outputKind ?? ""));
const title = computed(() => props.task.taskType === "SPEECH" ? "生成口播配音" : props.task.taskType === "VIDEO_REVIEW" ? "视频内容验收" : props.task.outputKind === "IMAGE" ? "生成图片" : ["POSTER", "PRODUCT_IMAGE"].includes(props.task.outputKind ?? "") ? "生成宣传图片" : props.task.taskType === "COMPOSE" ? "合成成片" : props.task.generationStage === "SMART" ? "按分镜生成视频" : props.task.generationStage === "CONTINUOUS" ? "连续生成视频" : props.task.generationStage === "AUTO" ? "自动生成分镜" : props.task.generationStage === "IMAGES" ? "生成图片" : props.task.generationStage === "VIDEOS" ? "生成视频" : props.task.taskType === "REDO_SHOT" ? "重做镜头" : "生成镜头");
const stepKind = (type: string) => type === 'IMAGE' ? '图片' : type === 'SPEECH' ? '独立配音' : '视频';
const statusText = computed(() => ({
  QUEUED: "排队中", RUNNING: "进行中", SUCCEEDED: "已完成", PARTIAL: "部分完成", FAILED: "失败", UNKNOWN: "结果待核实",
  CANCEL_REQUESTED: "取消请求中", CANCELLED: "已取消",
} as Record<string, string>)[props.task.status] ?? props.task.status);
const ratio = computed(() => (props.task.progressTotal ? (props.task.progressDone ?? 0) / props.task.progressTotal : 0));
const summary = computed(() => {
  const s = props.task.steps;
  const runningStep = s.find((x) => x.status === "RUNNING");
  const queued = s.filter((x) => x.status === "QUEUED").length;
  const failed = s.filter((x) => x.status === "FAILED" && !x.resultRecovered && !notSubmitted(x)).length;
  const skipped = s.filter(notSubmitted).length;
  const parts: string[] = [];
  if (runningStep) parts.push(isImageDesign.value && runningStep.stepType === "IMAGE" ? props.task.outputKind === "IMAGE" ? "图片生成中" : "宣传图片生成中" : `镜头 ${runningStep.shotNo ?? "-"} ${stepKind(runningStep.stepType)}处理中`);
  if (queued) parts.push(`${queued} 个单位等待中`);
  if (failed) parts.push(`${failed} 个步骤未交付`);
  if (skipped) parts.push(`${skipped} 个步骤未提交`);
  return parts.join("，");
});
const taskDetail = computed(() => [summary.value, !props.task.recoveredResultCount ? props.task.errorMessage : ""]
  .filter(Boolean).join(" · ") || (running.value ? props.task.progressText : ""));
const visible = computed(() => props.task.candidates.filter((c) => c.status !== "DISCARDED"));
const filteredResults = computed(() => visible.value.filter(c => resultKind.value === 'ALL' || c.kind === resultKind.value));
const resultPages = computed(() => Math.max(1, Math.ceil(filteredResults.value.length / 6)));
const pageResults = computed(() => filteredResults.value.slice(resultPage.value * 6, (resultPage.value + 1) * 6));
watch(resultPages, n => { resultPage.value = Math.min(resultPage.value, n - 1); });
watch(resultKind, () => { resultPage.value = 0; });
const deliverySummary = computed(() => {
  const parts = [["IMAGE", "张图片"], ["VIDEO", "段视频"], ["AUDIO", "段音频"]]
    .flatMap(([kind, label]) => { const count = props.task.candidates.filter(candidate => candidate.kind === kind).length; return count ? [`${count} ${label}`] : []; });
  return parts.length ? `已交付 ${parts.join('、')}` : '尚无交付结果';
});
const resultSummary = computed(() => [
  ["IMAGE", "张图片"], ["VIDEO", "段视频"], ["AUDIO", "段音频"],
].flatMap(([kind, label]) => { const count = visible.value.filter(candidate => candidate.kind === kind).length; return count ? [`${count} ${label}`] : []; }).join("、"));
const discarded = computed(() => props.task.candidates.filter((c) => c.status === "DISCARDED"));
const hasLive = computed(() => props.task.candidates.some((c) => c.status === "AVAILABLE"));
const hasSelected = computed(() => props.task.candidates.some((c) => c.selectedForCompose && c.status === "AVAILABLE"));
const reviewImages = computed(() => !["IMAGE", "POSTER", "PRODUCT_IMAGE"].includes(props.task.outputKind ?? "") && props.task.generationStage === "IMAGES" && !running.value && ["SUCCEEDED", "PARTIAL"].includes(props.task.status) &&
  props.task.candidates.some((c) => c.kind === "IMAGE" && c.url && (c.status === "SAVED" || (c.status === "AVAILABLE" && new Date(c.expiresAt).getTime() > Date.now()))));
const selectedImages = computed(() => props.task.candidates.filter((c) => c.kind === "IMAGE" && c.selectedForVideo).length);
const stepStatus: Record<string, string> = { QUEUED: "等待", RUNNING: "处理中", SUCCEEDED: "完成", FAILED: "失败", UNKNOWN: "待核实", CANCELLED: "已取消" };
</script>

<template>
  <div class="task">
    <div class="bar card">
      <svg class="ring" viewBox="0 0 36 36" aria-hidden="true">
        <circle cx="18" cy="18" r="14" class="bg" />
        <circle cx="18" cy="18" r="14" class="fg" :class="{ spin: running && !task.progressTotal }" :stroke-dasharray="`${Math.round((running && !task.progressTotal ? 0.3 : ratio) * 88)} 88`" />
      </svg>
      <div class="grow">
        <div class="headline">
          {{ title }}<template v-if="task.progressTotal"> · 已处理 {{ task.progressDone ?? 0 }} / {{ task.progressTotal }}</template>
          <span class="tag" :class="task.status === 'FAILED' ? 'danger' : task.status === 'UNKNOWN' || task.status === 'PARTIAL' ? 'warn' : running ? 'info' : ''">{{ statusText }}</span>
          <span v-if="task.isDev" class="tag dev">开发模拟</span>
        </div>
        <div v-if="taskDetail" class="muted small">{{ taskDetail }}</div>
      </div>
      <button v-if="task.steps.length" type="button" class="link-btn" :aria-expanded="expanded" @click="expanded = !expanded">
        {{ expanded ? "收起步骤" : "展开步骤" }}<VIcon :name="expanded ? 'chevron-up' : 'chevron-down'" :size="16" />
      </button>
      <button v-if="running && task.taskType === 'CHAT'" type="button" class="link-btn muted-btn" @click="emit('cancel')">取消任务</button>
    </div>
    <ol v-if="expanded" class="steps">
      <li v-for="s in pageSteps" :key="s.stepNo">
        <span class="no">{{ s.stepNo }}</span>
        <span class="grow">{{ isImageDesign && s.stepType === 'IMAGE' ? '图片' : `镜头 ${s.shotNo ?? '-'} · ${stepKind(s.stepType)}` }}</span>
        <span class="tag" :class="s.resultRecovered ? '' : notSubmitted(s) ? 'gray' : s.status === 'FAILED' ? 'danger' : s.status === 'SUCCEEDED' ? '' : 'gray'">{{ s.resultRecovered ? '已找回' : notSubmitted(s) ? '未提交' : stepStatus[s.status] ?? s.status }}</span>
        <span v-if="s.errorMessage && !s.resultRecovered" class="muted small err">{{ s.errorMessage }}</span>
      </li>
      <li v-if="stepPages > 1" class="pager"><button class="btn sm" :disabled="stepPage === 0" @click="stepPage--">上一页</button><span>第 {{ stepPage + 1 }} / {{ stepPages }} 页 · 共 {{ task.steps.length }} 步</span><button class="btn sm" :disabled="stepPage + 1 >= stepPages" @click="stepPage++">下一页</button></li>
    </ol>
    <VideoQualityReviews :task="task" @accepted="emit('viewTask', task.id)" />
    <div v-if="automatic" class="actions">
      <span class="muted small">{{ deliverySummary }}</span>
      <button v-if="task.planVersionId" type="button" class="btn" @click="emit('openPlan', task.planVersionId)">查看原方案</button>
      <button v-if="task.continuationTaskId" type="button" class="btn soft" @click="emit('viewTask', task.continuationTaskId)">查看后续任务</button>
      <AutomaticRepairAction v-else-if="qualityRepair" :task="task" @changed="emit('repairChanged')" @view-task="emit('viewTask',$event)" />
      <button v-else-if="audioRepair" type="button" class="btn primary" :disabled="recovering || !task.planVersionId" @click="emit('adjustPlan')">调整方案</button>
      <button v-else-if="task.canResume" type="button" class="btn primary" :disabled="recovering" @click="emit('resume')"><VIcon name="play-fill" :size="14" />{{ task.audioTimingRepair?.autoAdaptable ? '自动适配并继续' : '继续生成' }}</button>
    </div>
    <AudioTimingRepairNote v-if="audioRepair" :repair="task.audioTimingRepair" />
    <div v-if="task.canRecoverResult || recovering" class="recovery-actions">
      <button type="button" class="btn soft sm" :disabled="recovering" @click="emit('recover')"><VIcon name="refresh" :size="14" />{{ recovering ? '正在核实并取回…' : '核实并找回结果' }}</button>
    </div>
    <p v-if="recoveryFeedback?.failed" class="recovery-feedback failed" role="alert">{{ recoveryFeedback.text }}</p>
    <p v-if="automatic && !task.canResume && !task.continuationTaskId && task.resumeUnavailableReason && ['PARTIAL', 'FAILED', 'UNKNOWN'].includes(task.status)" class="automatic-note muted">{{ task.resumeUnavailableReason }}</p>
    <div v-if="visible.length > 6" class="result-controls"><label>结果类型 <select v-model="resultKind" aria-label="筛选生成结果"><option value="ALL">全部</option><option value="VIDEO">视频</option><option value="IMAGE">图片</option><option value="AUDIO">音频</option></select></label><span>{{ filteredResults.length }} 项结果，每页最多 6 项</span></div>
    <details v-if="automatic && visible.length" class="process-results" >
      <summary>查看已生成结果 · {{ resultSummary }}</summary>
      <div class="tiles"><CandidateTile v-for="c in pageResults" :key="c.id" :candidate="c" :busy="candidateBusyIds.includes(c.id)" managed :allow-video-select="false" @save="emit('save', c)" @reference="emit('reference', c)" /></div>
    </details>
    <div v-else-if="visible.length" class="tiles">
      <CandidateTile v-for="c in pageResults" :key="c.id" :candidate="c" :busy="candidateBusyIds.includes(c.id)" :allow-video-select="!['IMAGE', 'POSTER', 'PRODUCT_IMAGE'].includes(task.outputKind ?? '')" @save="emit('save', c)" @discard="emit('discard', c)"
                     @select="(v) => emit('select', c, v)" @modify="emit('modify', c)" @optimize="emit('optimize', c)" @choose-image="emit('chooseImage', c)" @reference="emit('reference', c)" @add-audio="emit('addAudio', c)" />
    </div>
    <div v-if="resultPages > 1" class="pager"><button class="btn sm" :disabled="resultPage === 0" @click="resultPage--">上一页结果</button><span>{{ resultPage + 1 }} / {{ resultPages }}</span><button class="btn sm" :disabled="resultPage + 1 >= resultPages" @click="resultPage++">下一页结果</button></div>
    <DiscardedCandidates :candidates="discarded" :busy-ids="candidateBusyIds" @restore="(c) => emit('restore', c)" @restore-all="(candidates) => emit('restoreAll', candidates)" />
    <div v-if="reviewImages" class="image-review">
      <div class="review-copy"><strong>确认图片后再生成视频</strong><span class="muted">{{ selectedImages ? `已选 ${selectedImages} 张视频首帧` : '逐张选择视频首帧；需要调整时可先修改或优化。' }}</span></div>
      <button type="button" class="btn soft" :disabled="candidateBusyIds.length > 0" @click="emit('continueVideo')"><VIcon name="video" :size="16" />{{ task.taskType === 'REDO_SHOT' ? '确认图片并生成本镜视频' : '确认图片并生成视频' }}</button>
    </div>
    <div v-if="hasLive && !running" class="actions">
      <span class="grow" />
      <button type="button" class="btn" @click="emit('adjust')"><VIcon name="refresh" :size="16" />继续调整</button>
      <button v-if="hasSelected && !automatic" type="button" class="btn soft" @click="emit('compose')"><VIcon name="film" :size="16" />合成选中镜头</button>
      <button v-if="!automatic" type="button" class="btn" @click="emit('discardRest')"><VIcon name="trash" :size="16" />丢弃未选结果</button>
    </div>
    <div v-if="!running && task.status === 'SUCCEEDED'" class="done"><VIcon name="check-circle" :size="22" />{{ automatic ? '片段已生成' : '本次任务已完成' }}</div>
  </div>
</template>

<style scoped>
.pager, .result-controls { display:flex; align-items:center; gap:12px; flex-wrap:wrap; font-size:12px; color:var(--text-2); }
.steps { max-height:360px; overflow:auto; }
.tiles { max-height:460px; overflow:auto; }
.task { display: flex; flex-direction: column; gap: 10px; width: 100%; min-width: 0; }
.bar { display: flex; align-items: center; gap: 14px; padding: 14px 18px; border-radius: 12px; box-shadow: none; }
.ring { width: 40px; height: 40px; transform: rotate(-90deg); flex: none; }
.bg { fill: none; stroke: var(--border); stroke-width: 4; }
.fg { fill: none; stroke: var(--primary-text); stroke-width: 4; stroke-linecap: round; transition: stroke-dasharray .4s; }
.fg.spin { animation: spin 1.2s linear infinite; transform-origin: 18px 18px; }
.headline { display: flex; align-items: center; gap: 8px; font-weight: 600; font-size: 15px; }
.small { font-size: 13px; margin-top: 3px; display: inline-flex; align-items: center; gap: 4px; }
.muted-btn { color: var(--muted); font-weight: 500; margin-left: 10px; }
.steps { list-style: none; margin: 0; padding: 8px 14px; border: 1px dashed var(--border); border-radius: 10px; background: var(--surface-soft); }
.steps li { display: flex; align-items: center; gap: 10px; padding: 6px 0; font-size: 14px; flex-wrap: wrap; }
.no { width: 22px; height: 22px; border-radius: 50%; background: var(--surface); border: 1px solid var(--border); display: grid; place-items: center; font-size: 12px; }
.err { flex-basis: 100%; margin-left: 32px; }
.tiles { display: flex; flex-wrap: wrap; gap: 12px; }
.automatic-note { margin: 0; padding-inline: 4px; font-size: 13px; line-height: 1.7; }
.recovery-actions { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; font-size: 12px; line-height: 1.6; }.recovery-actions button { flex-shrink: 0; }.recovery-actions > span { flex: 1; min-width: 180px; }
.recovery-feedback { margin: 0; padding-inline: 4px; font-size: 13px; line-height: 1.7; overflow-wrap: anywhere; }.recovery-feedback.failed { color: var(--danger); }
.process-results summary { cursor: pointer; font-size: 13px; color: var(--text-2); padding: 6px 2px; }
.process-results .tiles { margin-top: 10px; }
.actions { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
.image-review { display: flex; align-items: center; justify-content: space-between; gap: 12px; padding-block: 12px; border-top: 1px solid var(--border); flex-wrap: wrap; }
.review-copy { display: flex; flex-direction: column; gap: 4px; min-width: 0; font-size: 13px; }
.review-copy strong { color: var(--text); font-size: 14px; }
.review-copy span { overflow-wrap: anywhere; }
.done { display: flex; align-items: center; gap: 12px; padding: 16px 20px; border-radius: 12px; background: var(--primary-soft); color: var(--text); font-weight: 600; }
.done :deep(svg) { color: var(--primary-text); }
@media (max-width: 640px) {
  .bar { flex-wrap: wrap; gap: 10px; padding: 14px; }
  .bar > .grow { flex-basis: calc(100% - 54px); min-width: 0; }
  .headline { flex-wrap: wrap; line-height: 1.6; }
  .bar > .link-btn { margin-inline-start: auto; }
  .ring { width: 34px; height: 34px; }
}
</style>
