<script setup lang="ts">
import { computed, ref, useId, watch } from "vue";
import { RouterLink } from "vue-router";
import { VueFlow, type Node } from "@vue-flow/core";
import { Background } from "@vue-flow/background";
import { Controls } from "@vue-flow/controls";
import "@vue-flow/core/dist/style.css";
import "@vue-flow/core/dist/theme-default.css";
import "@vue-flow/controls/dist/style.css";
import VIcon from "@/components/common/VIcon.vue";
import ElementNode from "@/components/canvas/ElementNode.vue";
import ShotNode from "@/components/canvas/ShotNode.vue";
import CreativeResourceNode from "@/components/canvas/CreativeResourceNode.vue";
import CanvasMaterialNode from "@/components/canvas/CanvasMaterialNode.vue";
import CanvasElementEditor from "@/components/canvas/CanvasElementEditor.vue";
import CandidateImagePreview from "@/components/workbench/CandidateImagePreview.vue";
import ImageDesignDialog from "@/components/creation/ImageDesignDialog.vue";
import CreativeHistoryDialog from "@/components/creation/CreativeHistoryDialog.vue";
import ModalDialog from "@/components/common/ModalDialog.vue";
import PlanTimeline from "@/components/workbench/PlanTimeline.vue";
import { useCandidateActions } from "@/composables/use-candidate-actions";
import { useToast } from "@/stores/toast";
import { DRAG_MIME, LANES, TYPE_META, type DragSource } from "@/components/canvas/elementTypes";
import { elementAssets, elementState, materialSource, currentShotNos } from "@/components/canvas/canvas-elements";
import { useProjectElementCanvas } from "@/composables/use-project-element-canvas";
import { useElementCanvasGraph } from "@/composables/use-element-canvas-graph";
import { useSession } from "@/stores/session";
import type { CandidateView, CanvasElementAsset, CanvasElementDraft, CanvasElementView, CanvasSelectedMaterial, TaskView } from "@/types/content";
import type { ComposerReference, ImageDesign, ImageDesignReanalysis } from "@/types/creative";
import { planTime, planTimeline, videoAspectLabel } from "@/utils/plan-timeline";

const props = withDefaults(defineProps<{ projectId: number; embedded?: boolean; refreshKey?: string | number }>(), { embedded: false });
const emit = defineEmits<{ generated: []; back: []; viewTask: [taskId: number]; repairPlan: [task: TaskView]; reference: [reference: ComposerReference]; candidate: [candidate: CandidateView]; modify: [candidate: CandidateView]; copy: [value: { content: string }]; audio: []; addAudio: [candidate: CandidateView]; generateDesign: [planId: number]; reanalyze: [request: ImageDesignReanalysis]; referenceDesign: [design: ImageDesign] }>();
const session = useSession();
const state = useProjectElementCanvas({ projectId: computed(() => props.projectId), ownerId: computed(() => session.profile?.id ?? null),
  token: computed(() => session.token), refreshKey: computed(() => props.refreshKey), onGenerated: () => emit("generated") });
const { canvas, loading, refreshing, loadError, refreshError, images, audios, profiles, busy, generating,
  isCreation, graphKey, writable, load, bind, generate, prepareGenerate, retryPrepareGenerate,
  blockingTask, repairTask, editBlockedReason, writeError, generationBlocked, generationDialogOpen, generationPreview, generationError } = state;
const views = computed(() => state.views.value.filter(view => view.action !== "REMOVE"));
const removedViews = computed(() => state.views.value.filter(view => view.action === "REMOVE"));
const removedOpen = ref(false);
const removeTarget = ref<{ view: CanvasElementView; revision: string; source: string } | null>(null);
const removeError = ref("");
const selectedId = ref<string | null>(null);
const selected = computed(() => views.value.find(view => view.element.id === selectedId.value) ?? null);
const draftText = ref("");
const tab = ref<"detail" | "library">("library");
const sideOpen = ref(!props.embedded);
const libraryTab = ref<"PROFILE" | "IMAGE" | "AUDIO">("PROFILE");
const graphId = `project-element-canvas-${useId()}`;
const preview = ref<CandidateView | null>(null);
const editDesign = ref<ImageDesign | null>(null);
const historyOpen = ref(false);
const planOpen = ref(false);
const editing = ref<{ view?: CanvasElementView; material?: CanvasSelectedMaterial } | null>(null);
const selectedMaterials = computed(() => canvas.value?.selectedMaterials ?? []);
const selectedAssets = computed(() => selected.value ? elementAssets(selected.value) : []);
const selectedShots = computed(() => selected.value && canvas.value ? currentShotNos(selected.value, canvas.value) : []);
const elementGroups = computed(() => LANES.map(lane => ({ key: lane.key, label: lane.label, count: views.value.filter(view => lane.types.includes(view.element.type)).length })).filter(group => group.count));
const unclassifiedCount = computed(() => selectedMaterials.value.filter(material => !material.classified).length);
const editorLibrary = computed<CanvasElementAsset[]>(() => {
  const all = new Map<number, CanvasElementAsset>();
  for (const asset of [...images.value, ...audios.value]) all.set(asset.id, { id: asset.id, name: asset.name, assetType: asset.assetType, previewUrl: asset.url });
  for (const view of views.value) for (const asset of [...(view.assets ?? []), ...elementAssets(view)]) all.set(asset.id, asset);
  for (const material of selectedMaterials.value) for (const [index, id] of material.assetIds.entries()) if (!all.has(id)) all.set(id, {
    id, name: material.name, assetType: ['PERSON', 'PRODUCT'].includes(material.type) ? 'IMAGE' : material.type,
    previewUrl: index === 0 ? material.previewUrl : null,
  });
  return [...all.values()];
});
const currentPlan = computed(() => {
  const plan = canvas.value?.creativeState?.latestPlan;
  return plan && !["IMAGE", "POSTER", "PRODUCT_IMAGE"].includes(plan.plan.outputKind ?? "") ? plan : null;
});
const planDuration = computed(() => planTimeline(currentPlan.value?.shots ?? []).at(-1)?.endMs ?? 0);
const historyDialog = ref<InstanceType<typeof CreativeHistoryDialog> | null>(null);
const toast = useToast();
const candidateActions = useCandidateActions(computed(() => `${session.profile?.id}:${session.token}:${props.projectId}`), async () => { await load(); historyDialog.value?.reload(); emit("generated"); },
  (message, failed) => failed ? toast.error(message) : toast.success(message));
const { nodes, edges, onDragStop, focusResources, focusGroup } = useElementCanvasGraph({ id: graphId, canvas, graphKey, selectedId, dropOn, classify: material => openEditor(undefined, material),
  resources: { candidate: candidate => emit("candidate", candidate), modify: candidate => emit("modify", candidate), preview: candidate => { preview.value = candidate; },
    copy: value => emit("copy", value), design: design => { editDesign.value = design; }, designReference: design => emit("referenceDesign", design), generate: id => emit("generateDesign", id) } });
const resourceCount = computed(() => (canvas.value?.creativeState?.candidates.length ?? 0) + (canvas.value?.creativeState?.copyBlocks.length ?? 0) + (canvas.value?.creativeState?.designs.length ?? 0));
const replacedCount = computed(() => views.value.filter(view => view.action !== "KEEP").length);
const meta = computed(() => selected.value ? TYPE_META[selected.value.element.type] : null);
const matchingProfiles = computed(() => profiles.value.filter(profile => meta.value?.profile === profile.profile.profileType));
const matchingAssets = computed(() => meta.value?.assets.includes("IMAGE") ? images.value : meta.value?.assets.includes("AUDIO") ? audios.value : []);
const voiceLines = computed(() => {
  const element = selected.value?.element;
  if (!element || !["VOICE", "PLOT"].includes(element.type)) return [];
  return (canvas.value?.report?.transcript ?? []).filter(line => element.startSec == null || line.startSec == null
    || (line.startSec >= element.startSec - 0.5 && line.startSec <= (element.endSec ?? Infinity)));
});
watch(graphKey, () => { selectedId.value = null; draftText.value = ""; tab.value = "library"; planOpen.value = false; editing.value = null;
  removeTarget.value = null; removeError.value = ""; removedOpen.value = false; }, { flush: "sync" });
watch(selected, value => { if (!value && tab.value === "detail") tab.value = "library"; });

function onNodeClick(event: { node: Node }): void {
  if (event.node.type === "shot") {
    const current = canvas.value;
    if (!current) return;
    const index = Number(event.node.id.slice(5)) - 1;
    if (current.source === "REFERENCE") {
      const sourceShot = current.shots[index];
      if (!sourceShot) return;
      emit("copy", { content: `针对参考视频「${current.referenceTitle || '未命名参考视频'}」${current.analysis ? `分析 v${current.analysis.versionNo}` : ''}的原片镜头 ${sourceShot.no}（${sourceShot.startSec}—${sourceShot.endSec} 秒）：\n${sourceShot.caption || '该镜头未提供文字观察，请先核对参考画面。'}\n这是参考原片的观察，请据此调整创作要求，不要把它直接当作当前创作方案中的同号镜头。` });
      return;
    }
    const shot = current.creativeState?.latestPlan?.shots[index];
    if (shot) emit("reference", { type: "SHOT", id: shot.id, label: `镜头 ${shot.shotNo}`, previewUrl: null });
    return;
  }
  if (event.node.type !== "element") return;
  selectedId.value = event.node.id.slice(3);
  tab.value = "detail";
  sideOpen.value = true;
  draftText.value = selected.value?.replacement?.text ?? "";
}
async function dropOn(view: CanvasElementView, source: DragSource): Promise<void> {
  selectedId.value = view.element.id;
  await state.dropOn(view, source);
}
function openEditor(view?: CanvasElementView, material?: CanvasSelectedMaterial): void {
  if (!writable.value || busy.value) { writeError.value = editBlockedReason.value; toast.error(writeError.value); return; }
  if (!isCreation.value) return;
  editing.value = { view, material };
}
function requestRemove(view: CanvasElementView): void {
  if (!writable.value || busy.value) { writeError.value = editBlockedReason.value; toast.error(writeError.value); return; }
  const revision = canvas.value?.revision;
  if (!revision) { writeError.value = "画布版本尚未读取，请重新加载后再移除。"; toast.error(writeError.value); return; }
  removeTarget.value = { view, revision, source: graphKey.value }; removeError.value = "";
}
async function confirmRemove(): Promise<void> {
  const target = removeTarget.value;
  if (!target || busy.value) return;
  if (target.source !== graphKey.value || target.revision !== canvas.value?.revision) {
    removeError.value = "画布已更新，请取消后核对最新元素，再确认移除。"; return;
  }
  if (await bind(target.view, { action: "REMOVE", expectedRevision: target.revision })) {
    if (removeTarget.value === target) removeTarget.value = null;
    if (selectedId.value === target.view.element.id) selectedId.value = null;
  } else if (removeTarget.value === target) removeError.value = writeError.value || "移除未完成，请核对画布状态后重试。";
}
async function saveElement(draft: CanvasElementDraft, revision: string): Promise<void> {
  const context = editing.value;
  if (await state.saveElement(draft, revision)) {
    if (editing.value === context) editing.value = null;
    if (draft.id) selectedId.value = draft.id;
  }
}
function dragStart(event: DragEvent, source: DragSource): void {
  if (!writable.value || busy.value) { event.preventDefault(); return; }
  event.dataTransfer?.setData(DRAG_MIME, JSON.stringify(source));
  if (event.dataTransfer) event.dataTransfer.effectAllowed = "copy";
}
async function uploadFor(kind: "IMAGE" | "AUDIO", event: Event): Promise<void> {
  const input = event.target as HTMLInputElement;
  const file = input.files?.[0];
  input.value = "";
  if (file && selected.value) await state.uploadFor(selected.value, kind, file);
}
const referenceId = computed(() => canvas.value?.referenceId ?? null);
defineExpose({ referenceId, preparePlan: state.preparePlan });
const ASSET_ICON: Record<string, string> = { IMAGE: "image", AUDIO: "audio" };
</script>

<template>
  <div class="canvas-page" :class="{ embedded }">
    <header class="bar">
      <slot v-if="!embedded" name="back"><button type="button" class="btn ghost sm" @click="emit('back')"><VIcon name="arrow-left" :size="15" />返回工作台</button></slot>
      <div class="title">
        <strong>元素画布</strong>
        <span class="muted ellipsis">{{ canvas?.referenceTitle || canvas?.projectTitle }}</span>
        <span v-if="canvas?.analysis" class="tag gray">分析 v{{ canvas.analysis.versionNo }}</span>
        <span v-else-if="canvas?.planVersionNo" class="tag gray">方案 v{{ canvas.planVersionNo }}</span>
        <span v-else-if="isCreation" class="tag gray">创作设置</span>
      </div>
      <span v-if="!embedded" class="muted small">共 {{ views.length }} 个{{ isCreation ? "创作要素" : "元素" }}，已{{ isCreation ? "设置" : "处理" }} {{ replacedCount }} 个</span>
      <div class="toolbar-actions">
        <button v-if="isCreation" type="button" class="btn soft sm" :disabled="!writable || busy" @click="openEditor()"><VIcon name="plus" :size="15" />新增元素</button>
        <button v-if="currentPlan" type="button" class="btn ghost sm" @click="planOpen = true">方案时间轴 · {{ videoAspectLabel(currentPlan.plan.aspectRatio) }}</button>
        <button v-if="resourceCount" type="button" class="btn ghost sm" @click="focusResources()">创作结果 {{ resourceCount }}</button>
        <button type="button" class="btn ghost sm" @click="historyOpen = true">全部记录</button>
        <button type="button" class="btn ghost sm" @click="emit('audio')"><VIcon name="audio" :size="15" />声音</button>
        <button type="button" class="btn ghost sm" :aria-expanded="sideOpen" :aria-controls="`${graphId}-side`" @click="sideOpen = !sideOpen"><VIcon name="panel" :size="15" />素材与详情</button>
        <button v-if="blockingTask" type="button" class="btn soft sm" :title="generationBlocked" @click="emit('viewTask', blockingTask.continuationTaskId ?? blockingTask.id)">查看原任务与结果</button>
        <button v-if="repairTask?.planVersionId" type="button" class="btn soft sm" @click="emit('repairPlan', repairTask)">调整配音方案</button>
        <button v-if="removedViews.length" type="button" class="btn ghost sm" :aria-expanded="removedOpen" @click="removedOpen = !removedOpen">已移除 {{ removedViews.length }} 项</button>
        <button type="button" class="btn primary sm" :title="generationBlocked || undefined" :disabled="!writable || !views.length || generating || busy || !!generationBlocked" @click="prepareGenerate()"><VIcon name="wand" :size="16" />{{ generating ? "正在生成方案…" : "生成方案" }}</button>
      </div>
    </header>

    <div v-if="writeError || (canvas && !writable && !refreshError)" class="canvas-feedback" role="status"><span>{{ writeError || editBlockedReason }}</span><button v-if="!busy" type="button" class="btn ghost sm" :disabled="refreshing" @click="load">重新加载画布</button></div>
    <p v-if="generationBlocked" class="canvas-feedback">{{ generationBlocked }}</p>
    <p v-if="generationError && !generationDialogOpen" class="canvas-feedback" role="alert">{{ generationError }}<button type="button" class="btn ghost sm" :disabled="generating || busy || !!generationBlocked" @click="retryPrepareGenerate">重试生成方案</button></p>
    <p v-else-if="repairTask" class="canvas-feedback">原任务的配音时长不符合镜内窗口，可编辑为新方案版本后重新核对；当前画布仍可编辑。</p>
    <section v-if="removedOpen && removedViews.length" class="removed-elements" aria-label="已移除元素">
      <p>恢复会使用原元素，之前的替换内容需重新选择。</p>
      <div v-for="view in removedViews" :key="view.element.id"><span>{{ TYPE_META[view.element.type].label }} · {{ view.element.name }}</span><button type="button" class="btn ghost sm" :disabled="!writable || busy" :title="editBlockedReason || undefined" @click="bind(view, { action: 'KEEP' })">恢复原元素</button></div>
    </section>

    <div v-if="refreshError && canvas" class="refresh-error" role="alert">{{ refreshError }}<button type="button" class="btn ghost sm" :disabled="refreshing" @click="load()">重新加载</button></div>
    <div v-if="loading" class="empty">正在载入画布…</div>
    <div v-else-if="loadError" class="empty card" role="alert">{{ loadError }}<button type="button" class="btn soft" @click="load()">重试</button></div>
    <div v-else-if="canvas?.source === 'REFERENCE' && !canvas.analysis" class="empty card">
      这条视频还没有分析，先分析后才能拆解元素。
      <RouterLink class="btn primary" :to="`/references/${canvas.referenceId}`">去发起分析</RouterLink>
    </div>
    <div v-else-if="canvas?.source === 'REFERENCE' && !views.length && !removedViews.length" class="empty card">
      当前分析版本没有元素拆解（较早的分析不含这一项）。重新分析后即可在画布上逐个替换人物、商品、场景、剧情和声音。
      <RouterLink class="btn primary" :to="`/references/${canvas.referenceId}`">重新分析</RouterLink>
    </div>
    <div v-else-if="canvas" class="main" :class="{ 'side-open': sideOpen }" :aria-busy="refreshing">
      <div class="flow">
        <nav v-if="elementGroups.length || unclassifiedCount" class="group-nav" aria-label="定位画布元素">
          <button v-for="group in elementGroups" :key="group.key" type="button" @click="focusGroup(group.key)">{{ group.label }} <span>{{ group.count }}</span></button>
          <button v-if="unclassifiedCount" type="button" @click="focusGroup('material')">待分类 <span>{{ unclassifiedCount }}</span></button>
        </nav>
        <VueFlow :id="graphId" :nodes="nodes" :edges="edges" :min-zoom="0.2" :max-zoom="1.6" :nodes-connectable="false"
                 :elements-selectable="false" :delete-key-code="null" @node-click="onNodeClick" @node-drag-stop="onDragStop">
          <Background :gap="22" pattern-color="var(--border-strong)" />
          <Controls :show-interactive="false" />
          <template #node-element="p"><ElementNode :data="p.data" :disabled-reason="editBlockedReason" @remove="requestRemove" /></template>
          <template #node-shot="p"><ShotNode :data="p.data" /></template>
          <template #node-resource="p"><CreativeResourceNode :data="p.data" /></template>
          <template #node-material="p"><CanvasMaterialNode :data="p.data" /></template>
          <template #node-lane="p"><div class="lane"><strong>{{ p.data.label }}</strong><span>{{ p.data.count }}</span></div></template>
        </VueFlow>
        <p v-if="!views.length && !selectedMaterials.length && isCreation" class="canvas-empty">{{ removedViews.length ? '当前元素已全部移除，可从“已移除”恢复原元素。' : '尚无人物或场景元素。选用素材后可在这里分类，也可以新增文字元素。' }}</p>
        <p class="hint"><VIcon name="info" :size="14" />{{ isCreation ? "点选人物或场景查看关联镜头；参考素材不代表已生成画面。" : "把素材拖到元素卡片上即可替换；点卡片查看详情、改写文字或去掉。" }}</p>
      </div>

      <aside v-show="sideOpen" :id="`${graphId}-side`" class="side card" aria-label="画布素材与详情">
        <div class="tabs">
          <button type="button" :class="{ on: tab === 'detail' }" :disabled="!selected" @click="tab = 'detail'">元素详情</button>
          <button type="button" :class="{ on: tab === 'library' }" @click="tab = 'library'">我的素材</button>
          <button type="button" class="close-side" aria-label="收起素材与详情" @click="sideOpen = false"><VIcon name="close" :size="15" /></button>
        </div>

        <section v-if="tab === 'detail' && selected && meta" class="detail" role="region" aria-label="元素详情" tabindex="0">
          <div class="dh" :style="{ '--c': meta.color }">
            <span class="type"><VIcon :name="meta.icon" :size="14" />{{ meta.label }}</span>
            <span class="tag" :class="selected.action === 'KEEP' ? 'gray' : ''">{{ elementState(selected, canvas.source) }}</span>
          </div>
          <h3>{{ selected.element.name }}</h3>
          <button v-if="isCreation" type="button" class="btn soft sm" :disabled="!writable || busy" @click="openEditor(selected)"><VIcon name="edit" :size="14" />编辑此{{ meta.label }}</button>
          <button type="button" class="btn ghost sm" @click="emit('copy', { content: `请调整画布元素「${selected.element.name}」：\n${selected.replacement?.text || selected.element.description}` })">引用到对话调整</button>
          <p class="desc">{{ selected.element.description }}</p>
          <p v-if="isCreation && selectedShots.length" class="muted small">适用当前方案镜头 {{ selectedShots.join('、') }}</p>
          <p v-else-if="isCreation && selected.planVersionId && selected.planVersionId !== canvas.planId" class="muted small">原镜头关联属于旧方案；可编辑并重新选择当前镜头。</p>
          <section v-if="selectedAssets.length" class="linked-materials" aria-label="关联素材">
            <h4>关联素材 · {{ selectedAssets.length }} 份</h4>
            <div v-for="asset in selectedAssets" :key="asset.id" class="linked-material"><img v-if="asset.assetType === 'IMAGE' && asset.previewUrl" :src="asset.previewUrl" :alt="asset.name" /><audio v-else-if="asset.assetType === 'AUDIO' && asset.previewUrl" :src="asset.previewUrl" controls /><VIcon v-else name="file" :size="22" /><span>{{ asset.name }}<small>{{ asset.assetType === 'IMAGE' ? '参考图，不是生成结果' : '已关联素材' }}</small></span></div>
          </section>
          <p v-else-if="isCreation && ['CHARACTER', 'PRODUCT', 'SCENE'].includes(selected.element.type)" class="muted small">文字{{ meta.label }} · 尚未关联参考图，可直接保留文字要求。</p>
          <p v-if="!isCreation" class="muted small">出现在镜头 {{ (selected.element.shots ?? []).join("、") || "—" }}<template v-if="selected.element.evidence"> · 依据 {{ selected.element.evidence }}</template></p>
          <div v-if="voiceLines.length" class="lines">
            <p v-for="(l, i) in voiceLines" :key="i"><span class="muted">{{ l.startSec == null ? '未提供时间戳，未定位到片段' : `${l.startSec.toFixed(1)}s` }}</span>{{ l.text }}</p>
          </div>

          <div v-if="selected.replacement && selected.action === 'REPLACE'" class="current">
            <img v-if="selected.replacement.previewUrl && selected.replacement.assetType !== 'AUDIO'" :src="selected.replacement.previewUrl" alt="" />
            <audio v-else-if="selected.replacement.previewUrl" :src="selected.replacement.previewUrl" controls />
            <div class="grow">
              <strong>{{ selected.replacement.kind === 'TEXT' ? (isCreation ? '文字要求' : '文字替换') : selected.replacement.name }}</strong>
              <p v-if="selected.replacement.text" class="muted small">{{ selected.replacement.text }}</p>
            </div>
          </div>

          <div class="actions">
            <button type="button" class="btn sm" :disabled="!writable || busy || selected.action === 'KEEP'" @click="bind(selected, { action: 'KEEP' })">{{ isCreation ? "恢复原内容" : "恢复原样" }}</button>
            <button v-if="meta.removable" type="button" class="btn sm danger" :disabled="!writable || busy" :title="editBlockedReason || undefined" @click="requestRemove(selected)">从画布移除</button>
          </div>

          <template v-if="meta.profile && matchingProfiles.length">
            <h4>{{ isCreation ? "选择" : "用" }}{{ meta.profile === 'PERSON' ? '人物' : '商品' }}资料{{ isCreation ? "" : "替换" }}</h4>
            <div class="picks">
              <button v-for="p in matchingProfiles" :key="p.profile.id" type="button" class="pick" :class="{ on: selected.replacement?.kind === 'PROFILE' && selected.replacement.id === p.profile.id }"
                      :disabled="!writable || busy" @click="bind(selected, { action: 'REPLACE', profileId: p.profile.id })">
                <img v-if="p.items[0]?.url" :src="p.items[0].url" alt="" /><span>{{ p.profile.name }}</span>
              </button>
            </div>
          </template>
          <template v-if="meta.assets.length">
            <h4>{{ isCreation ? "选择" : "用" }}{{ meta.assets[0] === 'IMAGE' ? '图片' : '音频' }}素材{{ isCreation ? "" : "替换" }}</h4>
            <div class="picks">
              <button v-for="a in matchingAssets" :key="a.id" type="button" class="pick" :class="{ on: selected.replacement?.kind === 'ASSET' && selected.replacement.id === a.id }"
                      :disabled="!writable || busy" @click="bind(selected, { action: 'REPLACE', assetId: a.id })">
                <img v-if="a.assetType === 'IMAGE' && a.url" :src="a.url" alt="" /><VIcon v-else :name="ASSET_ICON[a.assetType] ?? 'file'" :size="20" /><span>{{ a.name }}</span>
              </button>
              <label class="pick upload"><VIcon name="upload" :size="18" /><span>上传新的</span>
                <input type="file" :disabled="!writable || busy" :accept="meta.assets[0] === 'IMAGE' ? 'image/png,image/jpeg,image/webp' : 'audio/*'" hidden @change="uploadFor(meta.assets[0]!, $event)" /></label>
            </div>
          </template>
          <template v-if="meta.text && !isCreation">
            <h4>{{ isCreation ? `${meta.label}要求` : meta.text }}</h4>
            <textarea v-model="draftText" class="input" rows="4" :disabled="!writable || busy" :placeholder="selected.element.description" />
            <button type="button" class="btn soft sm" :disabled="!writable || busy || !draftText.trim()" @click="bind(selected, { action: 'REPLACE', text: draftText })">{{ isCreation ? "保存文字要求" : "用这段文字替换" }}</button>
            <p v-if="!isCreation && selected.element.type === 'VOICE'" class="muted small">没有录音时可只换文案：成片按新文案出字幕，原声压低为环境声。上传自己的录音则直接作为成片口播。</p>
          </template>
        </section>

        <section v-else class="library" role="region" aria-label="我的素材" tabindex="0">
          <template v-if="selectedMaterials.length">
            <h4>项目已选素材 · {{ selectedMaterials.length }}</h4>
            <p class="muted small">这些素材已用于当前项目，尚未归类的素材也会显示在画布中。</p>
            <div class="grid project-materials">
              <div v-for="material in selectedMaterials" :key="`${material.kind}-${material.id}`" class="src" :draggable="writable && !busy" @dragstart="dragStart($event, materialSource(material))">
                <img v-if="material.previewUrl && ['IMAGE', 'PERSON', 'PRODUCT'].includes(material.type)" :src="material.previewUrl" :alt="material.name" draggable="false" /><VIcon v-else :name="material.type === 'AUDIO' ? 'audio' : 'file'" :size="22" />
                <span :title="material.name">{{ material.name }}</span><small class="muted">{{ material.classified ? '已关联元素' : '待分类' }}</small>
                <button v-if="isCreation && !material.classified" type="button" class="btn ghost sm" :disabled="!writable || busy" @click="openEditor(undefined, material)">分类为元素</button>
              </div>
            </div>
            <h4>素材库</h4>
          </template>
          <div class="seg">
            <button type="button" :class="{ on: libraryTab === 'PROFILE' }" @click="libraryTab = 'PROFILE'">人物／商品资料</button>
            <button type="button" :class="{ on: libraryTab === 'IMAGE' }" @click="libraryTab = 'IMAGE'">图片</button>
            <button type="button" :class="{ on: libraryTab === 'AUDIO' }" @click="libraryTab = 'AUDIO'">音频</button>
          </div>
          <p class="muted small">{{ isCreation ? "拖到画布中对应的要素，作为本次创作的人物、商品、场景或声音素材。" : "拖到画布上对应的元素：资料和图片替换人物、商品、场景，音频替换口播或音乐。" }}</p>
          <div class="grid">
            <template v-if="libraryTab === 'PROFILE'">
              <div v-for="p in profiles" :key="p.profile.id" class="src" :draggable="writable && !busy"
                   @dragstart="dragStart($event, { kind: 'PROFILE', id: p.profile.id, type: p.profile.profileType, name: p.profile.name, url: p.items[0]?.url ?? null })">
                <img v-if="p.items[0]?.url" :src="p.items[0].url" alt="" /><VIcon v-else name="user" :size="22" />
                <span>{{ p.profile.name }}</span><small class="tag" :class="p.profile.profileType === 'PERSON' ? '' : 'warn'">{{ p.profile.profileType === 'PERSON' ? '人物' : '商品' }}</small>
              </div>
              <p v-if="!profiles.length" class="muted small">还没有资料。可在 素材库 → 人物／商品资料 建立，多角度照片能让替换更稳定。</p>
            </template>
            <template v-else>
              <div v-for="a in libraryTab === 'IMAGE' ? images : audios" :key="a.id" class="src" :draggable="writable && !busy"
                   @dragstart="dragStart($event, { kind: 'ASSET', id: a.id, type: a.assetType, name: a.name, url: a.url })">
                <img v-if="a.assetType === 'IMAGE' && a.url" :src="a.url" alt="" /><VIcon v-else :name="ASSET_ICON[a.assetType] ?? 'file'" :size="22" />
                <span>{{ a.name }}</span>
              </div>
              <p v-if="!(libraryTab === 'IMAGE' ? images : audios).length" class="muted small">还没有{{ libraryTab === 'IMAGE' ? '图片' : '音频' }}素材，可在素材库上传。</p>
            </template>
          </div>
        </section>
      </aside>
    </div>
    <ModalDialog :open="!!removeTarget" title="从当前画布移除元素" @close="!busy && (removeTarget = null)">
      <template v-if="removeTarget"><p>将「{{ removeTarget.view.element.name }}」从当前画布移除，之后的新方案不再使用此{{ TYPE_META[removeTarget.view.element.type].label }}元素。</p>
        <p>原参考报告、素材文件、已确认任务输入和已有结果保留。之后可从“已移除”恢复原元素；之前的替换内容需重新选择。</p>
        <p v-if="removeError" class="generation-error" role="alert">{{ removeError }}</p></template>
      <template #footer><button type="button" class="btn" :disabled="busy" @click="removeTarget = null">取消</button><button type="button" class="btn danger" :disabled="busy" @click="confirmRemove">{{ busy ? '移除中…' : '确认移除' }}</button></template>
    </ModalDialog>
    <CanvasElementEditor v-if="editing && canvas" :canvas="canvas" :view="editing.view" :material="editing.material" :library="editorLibrary" :busy="busy" :disabled="!writable" @close="editing = null" @save="saveElement" />
    <ModalDialog v-if="currentPlan && planOpen" :open="true" title="当前创作方案时间轴" :width="880" @close="planOpen = false">
      <h3>{{ currentPlan.plan.title }} · v{{ currentPlan.plan.versionNo }}</h3>
      <p class="muted small">{{ videoAspectLabel(currentPlan.plan.aspectRatio) }} · {{ currentPlan.shots.length }} 段 · 总时长 {{ planTime(planDuration) }}</p>
      <PlanTimeline :shots="currentPlan.shots" :initial-limit="120" />
      <template #footer>
        <button type="button" class="btn" @click="planOpen = false">关闭</button>
        <RouterLink class="btn primary" :to="`/workbench/${projectId}/plan?plan=${currentPlan.plan.id}`">查看并编辑同一方案</RouterLink>
      </template>
    </ModalDialog>
    <CandidateImagePreview v-if="preview" :open="true" :candidate="preview" @close="preview = null" />
    <ModalDialog :open="generationDialogOpen" :title="generationPreview?.recovery?.buttonLabel || (canvas?.planId ? '确认生成新方案' : isCreation ? '生成创作方案' : '生成复刻方案')" :width="540" @close="!generating && (generationDialogOpen = false)">
      <template v-if="generationPreview">
        <p>使用 {{ generationPreview.modelName }}，{{ generationPreview.recovery?.savedShots ? '从已保存的断点继续补全方案' : '根据当前画布生成一版可审阅的方案' }}。本次文字授权上限为 <strong>20 积分</strong>，按实际用量结算。</p>
        <p v-if="generationPreview.recovery?.savedShots">{{ generationPreview.recovery.description }}</p>
        <p v-else-if="canvas?.planId">已有方案会保留记录；本次将新建方案版本。若只想查看已有方案或结果，请返回画布查看。</p>
        <p>生成图片和视频需要另行确认方案与报价。</p>
        <p v-if="generationError" class="generation-error" role="alert">{{ generationError }}</p>
      </template>
      <template #footer><button type="button" class="btn" :disabled="generating" @click="generationDialogOpen = false">返回画布</button><button type="button" class="btn primary" :disabled="generating || !!blockingTask" @click="generate">{{ generating ? '正在提交…' : generationPreview?.recovery?.buttonLabel || '确认并生成方案' }}</button></template>
    </ModalDialog>
    <ImageDesignDialog :design="editDesign" @close="editDesign = null" @saved="load(); emit('generated')" @reanalyze="emit('reanalyze', $event)" />
    <CreativeHistoryDialog ref="historyDialog" :open="historyOpen" :project-id="projectId" :busy-ids="candidateActions.busyIds.value" @close="historyOpen = false" @candidate="emit('candidate', $event); historyOpen = false" @copy="emit('copy', $event); historyOpen = false" @modify="emit('modify', $event); historyOpen = false" @design="editDesign = $event; historyOpen = false" @generate="emit('generateDesign', $event); historyOpen = false" @save="candidateActions.run('save', [$event])" @discard="candidateActions.run('discard', [$event])" @add-audio="emit('addAudio', $event); historyOpen = false" @reference-design="emit('referenceDesign', $event); historyOpen = false" />
  </div>
</template>

<style scoped>
.generation-error { color: var(--danger); line-height: 1.7; overflow-wrap: anywhere; }
.canvas-feedback { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; margin: 0; padding: 8px 12px; color: var(--muted); background: var(--surface-muted); border-radius: 8px; font-size: 12px; line-height: 1.6; }
.canvas-feedback > span { flex: 1; }
.removed-elements { padding: 10px 12px; border: 1px solid var(--border); border-radius: 8px; max-height: 180px; overflow: auto; }
.removed-elements p { margin: 0 0 6px; color: var(--muted); font-size: 12px; }
.removed-elements > div { display: flex; align-items: center; justify-content: space-between; gap: 10px; font-size: 12px; }
.canvas-page { display: flex; flex-direction: column; height: 100%; min-height: 0; min-width: 0; width: 100%; gap: 12px; padding: 44px 20px 12px; overflow: hidden; container: project-element-canvas / inline-size; }
.canvas-page.embedded { padding: 12px; gap: 8px; }
.bar { display: grid; grid-template-columns: auto minmax(0, 1fr) auto auto; align-items: center; gap: 12px; flex: none; }
.embedded .bar { grid-template-columns: minmax(0, 1fr) auto; gap: 8px; }
.toolbar-actions { display: flex; align-items: center; justify-content: flex-end; gap: 8px; flex-wrap: wrap; }
.toolbar-actions > button { flex-shrink: 0; white-space: nowrap; }
.refresh-error { display: flex; align-items: center; gap: 8px; color: var(--danger); font-size: 12px; flex: none; }
.bar > .small { max-width: 264px; line-height: 1.5; }
.title { display: flex; align-items: center; gap: 8px; min-width: 0; flex: 1; }
.title strong { font-size: 18px; flex: none; }
.embedded .title strong { font-size: 15px; }
.embedded .title > .ellipsis { display: none; }
.ellipsis { min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.small { font-size: 12px; }
.main { flex: 1; min-height: 0; min-width: 0; display: flex; gap: 12px; overflow: hidden; }
.flow { flex: 1; min-width: 0; position: relative; border: 1px solid var(--border); border-radius: var(--radius-lg); background: var(--surface-soft); overflow: hidden; }
.flow :deep(.vue-flow) { --vf-node-bg: var(--surface); --vf-node-text: var(--text); --vf-connection-path: var(--border-strong); --vf-handle: var(--primary-text); }
.flow :deep(.vue-flow__controls) { box-shadow: var(--shadow); border: 1px solid var(--border); }
.flow :deep(.vue-flow__controls-button) { background: var(--surface); color: var(--text); fill: currentColor; border-bottom-color: var(--border); }
.flow :deep(.vue-flow__controls-button:hover) { background: var(--surface-muted); }
.flow :deep(.vue-flow__edge-textbg) { fill: var(--surface); }
.flow :deep(.vue-flow__edge-text) { fill: var(--text); }
.hint { position: absolute; left: 12px; bottom: 12px; max-width: calc(100% - 70px); margin: 0 0 0 38px; display: flex; align-items: center; gap: 6px; padding: 5px 10px; border-radius: 999px; background: var(--surface-overlay); color: var(--muted); font-size: 12px; box-shadow: var(--shadow); pointer-events: none; }
.group-nav { position: absolute; z-index: 5; top: 10px; left: 10px; max-width: calc(100% - 20px); display: flex; gap: 5px; overflow-x: auto; padding: 3px; border-radius: 8px; border: 1px solid var(--border); background: var(--surface-overlay); }
.group-nav button { border: 0; border-radius: 5px; background: transparent; color: var(--text); padding: 5px 8px; white-space: nowrap; font-size: 12px; }.group-nav button:hover { background: var(--surface-muted); }.group-nav span { color: var(--muted); margin-left: 3px; }
.canvas-empty { position: absolute; top: 35%; width: 100%; padding: 24px; text-align: center; color: var(--muted); font-size: 13px; pointer-events: none; }
.lane { width: 150px; display: flex; align-items: center; gap: 8px; padding: 8px 12px; border-left: 4px solid var(--primary); background: var(--surface-overlay); border-radius: 6px; color: var(--text); }
.lane span { color: var(--muted); font-size: 12px; }
.side { width: 340px; flex: none; display: flex; flex-direction: column; min-height: 0; min-width: 0; padding: 0; overflow: hidden; }
.tabs { display: flex; border-bottom: 1px solid var(--border); flex: none; }
.tabs button { flex: 1; height: 42px; border: 0; background: none; color: var(--muted); font-weight: 600; border-bottom: 2px solid transparent; }
.tabs button.on { color: var(--primary-text); border-bottom-color: var(--primary); }
.tabs button:disabled { opacity: .45; }
.tabs .close-side { flex: 0 0 36px; display: grid; place-items: center; }
.detail, .library { flex: 1; min-height: 0; min-width: 0; overflow-x: hidden; overflow-y: auto; overscroll-behavior: contain; scrollbar-gutter: stable; overflow-wrap: anywhere; padding: 14px 16px; display: flex; flex-direction: column; gap: 8px; }
.detail:focus-visible, .library:focus-visible { outline: 2px solid var(--focus-ring); outline-offset: -2px; }
.detail > *, .library > * { flex-shrink: 0; }
.dh { display: flex; align-items: center; justify-content: space-between; }
.dh .type { display: inline-flex; align-items: center; gap: 4px; color: var(--c); font-weight: 700; font-size: 13px; }
h3 { margin: 2px 0 0; font-size: 17px; }
h4 { margin: 10px 0 0; font-size: 13px; color: var(--text); }
.desc { margin: 0; line-height: 1.55; color: var(--text); }
.lines { background: var(--surface-soft); border: 1px solid var(--border); border-radius: var(--radius-sm); padding: 8px 10px; max-height: 160px; overflow: auto; }
.lines p { margin: 0 0 4px; font-size: 12px; line-height: 1.5; display: flex; gap: 8px; }
.current { display: flex; gap: 10px; align-items: center; padding: 8px; border: 1px solid var(--primary-soft); background: var(--primary-soft); border-radius: var(--radius-sm); }
.current img { width: 48px; height: 64px; object-fit: contain; border-radius: 6px; }
.current audio { width: 150px; height: 32px; }
.current p { margin: 2px 0 0; }
.current .grow { min-width: 0; }
.actions { display: flex; gap: 8px; }
.linked-materials { display: flex; flex-direction: column; gap: 8px; }.linked-material { display: flex; gap: 9px; align-items: center; min-width: 0; padding: 7px; border: 1px solid var(--border); border-radius: 7px; }.linked-material img { width: 80px; height: 76px; object-fit: contain; background: var(--surface-soft); border-radius: 4px; flex: none; }.linked-material > span { min-width: 0; font-size: 12px; overflow-wrap: anywhere; }.linked-material small { display: block; color: var(--muted); font-size: 11px; margin-top: 4px; }.linked-material audio { max-width: 150px; height: 32px; }
.picks { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 8px; }
.pick { display: flex; flex-direction: column; align-items: center; gap: 4px; padding: 6px; border: 1px solid var(--border); border-radius: var(--radius-sm); background: var(--surface); font-size: 12px; color: var(--text); cursor: pointer; min-height: 72px; justify-content: center; }
.pick img { width: 100%; height: 70px; object-fit: contain; border-radius: 6px; }
.pick span { max-width: 100%; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.pick.on { border-color: var(--primary); box-shadow: 0 0 0 2px var(--primary-soft); }
.pick.upload { border-style: dashed; color: var(--muted); }
.seg { display: flex; gap: 4px; padding: 3px; background: var(--bg-mint); border-radius: 999px; }
.seg button { flex: 1; height: 30px; border: 0; border-radius: 999px; background: none; color: var(--muted); font-size: 12px; font-weight: 600; }
.seg button.on { background: var(--surface); color: var(--primary-text); box-shadow: var(--shadow); }
.grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 10px; }
.src { display: flex; flex-direction: column; gap: 4px; padding: 6px; min-width: 0; border: 1px solid var(--border); border-radius: var(--radius-sm); background: var(--surface); cursor: grab; font-size: 12px; align-items: flex-start; }
.src img { width: 100%; height: 110px; object-fit: contain; border-radius: 6px; background: var(--surface-soft); }
.src span { max-width: 100%; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; font-weight: 600; }
.src:active { cursor: grabbing; }
.grid > p { grid-column: 1 / -1; }
@container project-element-canvas (max-width: 1200px) { .side { width: 300px; } .picks { grid-template-columns: repeat(2, minmax(0, 1fr)); } }
@container project-element-canvas (max-width: 1100px) {
  .bar { grid-template-columns: auto minmax(0, 1fr) auto; column-gap: 10px; row-gap: 4px; }
  .bar > .small { grid-column: 2; grid-row: 2; max-width: none; }
  .bar > .toolbar-actions { grid-column: 3; grid-row: 1 / 3; }
  .embedded .bar { grid-template-columns: minmax(0, 1fr) auto; }
  .embedded .bar > .toolbar-actions { grid-column: 2; grid-row: auto; }
}
@container project-element-canvas (max-width: 760px) {
  .main { flex-direction: column; gap: 8px; }
  .flow { min-height: 120px; flex-basis: 0; }
  .side { flex: 0 1 46%; max-height: 46%; width: 100%; }
  .bar { grid-template-columns: auto minmax(0, 1fr); gap: 8px; }
  .bar > .toolbar-actions { grid-column: 1 / -1; grid-row: auto; }
  .bar > .small { display: none; }
  .embedded .bar { grid-template-columns: minmax(0, 1fr); }
  .embedded .bar > .toolbar-actions { grid-column: 1; }
  .picks { grid-template-columns: repeat(3, minmax(0, 1fr)); }
  .grid { grid-template-columns: repeat(3, minmax(0, 1fr)); }
  .src img { height: 80px; }
  .hint { border-radius: 8px; align-items: flex-start; }
}
</style>
