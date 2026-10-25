import { computed, onActivated, onDeactivated, onScopeDispose, ref, watch, type Ref } from "vue";
import { referenceApi } from "@/api/modules";
import { errorMessage } from "@/api/http";
import { useTranscriptionPrice } from "@/composables/useTranscriptionPrice";
import type { ReferenceVideo } from "@/types/content";
import { analysisSelectionKey, canReconfigureAnalysisSubmission, completeAnalysisSubmission, conflictingAnalysisSubmission,
  createAnalysisSubmission, isAnalysisSubmissionRejected, pendingAnalysisSubmission, submitAnalysis,
  type AnalysisSubmission, type AnalysisSubmissionItem } from "./analysis-submission";

export interface DirectAnalysisResult {
  items: AnalysisSubmissionItem[];
  acceptedCount: number;
  complete: boolean;
  /** 调用方在自己的 await 后再次校验，防止 Promise 交接期间上下文变化。 */
  isCurrent: () => boolean;
}

/** 页面内直接提交；未确认的请求沿用原模型、预算和请求键，不重新授权另一份任务。 */
export function useDirectAnalysis(videos: Ref<ReferenceVideo[]>, modelId: Ref<number | null>, userId: Ref<number | null>) {
  const busy = ref(false);
  const message = ref("");
  const submission = ref<AnalysisSubmission | null>(null);
  const selectionKey = computed(() => analysisSelectionKey(userId.value ?? 0, videos.value));
  const lockedModelId = computed(() => submission.value && !canReconfigureAnalysisSubmission(submission.value)
    ? submission.value.modelId : undefined);
  const { notice: transcriptionNotice, unitPriceMicro } = useTranscriptionPrice(computed(() => true));
  let generation = 0;
  let disposed = false;
  let active = true;
  onScopeDispose(() => { disposed = true; generation++; });
  function resetContext(): void {
    generation++;
    busy.value = false;
    submission.value = pendingAnalysisSubmission(selectionKey.value);
    message.value = "";
  }
  onDeactivated(() => { active = false; resetContext(); });
  onActivated(() => { active = true; resetContext(); });
  watch(selectionKey, resetContext, { immediate: true, flush: "sync" });

  async function start(): Promise<DirectAnalysisResult | null> {
    if (disposed || !active || busy.value || !videos.value.length) return null;
    if (userId.value === null) { message.value = "请先登录后再提交分析。"; return null; }
    const submittedFor = userId.value;
    const origin = generation;
    const isCurrent = (): boolean => !disposed && active && generation === origin && userId.value === submittedFor;
    if (conflictingAnalysisSubmission(submittedFor, videos.value)) {
      message.value = "所选视频有尚未完成确认的批次，请保持原批次的视频选择后重试，以确认原提交结果。";
      return null;
    }
    const key = selectionKey.value;
    const pending = pendingAnalysisSubmission(key);
    const canConfigure = pending === null || canReconfigureAnalysisSubmission(pending);
    if (canConfigure && modelId.value === null) { message.value = "请选择已定价且支持看图的文本模型。"; return null; }
    if (canConfigure && unitPriceMicro.value === null) { message.value = transcriptionNotice.value; return null; }
    const selectedModelId = modelId.value;
    let current: AnalysisSubmission;
    if (!canConfigure && pending) current = pending;
    else if (selectedModelId !== null) current = createAnalysisSubmission(key, videos.value, selectedModelId, 30);
    else return null;
    busy.value = true;
    message.value = "";
    try {
      submission.value = current;
      await submitAnalysis(current, referenceApi.startAnalysis, isCurrent);
      if (!isCurrent()) return null;
      const acceptedCount = current.items.filter(item => item.task !== null).length;
      const failed = current.items.filter(item => item.error !== null);
      if (failed.length) {
        message.value = [acceptedCount ? `已接收 ${acceptedCount} 条视频分析` : "",
          ...failed.map(item => `${item.title || "参考视频"}：${isAnalysisSubmissionRejected(item.error) ? "未接收" : "接收结果未确认"}，${errorMessage(item.error)}`)]
          .filter(Boolean).join("；");
      } else {
        completeAnalysisSubmission(key);
        submission.value = null;
        message.value = `已提交 ${acceptedCount} 条视频分析`;
      }
      return { items: current.items, acceptedCount, complete: failed.length === 0, isCurrent };
    } finally {
      if (isCurrent()) busy.value = false;
    }
  }

  return { busy, message, lockedModelId, transcriptionNotice, start };
}
