<script setup lang="ts">
import { computed, ref } from "vue";
import { useRoute, useRouter } from "vue-router";
import ProjectElementCanvas from "@/components/canvas/ProjectElementCanvas.vue";
import VIcon from "@/components/common/VIcon.vue";

const route = useRoute();
const router = useRouter();
const canvas = ref<InstanceType<typeof ProjectElementCanvas> | null>(null);
const projectId = computed(() => Number(route.params.projectId));
const returnToAnalysis = computed(() => route.query.from === "analysis" && canvas.value?.referenceId != null);
function goBack(): void {
  void router.push(returnToAnalysis.value ? `/references/${canvas.value?.referenceId}/analysis` : `/workbench/${projectId.value}`);
}
</script>

<template>
  <ProjectElementCanvas ref="canvas" :project-id="projectId" @back="goBack" @generated="router.push(`/workbench/${projectId}`)">
    <template #back><button type="button" class="btn ghost sm" @click="goBack"><VIcon name="arrow-left" :size="15" />{{ returnToAnalysis ? "返回分析" : "返回工作台" }}</button></template>
  </ProjectElementCanvas>
</template>
