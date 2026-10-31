import { computed, onScopeDispose, ref, watch, type Ref } from "vue";
import { assetApi, modelApi, workApi, workbenchApi } from "@/api/modules";
import { creativeApi } from "@/api/creative";
import { errorMessage, getToken, http } from "@/api/http";
import { compileImagePrompt, compileReferenceMentions, optimizeImageDescription } from "@/creation/algorithms";
import { generationGuardText, unfinishedTask } from "@/utils/generation-guard";
import { videoShotInputs } from "@/utils/video-shot-inputs";
import { definiteStudioSubmissionFailure, readStudioSubmission, studioSubmissionFromQuote, submitStudioPlan,
  type StudioPlanSubmission } from "@/utils/studio-plan-submission";
import type { Asset, CandidateView, MessageView, PlanDetail, TaskView } from "@/types/content";
import type { CanvasCandidate } from "@/types/creative";
import type { KindPreference, ModelKind } from "@/types/api";

export type MediaStudioMode = "image" | "video";
export type MediaInputMode = "text" | "reference";

export interface MediaStudioSeed {
  durationSeconds?: number;
  token: number;
  prompt: string;
  referenceAssetIds: number[];
  firstFrameAssetId?: number | null;
  aspectRatio?: MediaStudioDraft["aspectRatio"];
}
const REFERENCE_LOADING_MESSAGE = "正在读取参考图片，请稍候再准备方案。";
const REFERENCE_FAILED_MESSAGE = "参考图读取失败或已失效，请重试或移除后继续。";
const REFERENCE_REMOVED_MESSAGE = "描述中的 @失效 编号指向已移除或无法确定的图片，请删除该标记或重新选择引用。";
function mediaTaskBlocker(messages: MessageView[]): TaskView | null {
  const recovered = (task: TaskView | null | undefined) => !!task?.recoveredResultCount
    && ["PARTIAL", "FAILED"].includes(task.status) && !task.canRecoverResult && !task.recoveryInProgress;
  return unfinishedTask(messages.map(message => ({ ...message,
    task: recovered(message.task) ? null : message.task, chatTask: recovered(message.chatTask) ? null : message.chatTask })));
}
export interface MediaStudioDraft {
  videoInputVersion: 2;
  inputMode: MediaInputMode;
  description: string;
  style: string;
  composition: string;
  lighting: string;
  avoidText: boolean;
  aspectRatio: "1:1" | "9:16" | "16:9" | "2:1";
  count: 1 | 2 | 4;
  durationSeconds: number;
  referenceAssetIds: number[];
  firstFrameAssetId: number | null;
  referenceLabels: Record<string, string>;
  nextReference: number;
  preparedPlanId: number | null;
  preparedSignature: string;
  submission: StudioPlanSubmission | null;
  submissionInvalid: boolean;
}
export interface MediaPlanInput {
  kind: "IMAGE" | "VIDEO";
  prompt: string;
  title: string;
  aspectRatio: string;
  referenceAssetIds: number[];
  firstFrameAssetId: number | null;
  count: number;
  durationSeconds: number;
  /** Present only for a current editable Studio shot, never an independent media draft. */
  studioShotId?: string;
  expectedRevision?: number;
}

/** Plan preparation itself is free; a generation click then submits the fixed plan. */
export const mediaStudioApi = {
  prepare: (projectId: number, body: MediaPlanInput) => http.post<PlanDetail>(`/api/v1/projects/${projectId}/studio/media-plan`, body),
};

export function emptyMediaDraft(mode: MediaStudioMode): MediaStudioDraft {
  return { videoInputVersion: 2, inputMode: "text", description: "", style: "", composition: "", lighting: "", avoidText: true,
    aspectRatio: mode === "image" ? "1:1" : "9:16", count: 1, durationSeconds: 5,
    referenceAssetIds: [], firstFrameAssetId: null, referenceLabels: {}, nextReference: 1, preparedPlanId: null, preparedSignature: "", submission: null, submissionInvalid: false };
}

/** Reassign display numbers while keeping every existing mention attached to its original asset. */
function reindexReferences(description: string, previousIds: number[], previousLabels: Record<string, string>, nextIds: number[]) {
  const owners = new Map<string, number | null>();
  previousIds.forEach((id, index) => {
    const saved = previousLabels[id];
    const label = typeof saved === "string" && /^图片[1-9]\d*$/u.test(saved) ? saved : `图片${index + 1}`;
    owners.set(label, owners.has(label) ? null : id);
  });
  const labels: Record<string, string> = {};
  nextIds.forEach((id, index) => { labels[id] = `图片${index + 1}`; });
  const rewritten = description.replace(/@图片(\d+)/gu, (_match, number: string) => {
    const owner = owners.get(`图片${number}`);
    return owner != null && labels[owner] ? `@${labels[owner]}` : `@失效${number}`;
  });
  return { labels, description: rewritten };
}

export function readMediaDraft(raw: string | null, mode: MediaStudioMode): MediaStudioDraft {
  const result = emptyMediaDraft(mode);
  if (!raw) return result;
  try {
    const value: unknown = JSON.parse(raw);
    if (!value || typeof value !== "object") return result;
    const saved = value as Record<string, unknown>;
    for (const field of ["description", "style", "composition", "lighting"] as const)
      if (typeof saved[field] === "string") result[field] = saved[field].slice(0, field === "description" ? 4000 : 300);
    if (typeof saved.avoidText === "boolean") result.avoidText = saved.avoidText;
    if (["9:16", "16:9", ...(mode === "image" ? ["1:1", "2:1"] : [])].includes(String(saved.aspectRatio)))
      result.aspectRatio = saved.aspectRatio as MediaStudioDraft["aspectRatio"];
    if ([1, 2, 4].includes(Number(saved.count))) result.count = Number(saved.count) as 1 | 2 | 4;
    if (Number.isInteger(saved.durationSeconds) && Number(saved.durationSeconds) >= 1 && Number(saved.durationSeconds) <= 30)
      result.durationSeconds = Number(saved.durationSeconds);
    if (Array.isArray(saved.referenceAssetIds)) result.referenceAssetIds = [...new Set(saved.referenceAssetIds.filter((id): id is number => Number.isSafeInteger(id) && id > 0))].slice(0, 7);
    result.inputMode = saved.inputMode === "text" || saved.inputMode === "reference" ? saved.inputMode
      : result.referenceAssetIds.length ? "reference" : "text";
    if (mode === "video" && Number.isSafeInteger(saved.firstFrameAssetId) && Number(saved.firstFrameAssetId) > 0)
      result.firstFrameAssetId = Number(saved.firstFrameAssetId);
    const savedLabels = saved.referenceLabels && typeof saved.referenceLabels === "object" ? saved.referenceLabels as Record<string, string> : {};
    const indexed = reindexReferences(result.description, result.referenceAssetIds, savedLabels, result.referenceAssetIds);
    result.description = indexed.description; result.referenceLabels = indexed.labels;
    // The previous video UI used its sole selected image as a first frame.
    // Preserve that established role when restoring those drafts; do not reinterpret it as an auxiliary image.
    if (mode === "video" && saved.videoInputVersion !== 2 && result.inputMode === "reference" && result.referenceAssetIds.length === 1 && !result.firstFrameAssetId) {
      result.firstFrameAssetId = result.referenceAssetIds[0]!;
      result.referenceAssetIds = []; result.referenceLabels = {};
      result.description = result.description.replace(/@图片1/gu, "首帧图");
      result.inputMode = "text";
    }
    result.nextReference = result.referenceAssetIds.length + 1;
    if (Number.isSafeInteger(saved.preparedPlanId) && Number(saved.preparedPlanId) > 0) result.preparedPlanId = Number(saved.preparedPlanId);
    if (typeof saved.preparedSignature === "string") result.preparedSignature = saved.preparedSignature.slice(0, 16000);
    result.submission = readStudioSubmission(saved.submission);
    result.submissionInvalid = saved.submissionInvalid === true || saved.submission != null && !result.submission;
  } catch { /* A corrupt browser draft is ignored; server plans and results remain the source of truth. */ }
  return result;
}

/** Carry inactive image/video drafts when a local studio becomes a server project. */
export function migrateNewMediaDrafts(ownerId: number, projectId: number, storage?: Pick<Storage, "getItem" | "setItem">): {
  copied: MediaStudioMode[]; failed: MediaStudioMode[];
} {
  const copied: MediaStudioMode[] = [], failed: MediaStudioMode[] = [];
  if (!Number.isSafeInteger(ownerId) || ownerId <= 0 || !Number.isSafeInteger(projectId) || projectId <= 0)
    throw new Error("创作草稿迁移的账号或项目无效。");
  let journal: Pick<Storage, "getItem" | "setItem">;
  try { journal = storage ?? localStorage; }
  catch { return { copied, failed: ["image", "video"] }; }
  for (const mode of ["image", "video"] as const) {
    try {
      const target = `vimix.studio.media.v1:${ownerId}:${projectId}:${mode}`;
      // Even an empty/corrupt target belongs to that project and is not silently overwritten.
      if (journal.getItem(target) !== null) continue;
      const source = journal.getItem(`vimix.studio.media.v1:${ownerId}:new:${mode}`);
      if (source === null) continue;
      const parsed: unknown = JSON.parse(source);
      if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) throw new Error("原媒体草稿格式无效。");
      const draft = readMediaDraft(source, mode);
      draft.preparedPlanId = null; draft.preparedSignature = ""; draft.submission = null; draft.submissionInvalid = false;
      journal.setItem(target, JSON.stringify(draft)); copied.push(mode);
    } catch { failed.push(mode); }
  }
  return { copied, failed };
}

export function useMediaStudio(context: {
  mode: Readonly<Ref<MediaStudioMode>>;
  projectId: Readonly<Ref<number | null>>;
  ownerId: Readonly<Ref<number | null>>;
  onChanged?: () => void;
}) {
  const draft = ref<MediaStudioDraft>(emptyMediaDraft(context.mode.value));
  const preferences = ref<KindPreference[]>([]);
  const references = ref<Record<number, Asset>>({});
  const referenceLoading = ref(false), referenceErrors = ref<Record<number, string>>({});
  const history = ref<CanvasCandidate[]>([]);
  const selectedId = ref<number | null>(null);
  const pendingTask = ref<TaskView | null>(null);
  const recoveryTask = ref<TaskView | null>(null);
  const trackingPlanId = ref<number | null>(null), trackingStartedAt = ref<number | null>(null), clockNow = ref(Date.now());
  const generationNotice = ref(""), resultPending = ref(false);
  const preparing = ref(false), modelBusy = ref(false), uploading = ref(false), historyLoading = ref(false);
  const tasksReady = ref(false), modelsReady = ref(false), historyReady = ref(false);
  const error = ref(""), historyError = ref(""), modelError = ref(""), storageError = ref("");
  const savingId = ref<number | null>(null);
  const page = ref(1), total = ref(0);
  const scope = computed(() => `${context.ownerId.value ?? "anonymous"}:${context.projectId.value ?? "new"}:${context.mode.value}`);
  const primaryKind = computed<ModelKind>(() => context.mode.value === "image" ? "IMAGE" : "VIDEO");
  const primaryPreference = computed(() => preferences.value.find(item => item.kind === primaryKind.value));
  const imagePreference = computed(() => preferences.value.find(item => item.kind === "IMAGE"));
  const primaryModel = computed(() => primaryPreference.value?.effective ?? null);
  const videoCapabilities = computed(() => primaryModel.value?.videoInputCapabilities ?? {
    firstFrame: false, maxReferenceImages: 0, referenceImagesWithFirstFrame: false, referenceImagesWithoutFirstFrame: false,
    referenceImagesReady: false, unavailableReason: "当前模型未提供参考图能力，请重新读取模型或更换模型。",
  });
  const referenceLimit = computed(() => context.mode.value === "image" ? 7 : Math.max(0, videoCapabilities.value.maxReferenceImages));
  const maximumDuration = computed(() => Math.min(30, primaryModel.value?.maxDurationSeconds ?? 30));
  const modelBlocked = computed(() => !modelsReady.value || !primaryModel.value?.priceReady
    || (context.mode.value === "video" && !!draft.value.firstFrameAssetId && !videoCapabilities.value.firstFrame)
    || (context.mode.value === "video" && (draft.value.firstFrameAssetId || draft.value.inputMode === "reference" && draft.value.referenceAssetIds.length > 0)
      && !primaryModel.value?.inputTypes?.includes("image")));
  const results = computed(() => history.value.filter(item => item.kind === (context.mode.value === "image" ? "IMAGE" : "VIDEO")));
  const selected = computed(() => results.value.find(item => item.candidateId === selectedId.value) ?? results.value[0] ?? null);
  const hasMore = computed(() => page.value * 12 < total.value);
  const busy = computed(() => preparing.value || modelBusy.value || uploading.value);
  const inputSignature = computed(() => JSON.stringify({ ...draft.value, preparedPlanId: undefined, preparedSignature: undefined, submission: undefined, submissionInvalid: undefined }));
  const taskBlocker = computed(() => pendingTask.value ? generationGuardText(pendingTask.value) : "");
  const referenceRequired = computed(() => context.mode.value === "video" && draft.value.inputMode === "reference" && !draft.value.referenceAssetIds.length);
  const activeReferenceIds = computed(() => context.mode.value === "video" && draft.value.inputMode === "text" ? [] : draft.value.referenceAssetIds);
  const activeImageIds = computed(() => [...new Set([...(context.mode.value === "video" && draft.value.firstFrameAssetId ? [draft.value.firstFrameAssetId] : []), ...activeReferenceIds.value])]);
  const referenceInvalid = computed(() => activeImageIds.value.some(id => !!referenceErrors.value[id]));
  const referenceCheckPending = computed(() => activeImageIds.value.length > 0 && (referenceLoading.value
    || activeImageIds.value.some(id => !references.value[id] && !referenceErrors.value[id])));
  const videoInputBlocker = computed(() => {
    if (context.mode.value !== "video" || !modelsReady.value) return "";
    const cap = videoCapabilities.value;
    if (draft.value.firstFrameAssetId && activeReferenceIds.value.includes(draft.value.firstFrameAssetId)) return "首帧图已单独提交，无需重复添加为参考图，请移除重复参考图。";
    if (draft.value.firstFrameAssetId && !cap.firstFrame) return "当前模型接入暂不支持指定首帧图，请移除首帧或更换模型。";
    if (activeReferenceIds.value.length > cap.maxReferenceImages) return `当前模型接入最多支持 ${cap.maxReferenceImages} 张参考图，请移除多余图片或更换模型。`;
    if (activeReferenceIds.value.length && !cap.referenceImagesReady) return cap.unavailableReason || "当前模型接入尚不能提交辅助参考图，请更换模型。";
    if (activeReferenceIds.value.length && draft.value.firstFrameAssetId && !cap.referenceImagesWithFirstFrame) return "当前模型接入暂不支持首帧图和参考图同时使用，请调整输入或更换模型。";
    if (activeReferenceIds.value.length && !draft.value.firstFrameAssetId && !cap.referenceImagesWithoutFirstFrame) return "当前模型接入使用参考图时还需指定首帧图，请添加首帧或更换模型。";
    return "";
  });
  const referenceBlocker = computed(() => videoInputBlocker.value || (referenceCheckPending.value ? REFERENCE_LOADING_MESSAGE
    : referenceInvalid.value ? REFERENCE_FAILED_MESSAGE : ""));
  const generationWaiting = computed(() => trackingPlanId.value !== null || !!pendingTask.value &&
    ["QUEUED", "RUNNING", "CANCEL_REQUESTED", "UNKNOWN"].includes(pendingTask.value.status));
  const elapsedSeconds = computed(() => trackingStartedAt.value === null ? 0 : Math.max(0, Math.floor((clockNow.value - trackingStartedAt.value) / 1000)));
  const canPrepare = computed(() => !!context.ownerId.value && !busy.value && !draft.value.submissionInvalid && (!!draft.value.submission || !modelBlocked.value && (!generationWaiting.value || resultPending.value)
    && !referenceRequired.value && !referenceBlocker.value
    && (context.projectId.value === null || tasksReady.value && !pendingTask.value)
    && (!!draft.value.description.trim() || context.mode.value === "image" && draft.value.referenceAssetIds.length > 0)));
  let revision = 0, referenceRevision = 0, mounted = true, restoring = false;
  let previousScope = "", previousProject: number | null = null, previousOwner: number | null = null;
  let previousMode: MediaStudioMode = context.mode.value;
  let controller: AbortController | null = null;
  let autoSelectPlanId: number | null = null;
  const storageKey = () => `vimix.studio.media.v1:${scope.value}`;

  function persist(): boolean {
    if (restoring || !context.ownerId.value) return false;
    if (draft.value.submissionInvalid) { storageError.value = "生成记录无法读取，请先在任务列表核实原任务。"; return false; }
    try { localStorage.setItem(storageKey(), JSON.stringify(draft.value)); storageError.value = ""; return true; }
    catch { storageError.value = "本机草稿暂时无法保存，请在离开前保留输入内容。"; return false; }
  }

  async function loadReferences(): Promise<void> {
    const version = ++referenceRevision, expected = scope.value, token = getToken();
    const ids = [...new Set([...(context.mode.value === "video" && draft.value.firstFrameAssetId ? [draft.value.firstFrameAssetId] : []), ...draft.value.referenceAssetIds])];
    references.value = {}; referenceErrors.value = {}; referenceLoading.value = ids.length > 0;
    if (error.value === REFERENCE_LOADING_MESSAGE || error.value === REFERENCE_FAILED_MESSAGE) error.value = "";
    if (!ids.length) return;
    const values = await Promise.allSettled(ids.map(id => assetApi.get(id)));
    if (!mounted || version !== referenceRevision || scope.value !== expected || token !== getToken()) return;
    const loaded: Record<number, Asset> = {}, failed: Record<number, string> = {};
    values.forEach((result, index) => {
      const id = ids[index]!;
      if (result.status === "fulfilled" && result.value.asset?.id === id && result.value.asset.assetType === "IMAGE") loaded[id] = result.value.asset;
      else failed[id] = "读取失败或已失效";
    });
    references.value = loaded; referenceErrors.value = failed; referenceLoading.value = false;
  }

  function setReferences(ids: number[]): void {
    const unique = [...new Set(ids.filter(id => Number.isSafeInteger(id) && id > 0))].slice(0, 7);
    const indexed = reindexReferences(draft.value.description, draft.value.referenceAssetIds, draft.value.referenceLabels, unique);
    draft.value = { ...draft.value, description: indexed.description, referenceAssetIds: unique, referenceLabels: indexed.labels,
      nextReference: unique.length + 1, inputMode: unique.length ? "reference" : draft.value.inputMode };
    if (/@失效\d+/u.test(indexed.description)) error.value = REFERENCE_REMOVED_MESSAGE;
  }

  function setFirstFrame(id: number | null): void {
    if (busy.value || context.mode.value !== "video") return;
    draft.value.firstFrameAssetId = id != null && Number.isSafeInteger(id) && id > 0 ? id : null;
    error.value = "";
  }

  function setInputMode(mode: MediaInputMode): void {
    if (busy.value) return;
    draft.value.inputMode = mode;
    error.value = "";
  }

  async function reloadModels(): Promise<void> {
    const expected = scope.value, token = getToken();
    modelsReady.value = false; modelError.value = "";
    try {
      const value = await modelApi.preferences();
      if (!mounted || expected !== scope.value || token !== getToken()) return;
      preferences.value = value; modelsReady.value = true;
    } catch (cause) { if (mounted && expected === scope.value && token === getToken()) modelError.value = errorMessage(cause); }
  }

  async function changeModel(kind: "IMAGE" | "VIDEO", id: number): Promise<void> {
    if (busy.value || !Number.isSafeInteger(id) || id <= 0) return;
    const expected = scope.value, token = getToken();
    modelBusy.value = true; modelError.value = "";
    try {
      const next = await modelApi.update(kind, id, null);
      if (!mounted || expected !== scope.value || token !== getToken()) return;
      preferences.value = preferences.value.map(item => item.kind === kind ? next : item);
    } catch (cause) { if (mounted && expected === scope.value && token === getToken()) modelError.value = errorMessage(cause); }
    finally { if (mounted && expected === scope.value) modelBusy.value = false; }
  }

  function fromCandidate(item: CandidateView, generatedAt: string, taskStatus: string): CanvasCandidate {
    return { candidateId: item.id, kind: item.kind, title: item.title, status: item.status, taskStatus,
      planVersionId: item.planVersionId, shotId: item.shotId, shotNo: item.shotNo, previewUrl: item.url,
      thumbnailUrl: item.kind === "IMAGE" ? item.url : null, textContent: null, generatedAt, expiresAt: item.expiresAt,
      selectedForCompose: item.selectedForCompose, selectedForVideo: item.selectedForVideo, canRestore: item.canRestore,
      restoreUnavailableReason: item.restoreUnavailableReason, isDev: item.isDev };
  }

  function mergeHistory(rows: CanvasCandidate[], replace = false): void {
    const items = new Map((replace ? [] : history.value).map(item => [item.candidateId, item]));
    rows.forEach(item => items.set(item.candidateId, item));
    history.value = [...items.values()].sort((a, b) => b.candidateId - a.candidateId);
  }

  async function reloadResults(reset = true): Promise<void> {
    const id = context.projectId.value;
    if (!id || historyLoading.value) return;
    const version = revision, expected = scope.value, token = getToken(), nextPage = reset ? 1 : page.value + 1;
    const current = () => mounted && version === revision && expected === scope.value && token === getToken();
    historyLoading.value = true; historyError.value = "";
    const signal = controller?.signal;
    const responses = await Promise.allSettled([creativeApi.mediaHistory(id, "CANDIDATE", nextPage, signal), workbenchApi.mediaMessages(id, signal)]);
    if (!current()) return;
    const [candidateResponse, messageResponse] = responses;
    if (candidateResponse.status === "fulfilled") {
      mergeHistory(candidateResponse.value.candidates, reset); total.value = candidateResponse.value.total; page.value = nextPage;
      historyReady.value = true;
    } else historyError.value = errorMessage(candidateResponse.reason);
    if (messageResponse.status === "fulfilled") {
      tasksReady.value = true;
      const submitted = draft.value.submission;
      if (submitted && messageResponse.value.some(message => message.task?.planVersionId === submitted.planId)) {
        draft.value.submission = null; draft.value.preparedPlanId = null; draft.value.preparedSignature = "";
      }
      pendingTask.value = mediaTaskBlocker(messageResponse.value);
      recoveryTask.value = messageResponse.value.map(message => message.task).findLast(task => !!task &&
        (task.canRecoverResult === true || task.recoveryInProgress === true) &&
        (context.mode.value === "video" ? task.outputKind === "VIDEO" : ["IMAGE", "POSTER", "PRODUCT_IMAGE"].includes(task.outputKind ?? ""))) ?? null;
      mergeHistory(messageResponse.value.flatMap(message => message.task?.candidates.map(item => fromCandidate(item, message.createdAt, message.task!.status)) ?? []));
      const task = messageResponse.value.map(message => message.task).findLast(item => item?.planVersionId === trackingPlanId.value);
      if (!trackingPlanId.value && pendingTask.value?.planVersionId && ["QUEUED", "RUNNING", "CANCEL_REQUESTED", "UNKNOWN"].includes(pendingTask.value.status)) {
        trackingPlanId.value = pendingTask.value.planVersionId;
        const source = messageResponse.value.findLast(message => message.task?.id === pendingTask.value?.id);
        const startedAt = Date.parse(source?.createdAt ?? "");
        trackingStartedAt.value = Number.isFinite(startedAt) && startedAt <= Date.now() ? startedAt : Date.now();
        clockNow.value = Date.now(); resultPending.value = false;
        autoSelectPlanId = trackingPlanId.value;
      }
      const latest = trackingPlanId.value === null ? undefined : results.value.find(item => item.planVersionId === trackingPlanId.value && item.previewUrl && ["AVAILABLE", "SAVED"].includes(item.status));
      if (autoSelectPlanId !== null) {
        if (latest) { selectedId.value = latest.candidateId; autoSelectPlanId = null; }
      }
      if (trackingPlanId.value && task && !["QUEUED", "RUNNING", "CANCEL_REQUESTED", "UNKNOWN"].includes(task.status) && candidateResponse.status === "fulfilled") {
        if (task.status === "SUCCEEDED" && !latest) resultPending.value = true;
        else {
          generationNotice.value = task.status === "SUCCEEDED" || task.recoveredResultCount ? ""
            : task.errorMessage || "本次任务未完成，请查看任务状态。";
          trackingPlanId.value = null; trackingStartedAt.value = null; autoSelectPlanId = null; resultPending.value = false;
        }
      }
    } else {
      tasksReady.value = false;
      historyError.value = historyError.value || `任务状态读取失败：${errorMessage(messageResponse.reason)}`;
    }
    historyLoading.value = false;
  }

  async function prepare(): Promise<boolean> {
    if (!draft.value.submission && referenceRequired.value) { error.value = "请先上传或从素材库选择至少一张参考图。"; return false; }
    if (!draft.value.submission && referenceBlocker.value) { error.value = referenceBlocker.value; return false; }
    if (!canPrepare.value || !context.projectId.value) return false;
    const version = revision, expected = scope.value, token = getToken(), id = context.projectId.value, initialSignature=inputSignature.value;
    preparing.value = true; error.value = "";
    const current = () => mounted && version === revision && expected === scope.value && token === getToken();
    const attempt = { submission: null as StudioPlanSubmission | null };
    const submit = async (submission: StudioPlanSubmission): Promise<boolean> => {
      if (!current()) return false;
      draft.value.submission = submission;
      if (!persist()) throw new Error("生成记录保存失败，请重试。");
      attempt.submission = submission;
      await submitStudioPlan(submission);
      if (!current()) return false;
      draft.value.submission = null;
      started(submission.planId); return true;
    };
    const submitPlan = async (planId: number): Promise<boolean> => {
      const stage = context.mode.value === "image" ? "IMAGES" : "DIRECT_VIDEO";
      const modelId = primaryModel.value?.id;
      const quote = await workbenchApi.quote(planId, stage);
      if (!current()) return false;
      if (initialSignature !== inputSignature.value) throw new Error("输入已更新，请重新生成。");
      if (referenceBlocker.value) throw new Error(referenceBlocker.value);
      const line = quote.lines.find(line => line.kind === (context.mode.value === "image" ? "IMAGE" : "VIDEO"));
      if (line?.modelId !== modelId) { void reloadModels(); throw new Error("所选模型已变化，请重新生成。"); }
      return submit(studioSubmissionFromQuote(quote, planId, stage));
    };
    try {
      // An uncertain POST can only replay its persisted key and original body.
      if (draft.value.submission) return await submit(draft.value.submission);
      // Recheck the authoritative task projection immediately before creating another editable plan.
      const messages = await workbenchApi.mediaMessages(id);
      if (!current()) return false;
      if (initialSignature !== inputSignature.value) { error.value = "输入已更新，请重新生成。"; return false; }
      pendingTask.value = mediaTaskBlocker(messages); tasksReady.value = true;
      if (pendingTask.value) throw new Error(generationGuardText(pendingTask.value));
      if (referenceBlocker.value) throw new Error(referenceBlocker.value);
      if (draft.value.preparedPlanId && draft.value.preparedSignature === inputSignature.value) {
        const prior = await workbenchApi.plan(draft.value.preparedPlanId);
        if (!current()) return false;
        if (initialSignature !== inputSignature.value) { error.value = "输入已更新，请重新生成。"; return false; }
        if (referenceBlocker.value) throw new Error(referenceBlocker.value);
        const previousShot=prior.shots[0];
        const videoMatches=context.mode.value !== "video" || (prior.shots.length===1 && prior.plan.aspectRatio===draft.value.aspectRatio
          && previousShot?.generationMethod===(draft.value.firstFrameAssetId ? "IMAGE_TO_VIDEO" : activeReferenceIds.value.length ? "REFERENCE_TO_VIDEO" : "TEXT_TO_VIDEO")
          && (prior.firstFrameAssets?.[String(previousShot.id)] ?? null)===draft.value.firstFrameAssetId
          && JSON.stringify(prior.shotAssets[String(previousShot.id)] ?? [])===JSON.stringify(activeReferenceIds.value));
        if (prior.plan.status === "DRAFT" && prior.plan.projectId === id && videoMatches) {
          return await submitPlan(prior.plan.id);
        }
      }
      let prompt = context.mode.value === "image"
        ? compileImagePrompt({ description: draft.value.description, style: draft.value.style, composition: draft.value.composition,
          lighting: draft.value.lighting, avoidText: draft.value.avoidText })
        : [draft.value.description.trim(), draft.value.style.trim() ? `画面风格：${draft.value.style.trim()}` : ""].filter(Boolean).join("\n");
      if (context.mode.value === "video" && draft.value.inputMode === "text" && /@图片\d+/u.test(prompt))
        throw new Error("文字创作不使用参考图，请切换到参考图创作后再使用图片标记。");
      prompt = compileReferenceMentions(prompt, activeReferenceIds.value.map(assetId => draft.value.referenceLabels[assetId]!));
      if (!prompt || prompt.length > 4000) throw new Error("完整生成描述需在 1–4000 字符之间，请缩短描述或风格要求。 ");
      if (context.mode.value === "video" && (!Number.isInteger(draft.value.durationSeconds) || draft.value.durationSeconds < 1 || draft.value.durationSeconds > maximumDuration.value))
        throw new Error(`当前视频模型的时长需在 1–${maximumDuration.value} 秒之间。`);
      const signature = inputSignature.value;
      const result = await mediaStudioApi.prepare(id, { kind: context.mode.value === "image" ? "IMAGE" : "VIDEO", prompt,
        title: draft.value.description.trim().split(/\n/)[0]!.slice(0, 60) || "参考图片创作", aspectRatio: draft.value.aspectRatio,
        referenceAssetIds: [...activeReferenceIds.value], count: context.mode.value === "image" ? draft.value.count : 1,
        firstFrameAssetId: context.mode.value === "video" ? draft.value.firstFrameAssetId : null,
        durationSeconds: draft.value.durationSeconds });
      if (!current()) return false;
      if (result.plan.projectId !== id) throw new Error("返回的创作方案不属于当前项目，请刷新后重试。");
      draft.value.preparedPlanId = result.plan.id; draft.value.preparedSignature = signature;
      context.onChanged?.();
      if (inputSignature.value !== signature) { error.value = "输入已更新，请重新生成。"; return false; }
      return await submitPlan(result.plan.id);
    } catch (cause) {
      if (current()) {
        const attempted = attempt.submission;
        // Polling may already have found the accepted task before a delayed POST times out.
        if (attempted && !draft.value.submission) { started(attempted.planId); return true; }
        if (attempted && definiteStudioSubmissionFailure(cause)) draft.value.submission = null;
        error.value = attempted && !definiteStudioSubmissionFailure(cause) ? "提交结果待确认，请重试核实原请求。" : errorMessage(cause);
      }
      return false;
    }
    finally { if (current()) preparing.value = false; }
  }

  async function upload(file: File, target: "reference" | "firstFrame" = "reference"): Promise<void> {
    if (busy.value) return;
    const limit = referenceLimit.value;
    if (target === "reference" && draft.value.referenceAssetIds.length >= limit) { error.value = `当前模型最多选择 ${limit} 张参考图，请先移除一张或更换模型。`; return; }
    if (target === "firstFrame" && (context.mode.value !== "video" || !videoCapabilities.value.firstFrame)) { error.value = "当前模型接入暂不支持指定首帧图。"; return; }
    if (!file.type.startsWith("image/")) { error.value = "请选择图片文件作为参考素材。"; return; }
    const expected = scope.value, token = getToken(); uploading.value = true; error.value = "";
    try {
      const result = await assetApi.upload("IMAGE", file);
      if (!mounted || expected !== scope.value || token !== getToken()) return;
      if (target === "firstFrame") draft.value.firstFrameAssetId = result.asset.id;
      else setReferences([...draft.value.referenceAssetIds, result.asset.id]);
      references.value = { ...references.value, [result.asset.id]: result.asset };
    } catch (cause) { if (mounted && expected === scope.value && token === getToken()) error.value = errorMessage(cause); }
    finally { if (mounted && expected === scope.value) uploading.value = false; }
  }

  async function saveResult(candidate: CanvasCandidate): Promise<boolean> {
    if (savingId.value || candidate.status !== "AVAILABLE") return false;
    const expected = scope.value, token = getToken(); savingId.value = candidate.candidateId; error.value = "";
    try {
      await workbenchApi.saveCandidate(candidate.candidateId);
      if (!mounted || expected !== scope.value || token !== getToken()) return false;
      history.value = history.value.map(item => item.candidateId === candidate.candidateId ? { ...item, status: "SAVED" } : item);
      context.onChanged?.(); return true;
    } catch (cause) { if (mounted && expected === scope.value && token === getToken()) error.value = errorMessage(cause); return false; }
    finally { if (mounted && expected === scope.value) savingId.value = null; }
  }

  async function useResult(candidate: CanvasCandidate): Promise<Asset | null> {
    if (savingId.value || candidate.kind !== "IMAGE" || !["AVAILABLE", "SAVED"].includes(candidate.status)) return null;
    const expected = scope.value, token = getToken(); savingId.value = candidate.candidateId; error.value = "";
    const current = () => mounted && expected === scope.value && token === getToken();
    try {
      const work = await workbenchApi.saveCandidate(candidate.candidateId);
      if (!current()) return null;
      history.value = history.value.map(item => item.candidateId === candidate.candidateId ? { ...item, status: "SAVED" } : item);
      const asset = await workApi.move(work.id);
      if (!current()) return null;
      const detail = await assetApi.get(asset.id);
      if (!current()) return null;
      context.onChanged?.(); return detail.asset;
    } catch (cause) { if (current()) error.value = errorMessage(cause); return null; }
    finally { if (mounted && expected === scope.value) savingId.value = null; }
  }

  async function reuseResult(candidate: CanvasCandidate): Promise<void> {
    if (!candidate.planVersionId || busy.value) return;
    const expected = scope.value, token = getToken(), signature = inputSignature.value;
    preparing.value = true; error.value = "";
    const current = () => mounted && expected === scope.value && token === getToken();
    try {
      const plan = await workbenchApi.plan(candidate.planVersionId);
      if (!current() || signature !== inputSignature.value) return;
      const shot = plan.shots.find(item => item.id === candidate.shotId) ?? plan.shots[0];
      if (!shot) throw new Error("原方案已没有可复用的镜头描述。");
      draft.value.description = shot.prompt;
      draft.value.style = ""; draft.value.composition = ""; draft.value.lighting = ""; draft.value.avoidText = false;
      draft.value.count = 1; draft.value.durationSeconds = Math.max(1, Math.round(shot.durationMs / 1000));
      const ratio = plan.plan.aspectRatio as string | undefined;
      if (ratio && ["9:16", "16:9", ...(context.mode.value === "image" ? ["1:1", "2:1"] : [])].includes(ratio))
        draft.value.aspectRatio = ratio as MediaStudioDraft["aspectRatio"];
      const videoInputs = videoShotInputs(plan, shot);
      const reusedReferences = context.mode.value === "video" ? videoInputs.referenceAssetIds : plan.shotAssets[String(shot.id)] ?? [];
      setReferences(reusedReferences);
      if (context.mode.value === "video") {
        draft.value.firstFrameAssetId = videoInputs.firstFrameAssetId;
        draft.value.inputMode = reusedReferences.length ? "reference" : "text";
      }
    } catch (cause) { if (current()) error.value = errorMessage(cause); }
    finally { if (current()) preparing.value = false; }
  }

  function started(planId: number): void {
    trackingPlanId.value = planId; autoSelectPlanId = planId;
    trackingStartedAt.value = clockNow.value = Date.now(); generationNotice.value = ""; resultPending.value = false;
    draft.value.preparedPlanId = null; draft.value.preparedSignature = "";
    context.onChanged?.(); void reloadResults();
  }
  function selectResult(id: number): void { selectedId.value = id; autoSelectPlanId = null; }
  function optimize(): void { try { draft.value.description = optimizeImageDescription(draft.value.description); error.value = ""; } catch (cause) { error.value = errorMessage(cause); } }
  function mention(assetId: number): void {
    const label = draft.value.referenceLabels[assetId];
    if (label && draft.value.referenceAssetIds.includes(assetId) && draft.value.description.length + label.length + 2 <= 4000) {
      draft.value.inputMode = "reference";
      draft.value.description += `${draft.value.description && !draft.value.description.endsWith(" ") ? " " : ""}@${label} `;
    }
  }

  watch(draft, persist, { deep: true, flush: "sync" });
  watch(() => draft.value.description, value => {
    if (error.value === REFERENCE_REMOVED_MESSAGE && !/@失效\d+/u.test(value)) error.value = "";
  }, { flush: "sync" });
  watch(() => `${draft.value.firstFrameAssetId ?? ""}:${draft.value.referenceAssetIds.join(",")}`, () => { void loadReferences(); }, { flush: "sync" });
  watch(scope, () => {
    revision++; referenceRevision++; controller?.abort(); controller = new AbortController();
    const newlyIdentified = previousScope && previousOwner === null && context.ownerId.value !== null && previousProject === context.projectId.value && previousMode === context.mode.value;
    const migration = previousScope && previousMode === context.mode.value &&
      (previousProject === null && context.projectId.value !== null && previousOwner === context.ownerId.value || newlyIdentified) ? draft.value : null;
    restoring = true;
    let stored: string | null = null;
    try { stored = localStorage.getItem(storageKey()); } catch { storageError.value = "本机草稿存储不可用。"; }
    const keepInitialInput = newlyIdentified && migration && (migration.description.length > 0 || migration.referenceAssetIds.length > 0 || migration.firstFrameAssetId !== null || migration.inputMode === "reference");
    draft.value = migration && (!stored || keepInitialInput) ? readMediaDraft(JSON.stringify(migration), context.mode.value) : readMediaDraft(stored, context.mode.value);
    restoring = false; previousScope = scope.value; previousProject = context.projectId.value; previousOwner = context.ownerId.value; previousMode = context.mode.value;
    history.value = []; references.value = {}; referenceErrors.value = {}; referenceLoading.value = false; selectedId.value = null; pendingTask.value = null; recoveryTask.value = null;
    historyReady.value = false; tasksReady.value = false; modelsReady.value = false;
    historyLoading.value = false; preparing.value = false; modelBusy.value = false; uploading.value = false; savingId.value = null;
    error.value = ""; historyError.value = ""; generationNotice.value = ""; page.value = 1; total.value = 0;
    trackingPlanId.value = null; trackingStartedAt.value = null; autoSelectPlanId = null; resultPending.value = false;
    persist();
    if (context.ownerId.value) { void reloadModels(); void loadReferences(); if (context.projectId.value) void reloadResults(); }
  }, { immediate: true, flush: "sync" });
  const timer = setInterval(() => { clockNow.value = Date.now(); if ((pendingTask.value || trackingPlanId.value || recoveryTask.value) && Math.floor(clockNow.value / 1000) % 2 === 0) void reloadResults(); }, 1000);
  onScopeDispose(() => { mounted = false; revision++; referenceRevision++; controller?.abort(); clearInterval(timer); });

  return { draft, references, referenceLoading, referenceErrors, referenceInvalid, referenceCheckPending, referenceBlocker, loadReferences, preferences, primaryPreference, imagePreference, primaryModel, maximumDuration, modelBlocked,
    results, selected, selectedId, selectResult, hasMore, pendingTask, recoveryTask, taskBlocker, generationWaiting, elapsedSeconds, generationNotice, resultPending, busy, preparing, modelBusy, uploading,
    historyLoading, historyReady, tasksReady, modelsReady, error, historyError, modelError, storageError, savingId,
    canPrepare, referenceRequired, activeReferenceIds, videoCapabilities, referenceLimit, videoInputBlocker, setReferences, setFirstFrame, setInputMode, reloadModels, changeModel, reloadResults, prepare, upload, saveResult,
    useResult, reuseResult, optimize, mention };
}
