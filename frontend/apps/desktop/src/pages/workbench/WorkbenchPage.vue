<script setup lang="ts">
import ContentTransition from "@/components/common/ContentTransition.vue";
import { computed, nextTick, onBeforeUnmount, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import ChatHeader from "@/components/workbench/ChatHeader.vue";
import ChatComposer from "@/components/workbench/ChatComposer.vue";
import MessageList from "@/components/workbench/MessageList.vue";
import NewCreationHero from "@/components/workbench/NewCreationHero.vue";
import SidePanel from "@/components/workbench/SidePanel.vue";
import ConfirmGenerateDialog from "@/components/workbench/ConfirmGenerateDialog.vue";
import CandidateEditDialog from "@/components/workbench/CandidateEditDialog.vue";
import RepeatConfigDialog from "@/components/workbench/RepeatConfigDialog.vue";
import ReferenceBrief from "@/components/workbench/ReferenceBrief.vue";
import ReplaceModeBar from "@/components/workbench/ReplaceModeBar.vue";
import ProjectElementCanvas from "@/components/canvas/ProjectElementCanvas.vue";
import ModalDialog from "@/components/common/ModalDialog.vue";
import ProjectAudioPanel from "@/components/creation/ProjectAudioPanel.vue";
import ImageDesignDialog from "@/components/creation/ImageDesignDialog.vue";
import { assetApi, workbenchApi } from "@/api/modules";
import { errorMessage, getToken, newKey } from "@/api/http";
import { useReturnRefresh } from "@/composables/useReturnRefresh";
import { useWorkbench } from "@/composables/useWorkbench";
import { useWorkbenchContext } from "@/composables/use-workbench-context";
import { useWorkbenchDraft } from "@/composables/use-workbench-draft";
import { useWorkbenchPendingContext } from "@/composables/use-workbench-pending-context";
import type { DragSource } from "@/components/canvas/elementTypes";
import { useWorkbenchCanvasEntry } from "@/composables/use-workbench-canvas-entry";
import { prepareImageDesignReferences, resolveImageDesignReference } from "@/composables/image-design-handoff";
import { useCandidateActions } from "@/composables/use-candidate-actions";
import { useTaskResultRecovery } from "@/composables/use-task-result-recovery";
import { useShortfall } from "@/composables/useShortfall";
import { useLibrary } from "@/stores/library";
import { useSession } from "@/stores/session";
import { useToast } from "@/stores/toast";
import { useUi, type CanvasPlacement } from "@/stores/ui";
import type { Asset, CandidateView, GenerationStage, MessageView, ProjectMode, ReplaceMode, TaskView } from "@/types/content";
import type { ComposerReference, ImageDesign, ImageDesignReanalysis } from "@/types/creative";

/** UI-03／04／05／07／08：同一工作台内的连续创作；任务与结果都留在原会话，输入常驻。 */
const route = useRoute();
const router = useRouter();
const library = useLibrary();
const session = useSession();
const toast = useToast();
const ui = useUi();
const handleShortfall = useShortfall();
const projectId = computed(() => (route.params.projectId ? Number(route.params.projectId) : null));
const wb = useWorkbench(projectId, computed(() => session.profile?.id ?? null));
const resultRecovery = useTaskResultRecovery(computed(() => `${session.profile?.id}:${session.token}:${projectId.value}`),
  async () => { await Promise.all([wb.refreshMessages(), wb.refreshDetail()]); });
useReturnRefresh(wb.load);

const project = computed(() => wb.detail.value?.project ?? null);
const composerDraft = useWorkbenchDraft({
  userId: computed(() => session.profile?.id ?? null),
  projectId,
  project,
  saveProjectDraft: async (id, value) => { await workbenchApi.draft(id, value); },
});
const text = composerDraft.text;
const references = ref<ComposerReference[]>([]);
const audioIntent = ref<"ARRANGE" | "TRANSCRIBE">("ARRANGE");
const audioOpen = ref(false);
const audioDirty = ref(false);
const closeAudioConfirm = ref(false);
const audioCandidate = ref<CandidateView | null>(null);
const removeProjectConfirm = ref(false);
const editDesign = ref<ImageDesign | null>(null);
const projectCandidates = computed(() => [...new Map(wb.messages.value.flatMap(message => message.task?.candidates ?? []).map(candidate => [candidate.id, candidate])).values()]);
const sending = ref(false);
const modelSaving = ref(false);
const selectionBusy = ref(false);
const contextHeight = ref(0);
const deletingProject = ref(false);
let deleteVersion = 0;
const maxTextPoints = 20;
const draftMode = ref<ProjectMode>("SAME_STYLE");
const draftReplaceMode = ref<ReplaceMode>("NONE");
const draftCreatorId = ref<number | null>(null);
const draftRule = ref<number | null>(null);
const draftReference = ref<number | null>(null);
const modelId = ref<number | null>(null);
const effort = ref<string | null>(null);
const confirmPlanId = ref<number | null>(null);
const resumeTaskId = ref<number | null>(null);
const focusedTaskId = ref<number | null>(null);
const focusRequestKey = ref(0);
const confirmStage = ref<GenerationStage>("IMAGES");
const confirmShotId = ref<number | null>(null);
const editCandidate = ref<CandidateView | null>(null);
const editMode = ref<"modify" | "optimize">("modify");
const ownerId = computed(() => session.profile?.id ?? null);
const canvasVisible = computed(() => ui.canvasOpen && projectId.value !== null);
const canvasMounted = ref(false);
watch(canvasVisible, visible => { if (visible) canvasMounted.value = true; }, { immediate: true });
watch(ownerId, () => { ui.setCanvasOpen(false); canvasMounted.value = false; }, { flush: "sync" });
const { busy: canvasBusy, open: openCanvas } = useWorkbenchCanvasEntry({
  projectId, ownerId, path: computed(() => route.fullPath),
  blocked: computed(() => sending.value || selectionBusy.value || deletingProject.value), token: getToken,
  ensureProject: () => ensureProject(text.value.trim() || undefined),
  openCreatedProject: (id, current) => openCreatedProject(id, route.fullPath, session.profile?.id, current),
  isAtProject: id => router.currentRoute.value.path === `/workbench/${id}`,
  navigate: async id => {
    if (router.currentRoute.value.path === `/workbench/${id}`) {
      ui.setCanvasOpen(true);
      referencePickerOpen.value = false;
      creatorProfileOpen.value = false;
    }
  }, onError: cause => toast.error(errorMessage(cause)),
});

function toggleCanvas(): void {
  if (canvasVisible.value) ui.setCanvasOpen(false);
  else void openCanvas();
}

function chooseCanvasPlacement(placement: CanvasPlacement): void {
  ui.setCanvasPlacement(placement);
  if (!canvasVisible.value) void openCanvas();
}

function showMaterialsPanel(): void {
  ui.setCanvasOpen(false);
  if (!ui.sidePanelOpen) ui.toggleSidePanel();
}

function toggleMaterialsPanel(): void {
  if (canvasVisible.value) showMaterialsPanel();
  else ui.toggleSidePanel();
}

async function canvasGenerated(): Promise<void> {
  await Promise.allSettled([wb.refreshMessages(), wb.refreshDetail(), wb.refreshEstimate()]);
}
const candidateScope = computed(() => `${ownerId.value}:${route.fullPath}`);
let sendEpoch = 0;
watch(candidateScope, () => { sendEpoch++; }, { flush: "sync" });
watch(candidateScope, () => { focusedTaskId.value = null; }, { flush: "sync" });
const candidateActions = useCandidateActions(candidateScope, wb.refreshMessages,
  (message, failed) => failed ? toast.error(message) : toast.success(message));
const currentTextModel = computed(() => wb.textPref.value?.options.find(m => m.id === modelId.value) ?? null);
watch(candidateScope, () => { editCandidate.value = null; editDesign.value = null; confirmPlanId.value = null; references.value = []; audioOpen.value = false; audioDirty.value = false; closeAudioConfirm.value = false; removeProjectConfirm.value = false; }, { flush: "sync" });
const repeatOpen = ref(false);
const referencePickerOpen = ref(false);
const creatorProfileOpen = ref(false);
let creatorProfileReturnFocus: HTMLElement | null = null;
const referenceAnalysisRevision = ref(0);
watch(candidateScope, () => { referencePickerOpen.value = false; }, { flush: "sync" });
watch(candidateScope, () => { creatorProfileOpen.value = false; creatorProfileReturnFocus = null; }, { flush: "sync" });
watch(candidateScope, () => { deleteVersion++; deletingProject.value = false; }, { flush: "sync" });
let pageActive = true;
onBeforeUnmount(() => { pageActive = false; deleteVersion++; });

function isCurrentPage(path: string, ownerId: number | undefined): boolean {
  return pageActive && route.fullPath === path && session.profile?.id === ownerId;
}

const mode = computed<ProjectMode>(() => project.value?.mode ?? draftMode.value);
const creatorId = computed(() => (project.value ? project.value.creatorId : draftCreatorId.value));
watch(creatorId, () => { creatorProfileOpen.value = false; creatorProfileReturnFocus = null; }, { flush: "sync" });
const creator = computed(() => library.creator(creatorId.value) ?? null);
const selections = computed(() => wb.detail.value?.selections ?? []);
const ruleVersionId = computed(() => project.value
  ? selections.value.find(s => s.itemType === "RULE")?.itemId ?? project.value.ruleVersionId
  : draftRule.value);
const referenceVideoId = computed(() => project.value ? project.value.referenceVideoId : draftReference.value);
const canvasRefreshKey = computed(() => `${mode.value}:${referenceVideoId.value}:${wb.detail.value?.latestPlan?.id ?? ''}:${referenceAnalysisRevision.value}:${wb.messages.value.map(message => `${message.id}:${message.status}:${message.status === 'RUNNING' ? '' : message.content.length}:${message.task?.status ?? ''}:${message.task?.candidates.map(candidate => `${candidate.id}-${candidate.status}-${candidate.selectedForCompose}-${candidate.selectedForVideo}`).join(',') ?? ''}`).join('|')}`);
const { sources: selectedSources } = useWorkbenchContext({ selections, ruleVersionId, creatorId, ownerId, projectId });
const pendingContext = useWorkbenchPendingContext({ ownerId, projectId });
const pendingAssets = computed(() => wb.selectedAssets.value.filter(asset => pendingContext.pending("ASSET", asset.id)));
const pendingSources = computed(() => selectedSources.value.filter(source => pendingContext.pending(source.itemType, source.itemId)));
const crumbs = computed(() => [creator.value?.nickname ?? "未选博主", project.value?.title ?? "新建创作"]);
const focusMessageId = computed(() => {
  if (focusedTaskId.value === null && route.query.message) return Number(route.query.message);
  const taskId = focusedTaskId.value ?? Number(route.query.task ?? 0);
  return taskId ? wb.messages.value.find((m) => m.task?.id === taskId || m.chatTask?.id === taskId)?.id ?? null : null;
});

function queryItemId(value: unknown): number | null {
  if (typeof value !== "string" || !/^\d+$/.test(value)) return null;
  const id = Number(value);
  return Number.isSafeInteger(id) && id > 0 ? id : null;
}

// 同一个新建页会复用组件；导航更换来源时同步草稿上下文，保留已输入的内容。
watch([() => route.query.creator, () => route.query.reference], ([creatorValue, referenceValue]) => {
  if (projectId.value !== null) return;
  const nextCreator = queryItemId(creatorValue);
  const nextReference = queryItemId(referenceValue);
  const creatorChanged = nextCreator !== draftCreatorId.value;
  const referenceChanged = nextReference !== draftReference.value;
  if (creatorChanged) {
    draftCreatorId.value = nextCreator;
    draftRule.value = null;
  }
  if (referenceChanged) draftReference.value = nextReference;
  if (creatorChanged || referenceChanged) {
    draftMode.value = nextReference ? "REFERENCE" : "SAME_STYLE";
    draftReplaceMode.value = "NONE";
  }
}, { immediate: true });

watch(() => wb.textPref.value, pref => {
  modelId.value = pref?.selectedModelId ?? null;
  effort.value = pref?.reasoningEffort ?? null;
}, { immediate: true });

async function selectModel(id: number | null, reasoningEffort: string | null): Promise<void> {
  if (modelSaving.value) return;
  modelSaving.value = true;
  try { await wb.selectTextModel(id, reasoningEffort); }
  catch (cause) { toast.error(errorMessage(cause)); }
  finally { modelSaving.value = false; }
}

async function ensureProject(title?: string): Promise<number> {
  if (projectId.value) return projectId.value;
  const ownerId = session.profile?.id;
  if (!ownerId) throw new Error("请先登录后再选择资料");
  const created = await workbenchApi.create({ creatorId: draftCreatorId.value, mode: draftMode.value,
    replaceMode: draftMode.value === "REFERENCE" ? draftReplaceMode.value : "NONE",
    title: title ? title.slice(0, 24) : undefined, referenceVideoId: draftReference.value, ruleVersionId: draftRule.value });
  if (session.profile?.id !== ownerId) throw new Error("账号已切换，请重新操作");
  return created.project.id;
}

async function send(): Promise<void> {
  const content = text.value.trim() || (pendingAssets.value.some(asset => asset.assetType === "IMAGE")
    ? "请分析本轮图片中的人物、商品、场景、颜色、构图与可见文字，区分可直接观察的特征、推测和需要我补充的商品事实。先给出分析与适合的创作方向，不直接调用图片或视频生成。" : "");
  if (!content || sending.value || modelSaving.value || selectionBusy.value || deletingProject.value || canvasBusy.value) return;
  if (!wb.textPref.value?.options.some(model => model.id === modelId.value && model.priceReady)) {
    toast.error("请选择一个可用的文本模型");
    return;
  }
  const submittedDraft = composerDraft.capture();
  const sourcePath = route.fullPath;
  const ownerId = session.profile?.id;
  const sourceToken = getToken(), sourceEpoch = sendEpoch;
  const current = () => sourceEpoch === sendEpoch && sourceToken === getToken() && isCurrentPage(sourcePath, ownerId);
  const submittedModelId = modelId.value, submittedEffort = effort.value, submittedAudioIntent = audioIntent.value;
  const submittedContext = pendingContext.capture([
    ...selections.value, ...selectedSources.value.map(source => ({ itemType: source.itemType, itemId: source.itemId })),
  ]);
  const submittedReferenceObjects = new Set(references.value);
  const submittedReferences = references.value.map(({ type, id }) => ({ type, id }));
  const audioAssetIds = submittedAudioIntent === "TRANSCRIBE"
    ? pendingAssets.value.filter(asset => asset.assetType === "AUDIO").map(asset => asset.id) : [];
  sending.value = true;
  const isNew = !projectId.value;
  try {
    const id = await ensureProject(content);
    if (!current()) return;
    await workbenchApi.send(id, { text: content, clientMessageId: newKey(), textModelId: submittedModelId,
      reasoningEffort: submittedEffort, maxPoints: maxTextPoints, references: submittedReferences, audioIntent: submittedAudioIntent, audioAssetIds });
    composerDraft.complete(submittedDraft);
    if (!current()) return;
    pendingContext.complete(submittedContext, id);
    references.value = references.value.filter(reference => !submittedReferenceObjects.has(reference));
    audioIntent.value = "ARRANGE";
    if (isNew) {
      await library.refresh();
      if (current()) {
        composerDraft.moveToProject(id);
        void router.replace(`/workbench/${id}`);
      }
    } else if (projectId.value === id) {
      await wb.refreshMessages();
      void wb.refreshEstimate();
    }
  } catch (error) {
    if (current() && !handleShortfall(error, sourcePath, () => { if (current()) void send(); })) toast.error(errorMessage(error));
  } finally {
    sending.value = false;
  }
}

function referenceObject(reference: ComposerReference): void {
  if (references.value.some(item => item.type === reference.type && item.id === reference.id)) return;
  if (references.value.length >= 8) { toast.error("每轮最多引用 8 个对象，请移除不需要的引用"); return; }
  references.value.push(reference);
  void nextTick(() => document.querySelector<HTMLTextAreaElement>('textarea[aria-label="对话输入"]')?.focus());
}
function referenceCandidate(candidate: CandidateView): void {
  referenceObject({ type: "CANDIDATE", id: candidate.id, label: candidate.title, previewUrl: candidate.kind === "IMAGE" ? candidate.url : null });
}
function referenceAsset(asset: Asset): void { referenceObject({ type: "ASSET", id: asset.id, label: asset.name, previewUrl: asset.assetType === "IMAGE" ? asset.url : null }); }
async function referenceDesign(design: ImageDesign): Promise<void> {
  const id = projectId.value; if (id === null) return;
  const path = route.fullPath; const owner = session.profile?.id; const token = getToken();
  const current = () => isCurrentPage(path, owner) && token === getToken();
  try { const reference = await resolveImageDesignReference(id, design, current); if (current()) { referenceObject(reference); text.value = `${text.value ? `${text.value}\n\n` : ""}请调整这版图片设计「${design.title}」：`; } }
  catch (cause) { if (current()) toast.error(errorMessage(cause)); }
}
async function reanalyzeDesign(request: ImageDesignReanalysis): Promise<void> {
  const id = projectId.value; if (id === null || selectionBusy.value || sending.value || deletingProject.value || canvasBusy.value) return;
  const additional = request.sourceAssetIds.filter(assetId => !references.value.some(item => item.type === "ASSET" && item.id === assetId));
  if (references.value.length + additional.length > 8) { toast.error("本轮引用超过 8 个，请先移除不需要的引用，再更换设计参考图"); return; }
  const path = route.fullPath; const owner = session.profile?.id; const token = getToken();
  const current = () => isCurrentPage(path, owner) && token === getToken();
  selectionBusy.value = true;
  try {
    const prepared = await prepareImageDesignReferences(id, request.sourceAssetIds, current);
    if (prepared.selections) await wb.applySelections(id, prepared.selections);
    if (!current()) return;
    for (const asset of prepared.assets) referenceAsset(asset);
    text.value = `${text.value ? `${text.value}\n\n` : ""}${request.text}`;
    toast.success("新参考图和设计要求已放入输入框，点击发送后开始重新分析");
  } catch (cause) { if (current()) toast.error(errorMessage(cause)); }
  finally { if (current()) selectionBusy.value = false; }
}
function referenceText(message: Pick<MessageView, "content">): void {
  text.value = `${text.value ? `${text.value}\n\n` : ""}针对这段文案：\n「${message.content}」\n请`;
  void nextTick(() => document.querySelector<HTMLTextAreaElement>('textarea[aria-label="对话输入"]')?.focus());
}
function startImageDesign(): void {
  text.value = text.value || "请基于我上传的商品图片和已确认的商品事实，设计一张宣传海报。先分析可见元素、颜色、构图和文字，标明不确定信息，再给出可编辑的标题、正文和生成提示词。不要编造商品功效，不生成视频；等我确认设计与费用后再生成图片。";
}
function openAudio(candidate: CandidateView | null = null): void { audioCandidate.value = candidate; audioOpen.value = true; }
function closeAudio(): void { if (audioDirty.value) closeAudioConfirm.value = true; else audioOpen.value = false; }
watch([ownerId, () => route.query.refType, () => route.query.refId, () => route.query.refAssets, () => route.query.draftHint], () => {
  if (String(ownerId.value) !== route.query.refOwner) return;
  const type = route.query.refType; const id = queryItemId(route.query.refId);
  if (id && (type === "ASSET" || type === "CANDIDATE" || type === "SHOT")) referenceObject({ type, id, label: typeof route.query.refLabel === "string" ? route.query.refLabel.slice(0, 120) : "画布引用", previewUrl: null });
  if (typeof route.query.refAssets === "string") {
    const ids = route.query.refAssets.split(",").map(value => queryItemId(value));
    if (ids.length <= 4 && ids.every((assetId): assetId is number => assetId !== null) && new Set(ids).size === ids.length) ids.forEach((assetId, index) => referenceObject({ type: "ASSET", id: assetId, label: `参考图片 ${index + 1}`, previewUrl: null }));
  }
  if (typeof route.query.draftHint === "string" && route.query.draftHint.trim()) text.value = `${text.value ? `${text.value}\n\n` : ""}${route.query.draftHint.slice(0, 8000)}`;
}, { immediate: true });

async function openCreatedProject(id: number, sourcePath: string, ownerId: number | undefined,
  current: () => boolean = () => isCurrentPage(sourcePath, ownerId)): Promise<boolean> {
  await library.refresh().catch(() => undefined);
  if (current()) {
    composerDraft.moveToProject(id);
    await router.replace(`/workbench/${id}`);
    return session.profile?.id === ownerId && router.currentRoute.value.path === `/workbench/${id}`;
  }
  return false;
}

async function saveSelection(type: string, id: number, selected: boolean): Promise<boolean> {
  const sourcePath = route.fullPath;
  const ownerId = session.profile?.id;
  const isNew = projectId.value === null;
  let pid: number | null = null;
  try {
    pid = await ensureProject();
    if (!isCurrentPage(sourcePath, ownerId)) return false;
    const nextSelections = await workbenchApi.select(pid, type, id, selected);
    if (!isCurrentPage(sourcePath, ownerId)) return false;
    pendingContext.include(type, id);
    if (isNew) {
      return await openCreatedProject(pid, sourcePath, ownerId);
    }
    await wb.applySelections(pid, nextSelections);
    if (!isCurrentPage(sourcePath, ownerId)) return false;
    void wb.refreshEstimate();
    return true;
  } catch (error) {
    if (isCurrentPage(sourcePath, ownerId)) {
      toast.error(errorMessage(error));
      if (isNew && pid !== null) await openCreatedProject(pid, sourcePath, ownerId);
    }
    return false;
  }
}

async function toggleSelection(type: string, id: number, selected: boolean): Promise<void> {
  if (selectionBusy.value || sending.value || deletingProject.value || canvasBusy.value || id <= 0) return;
  selectionBusy.value = true;
  try {
    if (await saveSelection(type, id, selected)) toast.success(selected ? "已加入创作资料" : "已移除创作资料");
  } finally { selectionBusy.value = false; }
}

async function dropSource(source: DragSource): Promise<void> {
  if (selectionBusy.value || sending.value || deletingProject.value || canvasBusy.value) return;
  await toggleSelection(source.kind, source.id, true);
  if (pageActive) void nextTick(() => document.querySelector<HTMLTextAreaElement>('textarea[aria-label="对话输入"]')?.focus());
}

function profileDeleted(event: Event): void {
  const id = (event as CustomEvent<{ profileId?: number }>).detail?.profileId;
  if (!Number.isSafeInteger(id) || !selections.value.some(item => item.itemType === "PROFILE" && item.itemId === id)) return;
  void wb.refreshDetail();
  void wb.refreshEstimate();
}
if (typeof window !== "undefined") window.addEventListener("vimix:profile-deleted", profileDeleted);
onBeforeUnmount(() => { if (typeof window !== "undefined") window.removeEventListener("vimix:profile-deleted", profileDeleted); });

function chooseRule(id: number | null): void {
  if (selectionBusy.value || sending.value || deletingProject.value || canvasBusy.value) return;
  if (!project.value) { draftRule.value = id; return; }
  const target = id ?? ruleVersionId.value;
  if (target) void toggleSelection("RULE", target, id !== null);
}

async function changeSetup(next: { mode?: ProjectMode; replaceMode?: ReplaceMode; referenceVideoId?: number | null; creatorId?: number | null }): Promise<boolean> {
  if (selectionBusy.value || sending.value || deletingProject.value || canvasBusy.value) return false;
  const sourcePath = route.fullPath;
  const ownerId = session.profile?.id;
  selectionBusy.value = true;
  try {
  if (!project.value) {
    if (next.mode) draftMode.value = next.mode;
    if (next.replaceMode) draftReplaceMode.value = next.replaceMode;
    if (next.creatorId !== undefined && next.creatorId !== draftCreatorId.value) {
      draftCreatorId.value = next.creatorId;
      draftRule.value = null;
      draftReference.value = null;
      draftReplaceMode.value = "NONE";
    }
    if (next.referenceVideoId !== undefined) draftReference.value = next.referenceVideoId || null;
    if (next.creatorId !== undefined || next.referenceVideoId !== undefined) {
      const query = { ...route.query };
      if (draftCreatorId.value) query.creator = String(draftCreatorId.value);
      else delete query.creator;
      if (draftReference.value) query.reference = String(draftReference.value);
      else delete query.reference;
      await router.replace({ path: route.path, query });
    }
    return true;
  }
  const p = project.value;
  const nextMode = next.mode ?? p.mode;
    await workbenchApi.setup(p.id, { creatorId: next.creatorId !== undefined ? next.creatorId : p.creatorId, mode: nextMode,
      replaceMode: nextMode === "REFERENCE" ? next.replaceMode ?? p.replaceMode : "NONE", title: p.title,
      referenceVideoId: next.referenceVideoId !== undefined ? next.referenceVideoId || null : p.referenceVideoId,
      ruleVersionId: next.creatorId !== undefined && next.creatorId !== p.creatorId ? null : ruleVersionId.value });
    if (!isCurrentPage(sourcePath, ownerId)) return false;
    await wb.refreshDetail();
    void wb.refreshEstimate();
    return isCurrentPage(sourcePath, ownerId);
  } catch (error) {
    if (isCurrentPage(sourcePath, ownerId)) toast.error(errorMessage(error));
    return false;
  } finally { selectionBusy.value = false; }
}

function openReferencePicker(): void {
  if (selectionBusy.value || sending.value || deletingProject.value || canvasBusy.value) return;
  creatorProfileOpen.value = false;
  referencePickerOpen.value = true;
  showMaterialsPanel();
}

function openCreatorProfile(): void {
  if (!creatorId.value || session.profile === null) return;
  if (!creatorProfileOpen.value) creatorProfileReturnFocus = document.activeElement instanceof HTMLElement ? document.activeElement : null;
  creatorProfileOpen.value = true;
  showMaterialsPanel();
}

async function closeCreatorProfile(): Promise<void> {
  const target = creatorProfileReturnFocus;
  const path = route.fullPath;
  const owner = session.profile?.id;
  creatorProfileOpen.value = false;
  creatorProfileReturnFocus = null;
  await nextTick();
  if (isCurrentPage(path, owner) && target?.getClientRects().length) target.focus();
}

function closeReferencePicker(): void {
  if (!selectionBusy.value && !sending.value && !canvasBusy.value) referencePickerOpen.value = false;
}

async function chooseReference(id: number): Promise<void> {
  if (id <= 0) return;
  if (await changeSetup({ referenceVideoId: id })) referencePickerOpen.value = false;
}

function openConfirmation(planId: number, stage?: GenerationStage, shotId: number | null = null): void {
  resumeTaskId.value = null;
  const plan = wb.messages.value.find(message => message.plan?.id === planId)?.plan;
  const isImage = ["IMAGE", "POSTER", "PRODUCT_IMAGE"].includes(plan?.outputKind ?? "") || wb.designs.value.some(design => design.planVersionId === planId);
  confirmStage.value = stage ?? (isImage ? "IMAGES" : "SMART");
  confirmShotId.value = shotId;
  confirmPlanId.value = planId;
}

function resumeGeneration(task: TaskView): void {
  if (!task.canResume || !task.planVersionId || !task.generationStage || task.continuationTaskId || task.recoveryInProgress || resultRecovery.busyIds.value.includes(task.id)) return;
  confirmStage.value = task.generationStage;
  confirmShotId.value = null;
  resumeTaskId.value = task.id;
  confirmPlanId.value = task.planVersionId;
}

function viewTask(taskId: number): void {
  void wb.refreshMessages();
  ui.setCanvasOpen(false);
  focusedTaskId.value = taskId;
  focusRequestKey.value++;
}

function continueVideo(task: TaskView): void {
  if (!task.planVersionId) return;
  const shotIds = [...new Set(task.candidates.filter(c => c.kind === "IMAGE" && c.shotId !== null).map(c => c.shotId!))];
  openConfirmation(task.planVersionId, "VIDEOS", task.taskType === "REDO_SHOT" && shotIds.length === 1 ? shotIds[0]! : null);
}

async function generated(): Promise<void> {
  confirmPlanId.value = null;
  resumeTaskId.value = null;
  await Promise.all([wb.refreshDetail(), wb.refreshMessages()]);
}

function openCandidate(candidate: CandidateView, mode: "modify" | "optimize"): void {
  if (candidateActions.busyIds.value.includes(candidate.id)) return;
  editMode.value = mode;
  editCandidate.value = candidate;
}

async function candidateSubmitted(): Promise<void> {
  await wb.refreshMessages();
  void wb.refreshEstimate();
}

async function cancelTask(task: { id: number }): Promise<void> {
  await workbenchApi.cancelTask(task.id);
  await wb.refreshMessages();
}

async function discardRest(task: TaskView): Promise<void> {
  await candidateActions.run("discard", task.candidates.filter(c => c.status === "AVAILABLE" && !c.selectedForCompose && !c.selectedForVideo));
}

async function compose(): Promise<void> {
  if (!projectId.value) return;
  try {
    await workbenchApi.compose(projectId.value, newKey());
    await wb.refreshMessages();
  } catch (error) {
    toast.error(errorMessage(error));
  }
}

async function uploadAsset(file: File): Promise<void> {
  if (selectionBusy.value || sending.value || deletingProject.value || canvasBusy.value) return;
  const type = file.type.startsWith("image/") ? "IMAGE" : file.type.startsWith("video/") ? "VIDEO" : file.type.startsWith("audio/") ? "AUDIO" : null;
  if (!type) { toast.error("仅支持 JPEG／PNG／WebP、MP4／MOV、MP3／WAV／M4A"); return; }
  const sourcePath = route.fullPath;
  const ownerId = session.profile?.id;
  selectionBusy.value = true;
  try {
    const detail = await assetApi.upload(type, file);
    if (!isCurrentPage(sourcePath, ownerId)) return;
    if (await saveSelection("ASSET", detail.asset.id, true)) toast.success(`已上传并加入：${detail.asset.name}`);
  } catch (error) {
    if (isCurrentPage(sourcePath, ownerId)) toast.error(errorMessage(error));
  } finally { selectionBusy.value = false; }
}

async function removeProject(): Promise<void> {
  const id = projectId.value;
  const owner = session.profile?.id;
  if (!id || owner === undefined || deletingProject.value || sending.value || selectionBusy.value || modelSaving.value || canvasBusy.value) return;
  removeProjectConfirm.value = false;
  const currentVersion = ++deleteVersion;
  const sourcePath = route.fullPath;
  const token = getToken();
  const current = () => currentVersion === deleteVersion && isCurrentPage(sourcePath, owner) && token === getToken();
  deletingProject.value = true;
  let deleted = false;
  try {
    await workbenchApi.remove(id);
    deleted = true;
    if (!current()) return;
    let sidebarFailed = false;
    try { await library.refresh(); } catch { sidebarFailed = true; }
    if (!current()) return;
    await router.replace("/workbench/new");
    if (pageActive && session.profile?.id === owner && token === getToken() && route.path === "/workbench/new") {
      if (sidebarFailed) toast.error("聊天已删除，侧栏刷新失败，请重新进入工作台查看");
      else toast.success("聊天已删除");
    } else if (current()) toast.error("聊天已删除，请返回工作台继续操作");
  } catch (cause) {
    if (current()) toast.error(deleted ? "聊天已删除，页面切换失败，请返回工作台" : errorMessage(cause));
  } finally {
    if (currentVersion === deleteVersion) deletingProject.value = false;
  }
}

async function saveScript(): Promise<void> {
  const plan = wb.detail.value?.latestPlan;
  if (!plan) return;
  try {
    await workbenchApi.saveScript(plan.id);
    toast.success("最终文案已保存到作品库");
    await wb.refreshMessages();
  } catch (error) {
    toast.error(errorMessage(error));
  }
}

const placeholder = computed(() => wb.messages.value.length ? "继续对话，或告诉我接下来怎么调整…"
  : mode.value === "REFERENCE" ? "说明想保留和修改的内容，例如：保留原片节奏，把商品换成我的洗面奶" : "描述你的视频想法，例如：测评这款洗面奶的清洁力…");
const assetNames = computed(() => wb.selectedAssets.value.map((a) => a.name));
</script>

<template>
  <div class="wb" :class="{ 'canvas-open': canvasVisible, 'canvas-center': canvasVisible && ui.canvasPlacement === 'center' }">
      <ChatHeader class="workbench-header" :crumbs="crumbs" :plan="wb.detail.value?.latestPlan ?? null" :mode="mode" :panel-open="ui.sidePanelOpen && !canvasVisible" :has-project="Boolean(project)"
                  :deleting="deletingProject" :delete-disabled="sending || selectionBusy || modelSaving || canvasBusy"
                  :busy="selectionBusy || sending || deletingProject || canvasBusy" :canvas-busy="canvasBusy" :canvas-open="canvasVisible" :canvas-placement="ui.canvasPlacement"
                  @open-canvas="toggleCanvas" @canvas-placement="chooseCanvasPlacement"
                  @mode="(m) => changeSetup({ mode: m })" @toggle-panel="toggleMaterialsPanel" @repeat="repeatOpen = true" @remove="removeProjectConfirm = true" @audio="openAudio()" @image-design="startImageDesign"
                  @save-script="saveScript" @open-plan="projectId && router.push(`/workbench/${projectId}/plan`)" />
    <section class="center conversation-pane" aria-label="聊天区域">
      <MessageList :messages="wb.messages.value" :designs="wb.designs.value" :user-name="session.profile?.nickname ?? '我'" :user-avatar="session.profile?.avatarUrl ?? null"
                   :recovery-busy-ids="resultRecovery.busyIds.value" :recovery-feedback="resultRecovery.feedback.value" @recover-results="resultRecovery.recover"
                   :latest-plan-id="wb.detail.value?.latestPlan?.id ?? null" :focus-message-id="focusMessageId" :focus-request-key="focusRequestKey" :candidate-busy-ids="candidateActions.busyIds.value" :bottom-clearance="contextHeight"
                   @open-plan="(id) => router.push({ path: `/workbench/${projectId}/plan`, query: { plan: String(id) } })"
                   @confirm-plan="id => openConfirmation(id)" @cancel-task="cancelTask"
                   @save="c => candidateActions.run('save', [c])" @discard="c => candidateActions.run('discard', [c])" @select="(c, v) => candidateActions.run('select', [c], v)"
                   @restore="c => candidateActions.run('restore', [c])" @restore-all="cs => candidateActions.run('restore', cs)"
                   @modify="c => openCandidate(c, 'modify')" @optimize="c => openCandidate(c, 'optimize')" @choose-image="c => candidateActions.run('chooseImage', [c])"
                   @continue-video="continueVideo" @resume-generation="resumeGeneration" @view-task="viewTask"
                   @reference="referenceCandidate" @add-audio="openAudio" @reference-text="referenceText"
                   @edit-design="editDesign = $event" @reference-design="referenceDesign"
                   @discard-rest="discardRest" @compose="compose" @adjust="text = text || '这一版需要调整：'" @open-work="(id) => router.push(`/works/${id}`)">
        <template v-if="mode === 'REFERENCE' && project" #top>
          <ReferenceBrief :key="`${ownerId}:${referenceAnalysisRevision}`" :reference-video-id="referenceVideoId" :replace-mode="project.replaceMode" :busy="selectionBusy || sending || deletingProject || canvasBusy" @replace="(r) => changeSetup({ replaceMode: r })"
                          @change-reference="openReferencePicker" />
        </template>
        <template #empty>
          <ContentTransition :view-key="creatorId ?? 'none'" preserve fill>
            <NewCreationHero :creators="library.creators" :creator-id="creatorId" :rule-version-id="ruleVersionId" :mode="mode" :disabled="selectionBusy || sending || deletingProject || canvasBusy"
                           @creator="(id) => changeSetup({ creatorId: id })" @rule="chooseRule" @view-creator="openCreatorProfile" @image-design="startImageDesign"
                           @suggest="text = '请根据这个博主的风格推荐 3 个适合我的选题方向，每个说明亮点。'">
            <template v-if="!project" #reference-options>
              <ReplaceModeBar :value="draftReplaceMode" compact @change="(r) => changeSetup({ replaceMode: r })" />
            </template>
          </NewCreationHero>
          </ContentTransition>
        </template>
      </MessageList>
      <div class="bottom">
        <ChatComposer v-model="text" :placeholder="placeholder" :sending="sending || modelSaving" :assets="pendingAssets"
                      :sources="pendingSources" :references="references" :audio-intent="audioIntent" :selection-busy="selectionBusy || deletingProject || canvasBusy"
                      :max-text-points="maxTextPoints"
                      :models="wb.textPref.value?.options ?? []" :model-id="modelId" :effort="effort"
                      :estimate="wb.estimate.value" @send="send" @drop-source="dropSource" @remove-asset="(a) => toggleSelection('ASSET', a.id, false)"
                      @remove-source="source => source.itemType === 'RULE' && !project ? chooseRule(null) : toggleSelection(source.itemType, source.itemId, false)"
                      @pick-assets="showMaterialsPanel" @upload="uploadAsset"
                      @reference-asset="referenceAsset" @remove-reference="references.splice($event, 1)" @image-design="startImageDesign"
                      @audio-intent-change="audioIntent = $event"
                      @model-change="selectModel" @context-height="contextHeight = $event" />
      </div>
    </section>
    <section v-if="canvasMounted && projectId !== null" v-show="canvasVisible" class="canvas-pane" aria-label="元素画布区域">
      <ProjectElementCanvas :project-id="projectId" embedded :refresh-key="canvasRefreshKey" @view-task="viewTask" @generated="canvasGenerated" @reference="referenceObject" @candidate="referenceCandidate" @copy="referenceText" @modify="c => openCandidate(c, 'modify')" @audio="openAudio()" @add-audio="openAudio" @generate-design="id => openConfirmation(id, 'IMAGES')" @reanalyze="reanalyzeDesign" @reference-design="referenceDesign" />
    </section>
    <SidePanel v-if="ui.sidePanelOpen" v-show="!canvasVisible" class="materials-pane" :key="ownerId ?? 'anonymous'" :creator="creator" :mode="mode" :selections="selections" :reference-video-id="referenceVideoId"
               :rule-version-id="ruleVersionId" :selection-busy="selectionBusy || sending || deletingProject || canvasBusy" :picking-reference="referencePickerOpen" :creator-profile-open="creatorProfileOpen"
               :model-id="modelId" :model-supports-images="Boolean(currentTextModel?.acceptsImages && currentTextModel.priceReady)"
               @toggle="toggleSelection" @pick-reference="chooseReference" @change-reference="openReferencePicker" @cancel-reference="closeReferencePicker" @reference-analyzed="referenceAnalysisRevision++"
               @view-creator="openCreatorProfile" @close-creator-profile="closeCreatorProfile" />
    <ConfirmGenerateDialog :open="confirmPlanId !== null" :plan-id="confirmPlanId" :shot-id="confirmShotId" :stage="confirmStage" :resume-task-id="resumeTaskId" @close="confirmPlanId = null" @confirmed="generated" />
    <CandidateEditDialog :open="editCandidate !== null" :candidate="editCandidate" :mode="editMode" :project-id="projectId" :owner-id="ownerId"
                         :text-model="currentTextModel" :effort="effort" @close="editCandidate = null" @submitted="candidateSubmitted" />
    <RepeatConfigDialog :open="repeatOpen" :project="project" :creator="creator" :rule-name="null" :asset-names="assetNames"
                        @close="repeatOpen = false" />
    <ImageDesignDialog :design="editDesign" @close="editDesign = null" @saved="canvasGenerated" @reanalyze="reanalyzeDesign" />
    <ModalDialog :open="audioOpen" title="声音与口播" :width="760" @close="closeAudio"><ProjectAudioPanel v-if="projectId" :project-id="projectId" :candidates="projectCandidates" :initial-candidate="audioCandidate" :initial-text="text" @submitted="candidateSubmitted" @dirty="audioDirty = $event" @saved="canvasGenerated" /></ModalDialog>
    <ModalDialog :open="closeAudioConfirm" title="关闭声音编排" @close="closeAudioConfirm = false"><p>声音编排还有未保存的调整，是否放弃这些调整？</p><template #footer><button type="button" class="btn" @click="closeAudioConfirm = false">继续编辑</button><button type="button" class="btn danger" @click="closeAudioConfirm = false; audioOpen = false; audioDirty = false">放弃并关闭</button></template></ModalDialog>
    <ModalDialog :open="removeProjectConfirm" title="删除本会话" @close="removeProjectConfirm = false"><p>确认删除本会话、聊天记录和创作方案？已保存作品、任务和账单保留。</p><template #footer><button type="button" class="btn" @click="removeProjectConfirm = false">取消</button><button type="button" class="btn danger" :disabled="deletingProject" @click="removeProject">确认删除</button></template></ModalDialog>
  </div>
</template>

<style scoped>
.wb { display: grid; grid-template-columns: minmax(0, 1fr) auto; grid-template-rows: auto minmax(0, 1fr); height: 100%; min-height: 0; overflow: hidden; reading-flow: grid-rows; }
.workbench-header { grid-row: 1; grid-column: 1; min-width: 0; }
.center { --conversation-width: 1016px; --conversation-gutter: 28px; grid-row: 2; grid-column: 1; min-width: 0; min-height: 0; display: flex; flex-direction: column; container: conversation / inline-size; }
.materials-pane { grid-row: 1 / -1; grid-column: 2; }
.canvas-pane { grid-row: 2; grid-column: 2; min-width: 0; min-height: 0; overflow: hidden; border-inline-start: 1px solid var(--border); }
.wb.canvas-open { grid-template-columns: minmax(360px, 1.35fr) minmax(360px, 1fr); }
.canvas-open .workbench-header { grid-column: 1 / -1; }
.canvas-open .center { --conversation-gutter: 16px; }
.wb.canvas-center { grid-template-columns: minmax(360px, 1.5fr) minmax(360px, 1fr); }
.canvas-center .center { grid-column: 2; }
.canvas-center .canvas-pane { grid-column: 1; border-inline-start: 0; border-inline-end: 1px solid var(--border); }
.bottom { width: 100%; max-width: var(--conversation-width); margin-inline: auto; padding: 0 var(--conversation-gutter) 24px; display: flex; flex-direction: column; gap: 10px; }
</style>
