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
import { assetApi, workbenchApi } from "@/api/modules";
import { errorMessage, getToken, newKey } from "@/api/http";
import { useReturnRefresh } from "@/composables/useReturnRefresh";
import { useWorkbench } from "@/composables/useWorkbench";
import { useWorkbenchContext } from "@/composables/use-workbench-context";
import { useWorkbenchDraft } from "@/composables/use-workbench-draft";
import { useWorkbenchCanvasEntry } from "@/composables/use-workbench-canvas-entry";
import { useCandidateActions } from "@/composables/use-candidate-actions";
import { useShortfall } from "@/composables/useShortfall";
import { useLibrary } from "@/stores/library";
import { useSession } from "@/stores/session";
import { useToast } from "@/stores/toast";
import { useUi, type CanvasPlacement } from "@/stores/ui";
import type { CandidateView, GenerationStage, ProjectMode, ReplaceMode, TaskView } from "@/types/content";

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
useReturnRefresh(wb.load);

const project = computed(() => wb.detail.value?.project ?? null);
const composerDraft = useWorkbenchDraft({
  userId: computed(() => session.profile?.id ?? null),
  projectId,
  project,
  saveProjectDraft: async (id, value) => { await workbenchApi.draft(id, value); },
});
const text = composerDraft.text;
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
const candidateActions = useCandidateActions(candidateScope, wb.refreshMessages,
  (message, failed) => failed ? toast.error(message) : toast.success(message));
const currentTextModel = computed(() => wb.textPref.value?.options.find(m => m.id === modelId.value) ?? null);
watch(candidateScope, () => { editCandidate.value = null; confirmPlanId.value = null; }, { flush: "sync" });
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
const canvasRefreshKey = computed(() => `${mode.value}:${referenceVideoId.value}:${wb.detail.value?.latestPlan?.id ?? ''}:${referenceAnalysisRevision.value}`);
const { sources: selectedSources } = useWorkbenchContext({ selections, ruleVersionId, creatorId, ownerId, projectId });
const crumbs = computed(() => [creator.value?.nickname ?? "未选博主", project.value?.title ?? "新建创作"]);
const focusMessageId = computed(() => {
  if (route.query.message) return Number(route.query.message);
  const taskId = Number(route.query.task ?? 0);
  return taskId ? wb.messages.value.find((m) => m.task?.id === taskId)?.id ?? null : null;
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
  const content = text.value.trim();
  if (!content || sending.value || modelSaving.value || selectionBusy.value || deletingProject.value || canvasBusy.value) return;
  if (!wb.textPref.value?.options.some(model => model.id === modelId.value && model.priceReady)) {
    toast.error("请选择一个可用的文本模型");
    return;
  }
  const submittedDraft = composerDraft.capture();
  const sourcePath = route.fullPath;
  const ownerId = session.profile?.id;
  sending.value = true;
  const isNew = !projectId.value;
  try {
    const id = await ensureProject(content);
    if (session.profile?.id !== ownerId) return;
    await workbenchApi.send(id, { text: content, clientMessageId: newKey(), textModelId: modelId.value,
      reasoningEffort: effort.value, maxPoints: maxTextPoints });
    composerDraft.complete(submittedDraft);
    if (!isCurrentPage(sourcePath, ownerId)) return;
    if (isNew) {
      await library.refresh();
      if (isCurrentPage(sourcePath, ownerId)) {
        composerDraft.moveToProject(id);
        void router.replace(`/workbench/${id}`);
      }
    } else if (projectId.value === id) {
      await wb.refreshMessages();
      void wb.refreshEstimate();
    }
  } catch (error) {
    if (!handleShortfall(error, route.fullPath, () => void send())) toast.error(errorMessage(error));
  } finally {
    sending.value = false;
  }
}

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

function openConfirmation(planId: number, stage: GenerationStage = "IMAGES", shotId: number | null = null): void {
  confirmStage.value = stage;
  confirmShotId.value = shotId;
  confirmPlanId.value = planId;
}

function continueVideo(task: TaskView): void {
  if (!task.planVersionId) return;
  const shotIds = [...new Set(task.candidates.filter(c => c.kind === "IMAGE" && c.shotId !== null).map(c => c.shotId!))];
  openConfirmation(task.planVersionId, "VIDEOS", task.taskType === "REDO_SHOT" && shotIds.length === 1 ? shotIds[0]! : null);
}

async function generated(): Promise<void> {
  confirmPlanId.value = null;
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
  if (!window.confirm("永久删除本会话、聊天记录和创作方案？此操作无法撤销，请先保存需要保留的生成结果。已保存作品、任务和账单保留。")) return;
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
                  @mode="(m) => changeSetup({ mode: m })" @toggle-panel="toggleMaterialsPanel" @repeat="repeatOpen = true" @remove="removeProject"
                  @save-script="saveScript" @open-plan="projectId && router.push(`/workbench/${projectId}/plan`)" />
    <section class="center conversation-pane" aria-label="聊天区域">
      <MessageList :messages="wb.messages.value" :user-name="session.profile?.nickname ?? '我'" :user-avatar="session.profile?.avatarUrl ?? null"
                   :latest-plan-id="wb.detail.value?.latestPlan?.id ?? null" :focus-message-id="focusMessageId" :candidate-busy-ids="candidateActions.busyIds.value" :bottom-clearance="contextHeight"
                   @open-plan="(id) => router.push({ path: `/workbench/${projectId}/plan`, query: { plan: String(id) } })"
                   @confirm-plan="id => openConfirmation(id)" @cancel-task="cancelTask"
                   @save="c => candidateActions.run('save', [c])" @discard="c => candidateActions.run('discard', [c])" @select="(c, v) => candidateActions.run('select', [c], v)"
                   @restore="c => candidateActions.run('restore', [c])" @restore-all="cs => candidateActions.run('restore', cs)"
                   @modify="c => openCandidate(c, 'modify')" @optimize="c => openCandidate(c, 'optimize')" @choose-image="c => candidateActions.run('chooseImage', [c])"
                   @continue-video="continueVideo"
                   @discard-rest="discardRest" @compose="compose" @adjust="text = text || '这一版需要调整：'" @open-work="(id) => router.push(`/works/${id}`)">
        <template v-if="mode === 'REFERENCE' && project" #top>
          <ReferenceBrief :key="`${ownerId}:${referenceAnalysisRevision}`" :reference-video-id="referenceVideoId" :replace-mode="project.replaceMode" :busy="selectionBusy || sending || deletingProject || canvasBusy" @replace="(r) => changeSetup({ replaceMode: r })"
                          @change-reference="openReferencePicker" />
        </template>
        <template #empty>
          <ContentTransition :view-key="creatorId ?? 'none'" preserve fill>
            <NewCreationHero :creators="library.creators" :creator-id="creatorId" :rule-version-id="ruleVersionId" :mode="mode" :disabled="selectionBusy || sending || deletingProject || canvasBusy"
                           @creator="(id) => changeSetup({ creatorId: id })" @rule="chooseRule" @view-creator="openCreatorProfile"
                           @suggest="text = '请根据这个博主的风格推荐 3 个适合我的选题方向，每个说明亮点。'">
            <template v-if="!project" #reference-options>
              <ReplaceModeBar :value="draftReplaceMode" compact @change="(r) => changeSetup({ replaceMode: r })" />
            </template>
          </NewCreationHero>
          </ContentTransition>
        </template>
      </MessageList>
      <div class="bottom">
        <ChatComposer v-model="text" :placeholder="placeholder" :sending="sending || modelSaving" :assets="wb.selectedAssets.value"
                      :sources="selectedSources" :selection-busy="selectionBusy || deletingProject || canvasBusy"
                      :max-text-points="maxTextPoints"
                      :models="wb.textPref.value?.options ?? []" :model-id="modelId" :effort="effort"
                      :estimate="wb.estimate.value" @send="send" @remove-asset="(a) => toggleSelection('ASSET', a.id, false)"
                      @remove-source="source => source.itemType === 'RULE' && !project ? chooseRule(null) : toggleSelection(source.itemType, source.itemId, false)"
                      @pick-assets="showMaterialsPanel" @upload="uploadAsset"
                      @model-change="selectModel" @context-height="contextHeight = $event" />
      </div>
    </section>
    <section v-if="canvasMounted && projectId !== null" v-show="canvasVisible" class="canvas-pane" aria-label="元素画布区域">
      <ProjectElementCanvas :project-id="projectId" embedded :refresh-key="canvasRefreshKey" @generated="canvasGenerated" />
    </section>
    <SidePanel v-if="ui.sidePanelOpen" v-show="!canvasVisible" class="materials-pane" :key="ownerId ?? 'anonymous'" :creator="creator" :mode="mode" :selections="selections" :reference-video-id="referenceVideoId"
               :rule-version-id="ruleVersionId" :selection-busy="selectionBusy || sending || deletingProject || canvasBusy" :picking-reference="referencePickerOpen" :creator-profile-open="creatorProfileOpen"
               :model-id="modelId" :model-supports-images="Boolean(currentTextModel?.acceptsImages && currentTextModel.priceReady)"
               @toggle="toggleSelection" @pick-reference="chooseReference" @change-reference="openReferencePicker" @cancel-reference="closeReferencePicker" @reference-analyzed="referenceAnalysisRevision++"
               @view-creator="openCreatorProfile" @close-creator-profile="closeCreatorProfile" />
    <ConfirmGenerateDialog :open="confirmPlanId !== null" :plan-id="confirmPlanId" :shot-id="confirmShotId" :stage="confirmStage" @close="confirmPlanId = null" @confirmed="generated" />
    <CandidateEditDialog :open="editCandidate !== null" :candidate="editCandidate" :mode="editMode" :project-id="projectId" :owner-id="ownerId"
                         :text-model="currentTextModel" :effort="effort" @close="editCandidate = null" @submitted="candidateSubmitted" />
    <RepeatConfigDialog :open="repeatOpen" :project="project" :creator="creator" :rule-name="null" :asset-names="assetNames"
                        @close="repeatOpen = false" />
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
