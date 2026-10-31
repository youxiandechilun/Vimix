<script setup lang="ts">
import { computed, onActivated, onBeforeUnmount, onDeactivated, onMounted, ref, watch } from "vue";
import { referenceApi } from "@/api/modules";
import { errorMessage } from "@/api/http";
import { useSession } from "@/stores/session";
import TextModelSelect from "@/components/common/TextModelSelect.vue";
import VIcon from "@/components/common/VIcon.vue";
import { isAnalysisSubmissionRejected } from "@/components/creators/analysis-submission";
import { clearReferenceRuleSubmission, createReferenceRuleSubmission, referenceRuleSubmission,
  saveReferenceRuleSubmission, type ReferenceRuleSubmission } from "./reference-rule-submission";
import type { RuleView, TaskRow } from "@/types/content";

const props = defineProps<{ videoId: number; analysisId?: number }>();
const session = useSession();
const open = ref(false);
const busy = ref(false);
const modelId = ref<number | null>(null);
const seriesName = ref("单视频创作规则");
const maxPoints = ref(30);
const selectedAnalysis = ref<number | null>(null);
const pending = ref<ReferenceRuleSubmission | null>(null);
const task = ref<TaskRow | null>(null);
const rules = ref<RuleView[]>([]);
const message = ref("");
let generation = 0;
let disposed = false;
let pageActive = true;
let pollFailures = 0;
let timer: ReturnType<typeof setTimeout> | undefined;
const ownerId = computed(() => session.profile?.id ?? null);
const active = computed(() => Boolean(task.value && ["QUEUED", "RUNNING", "UNKNOWN"].includes(task.value.status)));
const taskLabel = computed(() => ({ QUEUED: "等待处理", RUNNING: "正在提炼", UNKNOWN: "正在核实原任务",
  SUCCEEDED: "规则草案已保存", FAILED: "提炼未完成", CANCELLED: "任务已取消" }[task.value?.status ?? ""] ?? "任务已接收"));
const frozen = computed(() => pending.value !== null);

async function loadRules(origin: number): Promise<void> {
  try {
    const result = await referenceApi.rules(props.videoId);
    if (!disposed && origin === generation) rules.value = result;
  } catch (cause) { if (!disposed && origin === generation) message.value = errorMessage(cause); }
}
async function poll(origin: number): Promise<void> {
  const taskId = pending.value?.taskId;
  if (!taskId || disposed || !pageActive || origin !== generation || document.visibilityState === "hidden") return;
  clearTimeout(timer);
  try {
    const result = await referenceApi.task(taskId);
    if (disposed || origin !== generation) return;
    task.value = result;
    pollFailures = 0;
    if (["QUEUED", "RUNNING", "UNKNOWN"].includes(result.status)) timer = setTimeout(() => { void poll(origin); }, 2000);
    else { message.value = result.errorMessage ?? ""; await loadRules(origin); }
  } catch (cause) {
    if (!disposed && origin === generation) {
      message.value = errorMessage(cause);
      if (++pollFailures < 3) timer = setTimeout(() => { void poll(origin); }, 5000);
    }
  }
}
watch([ownerId, () => props.videoId], async ([owner, video]) => {
  const origin = ++generation;
  clearTimeout(timer);
  busy.value = false; task.value = null; message.value = ""; rules.value = []; open.value = false;
  modelId.value = null; seriesName.value = "单视频创作规则"; maxPoints.value = 30; pollFailures = 0;
  selectedAnalysis.value = props.analysisId ?? null;
  pending.value = owner ? referenceRuleSubmission(owner, video) : null;
  if (!owner) return;
  if (pending.value) {
    seriesName.value = pending.value.seriesName; maxPoints.value = pending.value.maxPoints; modelId.value = pending.value.modelId;
    if (pending.value.taskId) void poll(origin);
  }
  void loadRules(origin);
  if (!props.analysisId) {
    try {
      const result = await referenceApi.analyses(video);
      if (!disposed && origin === generation) selectedAnalysis.value = result.versions[0]?.id ?? null;
    } catch (cause) { if (!disposed && origin === generation) message.value = errorMessage(cause); }
  }
}, { immediate: true });
watch(() => props.analysisId, id => { selectedAnalysis.value = id ?? null; });
function visibilityChanged(): void {
  if (document.visibilityState === "hidden") clearTimeout(timer);
  else if (pageActive && pending.value?.taskId && pollFailures < 3) void poll(generation);
}
onMounted(() => { document.addEventListener("visibilitychange", visibilityChanged); });
onBeforeUnmount(() => { disposed = true; generation++; clearTimeout(timer); document.removeEventListener("visibilitychange", visibilityChanged); });
onDeactivated(() => { pageActive = false; clearTimeout(timer); });
onActivated(() => { pageActive = true; if (pending.value?.taskId) void poll(generation); });
function refreshTask(): void { pollFailures = 0; void poll(generation); }

async function start(): Promise<void> {
  if (busy.value || active.value || !ownerId.value) return;
  if (pending.value?.taskId) { await poll(generation); return; }
  if (!pending.value && (!selectedAnalysis.value || modelId.value === null || !seriesName.value.trim())) return;
  const current = pending.value ?? createReferenceRuleSubmission(ownerId.value, props.videoId, selectedAnalysis.value!,
    seriesName.value.trim(), modelId.value!, Math.min(500, Math.max(1, Math.floor(maxPoints.value || 30))));
  pending.value = current;
  const origin = generation;
  busy.value = true; message.value = "";
  try {
    const accepted = await referenceApi.distill(current.videoId, current.seriesName, [current.analysisId], current.key,
      current.maxPoints, current.modelId);
    current.taskId = accepted.id;
    saveReferenceRuleSubmission(current);
    if (!disposed && origin === generation) { task.value = accepted; void poll(origin); }
  } catch (cause) {
    if (isAnalysisSubmissionRejected(cause)) clearReferenceRuleSubmission(current);
    if (!disposed && origin === generation) {
      if (isAnalysisSubmissionRejected(cause)) pending.value = null;
      message.value = `${isAnalysisSubmissionRejected(cause) ? "未接收" : "接收结果未确认，请核实原提交"}：${errorMessage(cause)}`;
    }
  } finally { if (!disposed && origin === generation) busy.value = false; }
}
function newDistillation(): void {
  if (!pending.value || !task.value || active.value) return;
  clearReferenceRuleSubmission(pending.value);
  pending.value = null; task.value = null; message.value = "";
}
</script>

<template>
  <section class="reference-rule-action">
    <button type="button" class="btn sm" :aria-expanded="open" @click="open = !open"><VIcon name="wand" :size="15" />提炼创作规则 / Skill</button>
    <div v-if="open" class="rule-settings">
      <p class="muted scope-note">单视频样本 · 初步规则</p>
      <template v-if="!pending?.taskId">
        <label>规则名称<input v-model="seriesName" class="input" maxlength="64" :disabled="frozen" /></label>
        <TextModelSelect v-model="modelId" :active="open" :disabled="busy || frozen" :locked-value="pending?.modelId" />
        <label>本次授权上限<input v-model.number="maxPoints" class="input points" type="number" min="1" max="500" :disabled="frozen" />积分</label>
        <p v-if="!selectedAnalysis && !pending" class="muted">请先完成视频分析，再提炼规则。</p>
        <p v-if="pending" class="muted">核实分析 #{{ pending.analysisId }} 的原提交</p>
        <button type="button" class="btn primary sm" :disabled="busy || (!pending && (!selectedAnalysis || modelId === null || !seriesName.trim()))" @click="start">{{ busy ? '正在提交…' : pending ? '核实原提交' : '开始提炼' }}</button>
      </template>
      <div v-else class="task-status" role="status"><span>{{ task ? taskLabel : '正在读取原任务…' }}</span><RouterLink to="/tasks" class="link-btn">任务列表</RouterLink><button type="button" class="link-btn" @click="refreshTask">刷新状态</button><button v-if="task && !active" type="button" class="btn sm" @click="newDistillation">重新提炼</button></div>
      <p v-if="message" class="error" role="alert">{{ message }}</p>
      <RouterLink v-for="rule in rules" :key="rule.rule.id" :to="`/rules/${rule.rule.id}`" class="rule-result">{{ rule.rule.seriesName }} · {{ rule.current ? '已采用' : '待采用草案' }}<VIcon name="arrow-right" :size="14" /></RouterLink>
    </div>
  </section>
</template>

<style scoped>
.reference-rule-action { min-width: 0; }
.rule-settings { display: flex; flex-direction: column; gap: 10px; margin-top: 12px; padding: 16px; border: 1px solid var(--border); border-radius: 10px; background: var(--surface); }
.scope-note, .error { margin: 0; font-size: 12px; }
label, .task-status { display: flex; align-items: center; flex-wrap: wrap; gap: 10px; font-size: 13px; }
label .input { flex: 1; min-width: 140px; }
label .points { flex: none; width: 90px; min-width: 0; }
.rule-result { display: flex; align-items: center; justify-content: space-between; gap: 12px; padding: 8px 0; font-size: 13px; }
.error { color: var(--danger); }
</style>
