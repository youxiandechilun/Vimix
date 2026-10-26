<script setup lang="ts">
import { computed, onBeforeUnmount, ref } from "vue";
import { useRoute, useRouter } from "vue-router";
import ProjectElementCanvas from "@/components/canvas/ProjectElementCanvas.vue";
import VIcon from "@/components/common/VIcon.vue";
import ModalDialog from "@/components/common/ModalDialog.vue";
import ProjectAudioPanel from "@/components/creation/ProjectAudioPanel.vue";
import ConfirmGenerateDialog from "@/components/workbench/ConfirmGenerateDialog.vue";
import type { ComposerReference, ImageDesign, ImageDesignReanalysis } from "@/types/creative";
import { useSession } from "@/stores/session";
import type { CandidateView } from "@/types/content";
import { prepareImageDesignReferences, resolveImageDesignReference } from "@/composables/image-design-handoff";
import { errorMessage, getToken } from "@/api/http";
import { useToast } from "@/stores/toast";

const route = useRoute();
const router = useRouter();
const session = useSession();
const toast = useToast();
let active = true;
onBeforeUnmount(() => { active = false; });
const preparing = ref(false);
const canvas = ref<InstanceType<typeof ProjectElementCanvas> | null>(null);
const projectId = computed(() => Number(route.params.projectId));
const confirmPlanId = ref<number | null>(null);
const audioOpen = ref(false);
const audioDirty = ref(false);
const audioCandidate = ref<CandidateView | null>(null);
const closeAudioConfirm = ref(false);
function openChat(reference?: ComposerReference, text?: string): void { void router.push({ path: `/workbench/${projectId.value}`, query: { refOwner: String(session.profile?.id ?? ''), ...(reference ? { refType: reference.type, refId: String(reference.id), refLabel: reference.label } : {}), ...(text ? { draftHint: text } : {}) } }); }
function addAudio(candidate: CandidateView): void { audioCandidate.value = candidate; audioOpen.value = true; }
async function referenceDesign(design: ImageDesign): Promise<void> {
  const path = route.fullPath; const owner = session.profile?.id; const token = getToken();
  const current = () => active && path === route.fullPath && owner === session.profile?.id && token === getToken();
  try { const reference = await resolveImageDesignReference(projectId.value, design, current); if (current()) openChat(reference, `请调整这版图片设计「${design.title}」：`); }
  catch (cause) { if (current()) toast.error(errorMessage(cause)); }
}
async function reanalyzeDesign(request: ImageDesignReanalysis): Promise<void> {
  if (preparing.value) return;
  const path = route.fullPath; const owner = session.profile?.id; const token = getToken(); const id = projectId.value;
  const current = () => active && route.fullPath === path && owner === session.profile?.id && token === getToken();
  preparing.value = true;
  try { await prepareImageDesignReferences(id, request.sourceAssetIds, current); if (current()) await router.push({ path: `/workbench/${id}`, query: { refOwner: String(owner ?? ""), refAssets: request.sourceAssetIds.join(","), draftHint: request.text } }); }
  catch (cause) { if (current()) toast.error(errorMessage(cause)); }
  finally { if (current()) preparing.value = false; }
}
const returnToAnalysis = computed(() => route.query.from === "analysis" && canvas.value?.referenceId != null);
function goBack(): void {
  void router.push(returnToAnalysis.value ? `/references/${canvas.value?.referenceId}/analysis` : `/workbench/${projectId.value}`);
}
</script>

<template>
  <ProjectElementCanvas ref="canvas" :project-id="projectId" @view-task="router.push({ path: `/workbench/${projectId}`, query: { task: String($event) } })" @back="goBack" @generated="router.push(`/workbench/${projectId}`)" @reference="openChat($event)" @candidate="openChat({ type: 'CANDIDATE', id: $event.id, label: $event.title, previewUrl: null })" @copy="openChat(undefined, $event.content)" @modify="openChat({ type: 'CANDIDATE', id: $event.id, label: $event.title, previewUrl: null }, '请修改这张图片：')" @audio="audioCandidate = null; audioOpen = true" @add-audio="addAudio" @generate-design="confirmPlanId = $event" @reanalyze="reanalyzeDesign" @reference-design="referenceDesign">
    <template #back><button type="button" class="btn ghost sm" @click="goBack"><VIcon name="arrow-left" :size="15" />{{ returnToAnalysis ? "返回分析" : "返回工作台" }}</button></template>
  </ProjectElementCanvas>
  <ConfirmGenerateDialog :open="confirmPlanId !== null" :plan-id="confirmPlanId" @close="confirmPlanId = null" @confirmed="openChat()" />
  <ModalDialog :open="audioOpen" title="声音与口播" :width="760" @close="audioDirty ? closeAudioConfirm = true : audioOpen = false"><ProjectAudioPanel :project-id="projectId" :initial-candidate="audioCandidate" :candidates="audioCandidate ? [audioCandidate] : []" @dirty="audioDirty = $event" @submitted="openChat()" /></ModalDialog>
  <ModalDialog :open="closeAudioConfirm" title="关闭声音编排" @close="closeAudioConfirm = false"><p>声音编排还有未保存的调整，是否放弃这些调整？</p><template #footer><button type="button" class="btn" @click="closeAudioConfirm = false">继续编辑</button><button type="button" class="btn danger" @click="closeAudioConfirm = false; audioOpen = false; audioDirty = false">放弃并关闭</button></template></ModalDialog>
</template>
