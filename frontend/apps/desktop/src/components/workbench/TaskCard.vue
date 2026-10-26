<script setup lang="ts">
import { computed, ref } from "vue";
import VIcon from "@/components/common/VIcon.vue";
import CandidateTile from "./CandidateTile.vue";
import DiscardedCandidates from "./DiscardedCandidates.vue";
import type { CandidateView, TaskView } from "@/types/content";

/** 原会话中的任务卡：真实步骤与状态；只有可靠计数时显示“已完成 n / m”，不编造百分比或时间。 */
const props = withDefaults(defineProps<{ task: TaskView; candidateBusyIds?: number[] }>(), { candidateBusyIds: () => [] });
const emit = defineEmits<{ cancel: []; save: [c: CandidateView]; discard: [c: CandidateView]; select: [c: CandidateView, selected: boolean];
  restore: [c: CandidateView]; restoreAll: [candidates: CandidateView[]]; modify: [c: CandidateView]; optimize: [c: CandidateView]; chooseImage: [c: CandidateView];
  reference: [c: CandidateView]; addAudio: [c: CandidateView];
  discardRest: []; compose: []; adjust: []; continueVideo: [] }>();
const expanded = ref(false);

const running = computed(() => ["QUEUED", "RUNNING", "CANCEL_REQUESTED"].includes(props.task.status));
const automatic = computed(() => props.task.generationStage === "AUTO" || props.task.generationStage === "CONTINUOUS");
const isImageDesign = computed(() => props.task.outputKind === "POSTER" || props.task.outputKind === "PRODUCT_IMAGE");
const title = computed(() => props.task.taskType === "SPEECH" ? "生成口播配音" : props.task.outputKind === "POSTER" || props.task.outputKind === "PRODUCT_IMAGE" ? "生成宣传图片" : props.task.taskType === "COMPOSE" ? "合成成片" : props.task.generationStage === "CONTINUOUS" ? "连续生成视频" : props.task.generationStage === "AUTO" ? "自动生成分镜" : props.task.generationStage === "IMAGES" ? "生成图片" : props.task.generationStage === "VIDEOS" ? "生成视频" : props.task.taskType === "REDO_SHOT" ? "重做镜头" : "生成镜头");
const statusText = computed(() => ({
  QUEUED: "排队中", RUNNING: "进行中", SUCCEEDED: "已完成", PARTIAL: "部分完成", FAILED: "失败", UNKNOWN: "结果待核实",
  CANCEL_REQUESTED: "取消请求中", CANCELLED: "已取消",
} as Record<string, string>)[props.task.status] ?? props.task.status);
const ratio = computed(() => (props.task.progressTotal ? (props.task.progressDone ?? 0) / props.task.progressTotal : 0));
const summary = computed(() => {
  const s = props.task.steps;
  const runningStep = s.find((x) => x.status === "RUNNING");
  const queued = s.filter((x) => x.status === "QUEUED").length;
  const failed = s.filter((x) => x.status === "FAILED").length;
  const parts: string[] = [];
  if (runningStep) parts.push(isImageDesign.value && runningStep.stepType === "IMAGE" ? "宣传图片生成中" : `镜头 ${runningStep.shotNo ?? "-"} ${runningStep.stepType === "IMAGE" ? "关键帧" : "视频"}处理中`);
  if (queued) parts.push(`${queued} 个单位等待中`);
  if (failed) parts.push(`${failed} 个失败（未交付不扣积分）`);
  return parts.join("，");
});
const visible = computed(() => props.task.candidates.filter((c) => c.status !== "DISCARDED"));
const discarded = computed(() => props.task.candidates.filter((c) => c.status === "DISCARDED"));
const hasLive = computed(() => props.task.candidates.some((c) => c.status === "AVAILABLE"));
const hasSelected = computed(() => props.task.candidates.some((c) => c.selectedForCompose && c.status === "AVAILABLE"));
const reviewImages = computed(() => props.task.outputKind !== "POSTER" && props.task.outputKind !== "PRODUCT_IMAGE" && props.task.generationStage === "IMAGES" && !running.value && ["SUCCEEDED", "PARTIAL"].includes(props.task.status) &&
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
          {{ title }}<template v-if="task.progressTotal"> · 已完成 {{ task.progressDone ?? 0 }} / {{ task.progressTotal }}</template>
          <span class="tag" :class="task.status === 'FAILED' ? 'danger' : task.status === 'UNKNOWN' || task.status === 'PARTIAL' ? 'warn' : running ? 'info' : ''">{{ statusText }}</span>
          <span v-if="task.isDev" class="tag dev">开发模拟</span>
        </div>
        <div v-if="summary || task.progressText || task.errorMessage" class="muted small">{{ task.errorMessage ?? task.progressText ?? summary }}</div>
      </div>
      <button v-if="task.steps.length" type="button" class="link-btn" :aria-expanded="expanded" @click="expanded = !expanded">
        {{ expanded ? "收起步骤" : "展开步骤" }}<VIcon :name="expanded ? 'chevron-up' : 'chevron-down'" :size="16" />
      </button>
      <button v-if="running && task.taskType === 'CHAT'" type="button" class="link-btn muted-btn" @click="emit('cancel')">取消任务</button>
    </div>
    <ol v-if="expanded" class="steps">
      <li v-for="s in task.steps" :key="s.stepNo">
        <span class="no">{{ s.stepNo }}</span>
        <span class="grow">{{ isImageDesign && s.stepType === 'IMAGE' ? '图片' : `镜头 ${s.shotNo ?? '-'} · ${s.stepType === 'IMAGE' ? '图片' : '视频'}` }}</span>
        <span class="tag" :class="s.status === 'FAILED' ? 'danger' : s.status === 'SUCCEEDED' ? '' : 'gray'">{{ stepStatus[s.status] ?? s.status }}</span>
        <span v-if="s.errorMessage" class="muted small err">{{ s.errorMessage }}</span>
      </li>
    </ol>
    <p v-if="automatic && running && !task.progressText" class="automatic-note muted">{{ task.generationStage === 'CONTINUOUS' ? '正在依次续接上一段末帧，全部完成后自动拼接。' : '正在生成各镜头的首帧与视频，全部完成后自动拼接。' }}</p>
    <details v-if="automatic && visible.length" class="process-results">
      <summary>查看已生成的图片与片段 · {{ visible.length }} 个</summary>
      <div class="tiles"><CandidateTile v-for="c in visible" :key="c.id" :candidate="c" :busy="candidateBusyIds.includes(c.id)" managed :allow-video-select="false" @save="emit('save', c)" @reference="emit('reference', c)" /></div>
    </details>
    <div v-else-if="visible.length" class="tiles">
      <CandidateTile v-for="c in visible" :key="c.id" :candidate="c" :busy="candidateBusyIds.includes(c.id)" :allow-video-select="task.outputKind !== 'POSTER' && task.outputKind !== 'PRODUCT_IMAGE'" @save="emit('save', c)" @discard="emit('discard', c)"
                     @select="(v) => emit('select', c, v)" @modify="emit('modify', c)" @optimize="emit('optimize', c)" @choose-image="emit('chooseImage', c)" @reference="emit('reference', c)" @add-audio="emit('addAudio', c)" />
    </div>
    <DiscardedCandidates :candidates="discarded" :busy-ids="candidateBusyIds" @restore="(c) => emit('restore', c)" @restore-all="(candidates) => emit('restoreAll', candidates)" />
    <div v-if="reviewImages" class="image-review">
      <div class="review-copy"><strong>确认图片后再生成视频</strong><span class="muted">{{ selectedImages ? `已选 ${selectedImages} 张视频首帧` : '逐张选择视频首帧；需要调整时可先修改或优化。' }}</span></div>
      <button type="button" class="btn soft" :disabled="candidateBusyIds.length > 0" @click="emit('continueVideo')"><VIcon name="video" :size="16" />{{ task.taskType === 'REDO_SHOT' ? '确认图片并生成本镜视频' : '确认图片并生成视频' }}</button>
    </div>
    <div v-if="hasLive && !running" class="actions">
      <span class="muted small"><VIcon name="info" :size="15" /> 未保存的候选最多保留 24 小时；只有你选定保存的结果会进入作品库</span>
      <span class="grow" />
      <button type="button" class="btn" @click="emit('adjust')"><VIcon name="refresh" :size="16" />继续调整</button>
      <button v-if="hasSelected && !automatic" type="button" class="btn soft" @click="emit('compose')"><VIcon name="film" :size="16" />合成选中镜头</button>
      <button v-if="!automatic" type="button" class="btn" @click="emit('discardRest')"><VIcon name="trash" :size="16" />丢弃未选结果</button>
    </div>
    <div v-if="!running && task.status === 'SUCCEEDED'" class="done"><VIcon name="check-circle" :size="22" />{{ automatic ? '片段已生成，成片请查看后续合成任务。' : '本次任务已完成' }}</div>
  </div>
</template>

<style scoped>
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
