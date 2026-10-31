import { computed, onScopeDispose, ref, watch, type Ref } from "vue";
import { assetApi, workbenchApi } from "@/api/modules";
import { getToken } from "@/api/http";
import type { Asset, CandidateView, PlanDetail, TaskView } from "@/types/content";
import { latestAudioRepairTask, mediaBlockingTask } from "@/utils/generation-guard";

export interface PlanShotMedia {
  kind: "IMAGE" | "VIDEO" | "EMPTY";
  origin: "GENERATED" | "REFERENCE" | "NONE";
  url: string | null;
  label: string;
  name: string;
}

/** 分镜结果只按当前版本与镜头 ID 关联；素材引用不能冒充生成结果。 */
export function usePlanEditorMedia(detail: Readonly<Ref<PlanDetail | null>>, ownerId: Readonly<Ref<number | null>>) {
  const candidates = ref<CandidateView[]>([]);
  const assets = ref<Record<number, Asset>>({});
  const loading = ref(false);
  const failed = ref(false);
  const pendingTask = ref<TaskView | null>(null);
  const repairTask = ref<TaskView | null>(null);
  const resultsState = ref<"LOADING" | "READY" | "FAILED">("LOADING");
  let sequence = 0;
  let active = true;
  let controller: AbortController | null = null;
  const scope = computed(() => `${ownerId.value}:${detail.value?.plan.projectId ?? ""}:${detail.value?.plan.id ?? ""}`);

  async function reload(): Promise<void> {
    const plan = detail.value;
    const request = ++sequence;
    const expected = scope.value;
    const token = getToken();
    controller?.abort();
    controller = new AbortController();
    const signal = controller.signal;
    const current = () => active && request === sequence && scope.value === expected && getToken() === token;
    candidates.value = [];
    assets.value = {};
    failed.value = false;
    pendingTask.value = null;
    repairTask.value = null;
    resultsState.value = "LOADING";
    loading.value = Boolean(plan);
    if (!plan) return;
    const ids = [...new Set([...Object.values(plan.shotAssets).flat(), ...Object.values(plan.firstFrameAssets ?? {})])];
    const readResults = workbenchApi.messages(plan.plan.projectId, signal).then(messages => {
      if (!current()) return;
      resultsState.value = "READY";
      pendingTask.value = mediaBlockingTask(messages, plan.plan.id);
      const repair = latestAudioRepairTask(messages);
      repairTask.value = repair?.planVersionId === plan.plan.id ? repair : null;
      candidates.value = messages.flatMap(message => message.task?.candidates ?? [])
        .filter(candidate => candidate.planVersionId === plan.plan.id && candidate.shotId !== null
          && (candidate.status === "AVAILABLE" || candidate.status === "SAVED") && Boolean(candidate.url)
          && (candidate.kind === "IMAGE" || candidate.kind === "VIDEO"));
    }).catch(() => { if (current()) { failed.value = true; resultsState.value = "FAILED"; } });
    // 逐个读取实际绑定素材，避免素材库前 100 条之外的引用失去预览；限制同时请求数。
    for (let start = 0; start < ids.length && current(); start += 8) {
      await Promise.all(ids.slice(start, start + 8).map(async id => {
        try {
          const result = await assetApi.get(id);
          if (current()) assets.value = { ...assets.value, [id]: result.asset };
        } catch { if (current()) failed.value = true; }
      }));
    }
    await readResults;
    if (current()) loading.value = false;
  }

  function media(shotId: number | null, assetIds: number[], firstFrameAssetId: number | null = null): PlanShotMedia {
    const results = candidates.value.filter(candidate => shotId !== null && candidate.shotId === shotId)
      .sort((a, b) => Number(b.kind === "VIDEO") - Number(a.kind === "VIDEO")
        || Number(b.selectedForCompose || b.selectedForVideo) - Number(a.selectedForCompose || a.selectedForVideo) || b.id - a.id);
    const result = results[0];
    if (result) return { kind: result.kind as "IMAGE" | "VIDEO", origin: "GENERATED", url: result.url,
      label: result.kind === "VIDEO" ? "已生成片段" : "已生成首帧", name: result.title };
    const firstFrame = firstFrameAssetId === null ? null : assets.value[firstFrameAssetId];
    const reference = assetIds.map(id => assets.value[id]).find(asset => asset?.assetType === "IMAGE" && asset.url);
    const stateLabel = resultsState.value === "LOADING" ? "结果读取中" : resultsState.value === "FAILED" ? "结果读取失败" : "非生成结果";
    if (firstFrame?.assetType === "IMAGE" && firstFrame.url) return { kind: "IMAGE", origin: "REFERENCE", url: firstFrame.url,
      label: `指定首帧 · ${stateLabel}`, name: firstFrame.name };
    if (reference) return { kind: "IMAGE", origin: "REFERENCE", url: reference.url, label: `参考素材 · ${stateLabel}`, name: reference.name };
    return { kind: "EMPTY", origin: "NONE", url: null, label: stateLabel === "非生成结果" ? "暂无可用生成结果" : stateLabel, name: "" };
  }

  watch(scope, () => { void reload(); }, { immediate: true, flush: "sync" });
  onScopeDispose(() => { active = false; sequence++; controller?.abort(); });
  return { media, loading, failed, pendingTask, repairTask, reload };
}
