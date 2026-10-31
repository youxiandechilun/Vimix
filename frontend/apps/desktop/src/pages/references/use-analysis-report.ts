import { onScopeDispose, ref, watch, type Ref } from "vue";
import { referenceApi } from "@/api/modules";
import { errorMessage } from "@/api/http";
import type { AnalysisReport, AnalysisRow, ReferenceVideo, TaskRow } from "@/types/content";
import { requestedAnalysisVersion, selectAnalysisVersion } from "./analysis-version";
import { transientRequestFailure, recoveryDelay } from "@/utils/request-recovery";

/** 一个查询代际统一发布视频、版本与正文，轮询和迟到请求不能替换新选择。 */
export function useAnalysisReport(videoId: Ref<number>, versionQuery: Ref<unknown>, identity: Ref<number | null> = ref(null)) {
  const video = ref<ReferenceVideo | null>(null);
  const versions = ref<AnalysisRow[]>([]);
  const task = ref<TaskRow | null>(null);
  const row = ref<AnalysisRow | null>(null);
  const report = ref<AnalysisReport | null>(null);
  const loading = ref(false);
  const error = ref<string | null>(null);
  const connectionMessage = ref<string | null>(null);
  let failures = 0;
  let generation = 0;
  let disposed = false;
  let selectedVersion: number | null | undefined;
  let timer: ReturnType<typeof setTimeout> | null = null;

  function stopTimer(): void { if (timer) clearTimeout(timer); timer = null; }
  async function load(versionId?: number): Promise<void> {
    if (disposed) return;
    const current = ++generation;
    const currentVideo = videoId.value;
    const currentIdentity = identity.value;
    stopTimer();
    loading.value = true;
    error.value = null;
    const active = () => !disposed && current === generation && currentVideo === videoId.value && currentIdentity === identity.value;
    try {
      if (versionId !== undefined) {
        if (!Number.isSafeInteger(versionId) || versionId <= 0) throw new Error("分析版本参数无效");
        selectedVersion = versionId;
      } else if (selectedVersion === undefined) selectedVersion = requestedAnalysisVersion(versionQuery.value);
      const desired = selectedVersion;
      const [currentReference, list] = await Promise.all([referenceApi.get(currentVideo), referenceApi.analyses(currentVideo)]);
      if (!active()) return;
      if (currentReference.id !== currentVideo) throw new Error("参考视频返回结果不匹配，请重新打开");
      const target = selectAnalysisVersion(list.versions, currentVideo, desired);
      const detail = target === null ? null : await referenceApi.analysis(target);
      if (!active()) return;
      if (detail && (detail.row.id !== target || detail.row.referenceVideoId !== currentVideo)) {
        throw new Error("指定的分析版本与当前视频不匹配，请重新打开");
      }
      video.value = currentReference;
      versions.value = list.versions;
      task.value = list.latestTask;
      row.value = detail?.row ?? null;
      report.value = detail?.report ?? null;
      connectionMessage.value = null; failures = 0;
      if (task.value && ["RUNNING", "QUEUED", "UNKNOWN", "CANCEL_REQUESTED"].includes(task.value.status)) {
        timer = setTimeout(() => { if (active()) void load(); }, 2500);
      }
    } catch (cause) {
      if (active()) {
        if (transientRequestFailure(cause)) {
          connectionMessage.value = "连接暂时中断，正在后台重新读取分析；已显示的报告保留。";
          timer = setTimeout(() => { if (active()) void load(); }, recoveryDelay(2500, ++failures));
        } else { row.value = null; report.value = null; error.value = errorMessage(cause); connectionMessage.value = null; }
      }
    } finally {
      if (active()) loading.value = false;
    }
  }

  watch([videoId, versionQuery, identity], () => {
    selectedVersion = undefined;
    video.value = null; versions.value = []; task.value = null; row.value = null; report.value = null;
    connectionMessage.value = null; failures = 0;
    void load();
  }, { immediate: true, flush: "sync" });
  onScopeDispose(() => { disposed = true; generation++; stopTimer(); });
  async function loadLatest(): Promise<void> {
    selectedVersion = null;
    row.value = null; report.value = null; versions.value = [];
    await load();
  }
  return { video, versions, task, row, report, loading, error, connectionMessage, load, loadLatest };
}
