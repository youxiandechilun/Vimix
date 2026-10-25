<script setup lang="ts">
import ContentTransition from "@/components/common/ContentTransition.vue";
import { computed, onBeforeUnmount, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import ChatHeader from "@/components/workbench/ChatHeader.vue";
import ChatComposer from "@/components/workbench/ChatComposer.vue";
import MessageList from "@/components/workbench/MessageList.vue";
import NewCreationHero from "@/components/workbench/NewCreationHero.vue";
import SidePanel from "@/components/workbench/SidePanel.vue";
import ConfirmGenerateDialog from "@/components/workbench/ConfirmGenerateDialog.vue";
import RepeatConfigDialog from "@/components/workbench/RepeatConfigDialog.vue";
import ReferenceBrief from "@/components/workbench/ReferenceBrief.vue";
import ReplaceModeBar from "@/components/workbench/ReplaceModeBar.vue";
import { assetApi, workbenchApi } from "@/api/modules";
import { errorMessage, newKey } from "@/api/http";
import { useReturnRefresh } from "@/composables/useReturnRefresh";
import { useWorkbench } from "@/composables/useWorkbench";
import { useWorkbenchDraft } from "@/composables/use-workbench-draft";
import { useShortfall } from "@/composables/useShortfall";
import { useLibrary } from "@/stores/library";
import { useSession } from "@/stores/session";
import { useToast } from "@/stores/toast";
import { useUi } from "@/stores/ui";
import type { CandidateView, ProjectMode, Quote, ReplaceMode, TaskView } from "@/types/content";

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
const maxTextPoints = 20;
const draftMode = ref<ProjectMode>("SAME_STYLE");
const draftReplaceMode = ref<ReplaceMode>("NONE");
const draftCreatorId = ref<number | null>(null);
const draftRule = ref<number | null>(null);
const draftReference = ref<number | null>(null);
const modelId = ref<number | null>(null);
const effort = ref<string | null>(null);
const confirmPlanId = ref<number | null>(null);
const repeatOpen = ref(false);
let pageActive = true;
onBeforeUnmount(() => { pageActive = false; });

function isCurrentPage(path: string, ownerId: number | undefined): boolean {
  return pageActive && route.fullPath === path && session.profile?.id === ownerId;
}

const mode = computed<ProjectMode>(() => project.value?.mode ?? draftMode.value);
const creatorId = computed(() => (project.value ? project.value.creatorId : draftCreatorId.value));
const creator = computed(() => library.creator(creatorId.value) ?? null);
const selections = computed(() => wb.detail.value?.selections ?? []);
const ruleVersionId = computed(() => selections.value.find((s) => s.itemType === "RULE")?.itemId ?? project.value?.ruleVersionId ?? draftRule.value);
const referenceVideoId = computed(() => project.value ? project.value.referenceVideoId : draftReference.value);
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
  const created = await workbenchApi.create({ creatorId: draftCreatorId.value, mode: draftMode.value,
    replaceMode: draftMode.value === "REFERENCE" ? draftReplaceMode.value : "NONE",
    title: title ? title.slice(0, 24) : undefined, referenceVideoId: draftReference.value, ruleVersionId: draftRule.value });
  if (session.profile?.id !== ownerId) throw new Error("账号已切换，请重新操作");
  if (draftRule.value) await workbenchApi.select(created.project.id, "RULE", draftRule.value, true);
  return created.project.id;
}

async function send(): Promise<void> {
  const content = text.value.trim();
  if (!content || sending.value || modelSaving.value) return;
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

async function toggleSelection(type: string, id: number, selected: boolean): Promise<void> {
  const sourcePath = route.fullPath;
  const ownerId = session.profile?.id;
  const isNew = projectId.value === null;
  try {
    const pid = await ensureProject();
    if (session.profile?.id !== ownerId) return;
    if (type === "RULE" && selected) {
      for (const s of selections.value.filter((x) => x.itemType === "RULE")) await workbenchApi.select(pid, "RULE", s.itemId, false);
    }
    await workbenchApi.select(pid, type, id, selected);
    if (isNew) {
      await library.refresh();
      if (isCurrentPage(sourcePath, ownerId)) {
        composerDraft.moveToProject(pid);
        void router.replace(`/workbench/${pid}`);
      }
      return;
    }
    if (!isCurrentPage(sourcePath, ownerId)) return;
    await wb.refreshDetail();
    void wb.refreshEstimate();
  } catch (error) {
    toast.error(errorMessage(error));
  }
}

async function changeSetup(next: { mode?: ProjectMode; replaceMode?: ReplaceMode; referenceVideoId?: number | null; creatorId?: number | null }): Promise<void> {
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
    return;
  }
  const p = project.value;
  const nextMode = next.mode ?? p.mode;
  try {
    await workbenchApi.setup(p.id, { creatorId: next.creatorId !== undefined ? next.creatorId : p.creatorId, mode: nextMode,
      replaceMode: nextMode === "REFERENCE" ? next.replaceMode ?? p.replaceMode : "NONE", title: p.title,
      referenceVideoId: next.referenceVideoId !== undefined ? next.referenceVideoId || null : p.referenceVideoId, ruleVersionId: p.ruleVersionId });
    await wb.refreshDetail();
  } catch (error) {
    toast.error(errorMessage(error));
  }
}

async function confirmGenerate(quote: Quote): Promise<void> {
  const planId = confirmPlanId.value;
  confirmPlanId.value = null;
  if (!planId) return;
  try {
    await workbenchApi.confirm(planId, newKey(), quote.totalMicro);
    await wb.refreshDetail();
    await wb.refreshMessages();
  } catch (error) {
    if (!handleShortfall(error, route.fullPath, () => { confirmPlanId.value = planId; })) toast.error(errorMessage(error));
  }
}

async function candidateAction(action: "save" | "discard" | "select", c: CandidateView, selected = false): Promise<void> {
  try {
    if (action === "save") {
      await workbenchApi.saveCandidate(c.id);
      toast.success("已保存到作品库");
    } else if (action === "discard") await workbenchApi.discard(c.id);
    else await workbenchApi.selectCandidate(c.id, selected);
    await wb.refreshMessages();
  } catch (error) {
    toast.error(errorMessage(error));
  }
}

async function cancelTask(task: { id: number }): Promise<void> {
  await workbenchApi.cancelTask(task.id);
  await wb.refreshMessages();
}

async function discardRest(task: TaskView): Promise<void> {
  for (const c of task.candidates.filter((x) => x.status === "AVAILABLE" && !x.selectedForCompose)) await workbenchApi.discard(c.id).catch(() => undefined);
  await wb.refreshMessages();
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
  const type = file.type.startsWith("image/") ? "IMAGE" : file.type.startsWith("video/") ? "VIDEO" : file.type.startsWith("audio/") ? "AUDIO" : null;
  if (!type) { toast.error("仅支持 JPEG／PNG／WebP、MP4／MOV、MP3／WAV／M4A"); return; }
  try {
    const detail = await assetApi.upload(type, file);
    await toggleSelection("ASSET", detail.asset.id, true);
    toast.success(`已上传并加入：${detail.asset.name}`);
  } catch (error) {
    toast.error(errorMessage(error));
  }
}

async function removeProject(): Promise<void> {
  if (!projectId.value || !window.confirm("删除本会话及其方案与临时候选？已保存到作品库的作品不受影响。")) return;
  await workbenchApi.remove(projectId.value);
  await library.refresh();
  void router.replace("/workbench/new");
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
  <div class="wb">
    <section class="center">
      <ChatHeader :crumbs="crumbs" :plan="wb.detail.value?.latestPlan ?? null" :mode="mode" :panel-open="ui.sidePanelOpen" :has-project="Boolean(project)"
                  @mode="(m) => changeSetup({ mode: m })" @toggle-panel="ui.toggleSidePanel()" @repeat="repeatOpen = true" @remove="removeProject"
                  @save-script="saveScript" @open-plan="projectId && router.push(`/workbench/${projectId}/plan`)" />
      <MessageList :messages="wb.messages.value" :user-name="session.profile?.nickname ?? '我'" :user-avatar="session.profile?.avatarUrl ?? null"
                   :latest-plan-id="wb.detail.value?.latestPlan?.id ?? null" :focus-message-id="focusMessageId"
                   @open-plan="(id) => router.push({ path: `/workbench/${projectId}/plan`, query: { plan: String(id) } })"
                   @confirm-plan="(id) => (confirmPlanId = id)" @cancel-task="cancelTask"
                   @save="(c) => candidateAction('save', c)" @discard="(c) => candidateAction('discard', c)" @select="(c, v) => candidateAction('select', c, v)"
                   @discard-rest="discardRest" @compose="compose" @adjust="text = text || '这一版需要调整：'" @open-work="(id) => router.push(`/works/${id}`)">
        <template v-if="mode === 'REFERENCE' && project" #top>
          <ReferenceBrief :reference-video-id="referenceVideoId" :replace-mode="project.replaceMode" @replace="(r) => changeSetup({ replaceMode: r })"
                          @change-reference="!ui.sidePanelOpen && ui.toggleSidePanel()" />
        </template>
        <template #empty>
          <ContentTransition :view-key="creatorId ?? 'none'" preserve fill>
            <NewCreationHero :creators="library.creators" :creator-id="creatorId" :rule-version-id="ruleVersionId" :mode="mode"
                           @creator="(id) => changeSetup({ creatorId: id })" @rule="(id) => (project ? toggleSelection('RULE', id ?? 0, Boolean(id)) : (draftRule = id))"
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
                      :max-text-points="maxTextPoints"
                      :models="wb.textPref.value?.options ?? []" :model-id="modelId" :effort="effort"
                      :estimate="wb.estimate.value" @send="send" @remove-asset="(a) => toggleSelection('ASSET', a.id, false)"
                      @pick-assets="!ui.sidePanelOpen && ui.toggleSidePanel()" @upload="uploadAsset"
                      @model-change="selectModel" />
      </div>
    </section>
    <SidePanel v-if="ui.sidePanelOpen" :creator="creator" :mode="mode" :selections="selections" :reference-video-id="referenceVideoId"
               :rule-version-id="ruleVersionId" @toggle="toggleSelection" @pick-reference="(id) => changeSetup({ referenceVideoId: id })" />
    <ConfirmGenerateDialog :open="confirmPlanId !== null" :plan-id="confirmPlanId" @close="confirmPlanId = null" @confirm="confirmGenerate" />
    <RepeatConfigDialog :open="repeatOpen" :project="project" :creator="creator" :rule-name="null" :asset-names="assetNames"
                        @close="repeatOpen = false" @saved="wb.refreshDetail()" />
  </div>
</template>

<style scoped>
.wb { display: flex; height: 100%; }
.center { --conversation-width: 1016px; --conversation-gutter: 28px; flex: 1; min-width: 0; display: flex; flex-direction: column; }
.bottom { width: 100%; max-width: var(--conversation-width); margin-inline: auto; padding: 0 var(--conversation-gutter) 24px; display: flex; flex-direction: column; gap: 10px; }
</style>
