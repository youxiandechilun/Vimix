<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { useRouter } from "vue-router";
import TextModelSelect from "@/components/common/TextModelSelect.vue";
import ModalDialog from "@/components/common/ModalDialog.vue";
import VIcon from "@/components/common/VIcon.vue";
import { referenceApi } from "@/api/modules";
import { errorMessage } from "@/api/http";
import { useTranscriptionPrice } from "@/composables/useTranscriptionPrice";
import { useToast } from "@/stores/toast";
import { useSession } from "@/stores/session";
import type { ReferenceVideo } from "@/types/content";
import { analysisSelectionKey, canReconfigureAnalysisSubmission, completeAnalysisSubmission, createAnalysisSubmission,
  isAnalysisSubmissionRejected, pendingAnalysisSubmission,
  submitAnalysis, type AnalysisSubmission } from "./analysis-submission";

/** 主动发起视频分析前确认：每条按本轮授权上限预占、按实际 token 结算；需要支持看图的文本模型。 */
const props = defineProps<{ open: boolean; videos: ReferenceVideo[] }>();
const emit = defineEmits<{ close: []; started: [] }>();
const toast = useToast();
const router = useRouter();
const session = useSession();
const maxPoints = ref(30);
const busy = ref(false);
const modelId = ref<number | null>(null);
const submission = ref<AnalysisSubmission | null>(null);
const selectionKey = computed(() => analysisSelectionKey(session.profile?.id ?? 0, props.videos));
const acceptedCount = computed(() => submission.value?.items.filter(item => item.task).length ?? 0);
const failedItems = computed(() => submission.value?.items.filter(item => item.error !== null) ?? []);
const canReconfigure = computed(() => submission.value !== null && canReconfigureAnalysisSubmission(submission.value));
const submissionLocked = computed(() => submission.value !== null && !canReconfigure.value);
const configLocked = computed(() => busy.value || submissionLocked.value);
const unconfirmedCount = computed(() => failedItems.value.filter(item => !isAnalysisSubmissionRejected(item.error)).length);
const rejectedCount = computed(() => failedItems.value.length - unconfirmedCount.value);
const submissionMessage = computed(() => [acceptedCount.value ? `已接收 ${acceptedCount.value} 条` : "",
  rejectedCount.value ? `${rejectedCount.value} 条未接收` : "", unconfirmedCount.value ? `${unconfirmedCount.value} 条接收结果未确认` : ""]
  .filter(Boolean).join("；") + (canReconfigure.value ? "，可调整模型或积分后重新提交。" : "。重试仅处理未接收或未确认项。"));
const { notice: transcriptionPrice, unitPriceMicro } = useTranscriptionPrice(computed(() => props.open));

watch([() => props.open, selectionKey], ([open]) => {
  if (!open || busy.value) return;
  submission.value = pendingAnalysisSubmission(selectionKey.value);
  if (submission.value) {
    modelId.value = submission.value.modelId;
    maxPoints.value = submission.value.maxPoints;
  }
});

function close(): void { if (!busy.value) emit("close"); }

function endSubmission(): void {
  if (busy.value) return;
  emit("close");
  if (acceptedCount.value) emit("started");
}

async function viewTasks(): Promise<void> {
  if (busy.value) return;
  endSubmission();
  await router.push("/tasks");
}

async function start(): Promise<void> {
  if (modelId.value === null || unitPriceMicro.value === null || busy.value || !props.videos.length) return;
  if (!Number.isInteger(maxPoints.value) || maxPoints.value < 1 || maxPoints.value > 500) return;
  busy.value = true;
  try {
    const key = selectionKey.value;
    if (!submission.value || canReconfigure.value) submission.value = createAnalysisSubmission(key, props.videos, modelId.value, maxPoints.value);
    await submitAnalysis(submission.value, referenceApi.startAnalysis);
    if (failedItems.value.length) return;
    const count = acceptedCount.value;
    completeAnalysisSubmission(key);
    submission.value = null;
    toast.success(`已提交 ${count} 条视频分析`);
    emit("close");
    emit("started");
    await router.push("/tasks");
  } finally {
    busy.value = false;
  }
}
</script>

<template>
  <ModalDialog :open="open" title="分析选中视频" :width="540" @close="close">
    <p>将对 <strong>{{ videos.length }}</strong> 条参考视频发起分析：先获取媒体（不扣积分），再抽取镜头证据并由支持看图的文本模型整理。</p>
    <TextModelSelect v-model="modelId" :active="open" requires-images :disabled="configLocked" :locked-value="submissionLocked ? submission?.modelId : undefined" />
    <div class="row budget">每条文字模型授权上限
      <input v-model.number="maxPoints" class="input num" type="number" min="1" max="500" :disabled="configLocked" aria-label="每条文字模型积分上限" /> 积分，
      文字模型合计最多 {{ maxPoints * videos.length }} 积分</div>
    <p v-if="unitPriceMicro === null" class="price-error" role="status">{{ transcriptionPrice }}</p>
    <section v-if="failedItems.length" class="submission-error" role="status" aria-label="提交结果">
      <p>{{ submissionMessage }}</p>
      <ul><li v-for="item in failedItems" :key="item.videoId"><strong>{{ item.title || "参考视频" }}</strong>（{{ isAnalysisSubmissionRejected(item.error) ? "未接收" : "接收未确认" }}）：{{ errorMessage(item.error) }}</li></ul>
      <button type="button" class="link-btn" @click="viewTasks">查看任务列表</button>
    </section>
    <template #footer>
      <button type="button" class="btn" :disabled="busy" @click="endSubmission">{{ acceptedCount ? "结束本次提交" : failedItems.length ? "关闭" : "取消" }}</button>
      <button type="button" class="btn primary" :disabled="busy || !videos.length || modelId === null || unitPriceMicro === null || !Number.isInteger(maxPoints) || maxPoints < 1 || maxPoints > 500" @click="start"><VIcon name="wand" :size="16" />{{ busy ? "提交中…" : canReconfigure ? "重新提交" : failedItems.length ? unconfirmedCount ? "重试未确认项" : "重试未接收项" : "提交分析任务" }}</button>
    </template>
  </ModalDialog>
</template>

<style scoped>
.budget { margin: 12px 0; padding: 12px 14px; background: var(--primary-soft); border-radius: 10px; flex-wrap: wrap; }
.num { width: 90px; height: 34px; }
.price-error { color: var(--danger); font-size: 14px; line-height: 1.6; margin: 0; }
.submission-error { margin-top: 16px; padding: 12px 14px; border-radius: 10px; background: var(--danger-soft); color: var(--danger); }
.submission-error p { margin: 0; line-height: 1.6; }
.submission-error ul { padding-left: 18px; margin: 8px 0 12px; max-height: 140px; overflow: auto; }
.submission-error li { line-height: 1.6; overflow-wrap: anywhere; }
.submission-error strong { font-weight: 500; }
</style>
