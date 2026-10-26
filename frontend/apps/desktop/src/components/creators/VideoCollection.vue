<script setup lang="ts">
import ContentTransition from "@/components/common/ContentTransition.vue";
import { computed } from "vue";
import { useRoute, useRouter } from "vue-router";
import VideoCard from "./VideoCard.vue";
import AnalysisDeleteDialog from "./AnalysisDeleteDialog.vue";
import { useAnalysisDeletion } from "./use-analysis-deletion";
import { useLibrary } from "@/stores/library";
import { useSession } from "@/stores/session";
import { useToast } from "@/stores/toast";
import type { CollectionLayout } from "@/composables/useCollectionLayout";
import type { ReferenceVideo } from "@/types/content";

defineProps<{ videos: ReferenceVideo[]; selected: Set<number>; layout: CollectionLayout; viewKey?: string }>();
const emit = defineEmits<{ toggle: [id: number]; analysisDeleted: [id: number] }>();
const library = useLibrary();
const router = useRouter();
const route = useRoute();
const session = useSession();
const toast = useToast();
const deletion = useAnalysisDeletion(computed(() => `${session.profile?.id}:${route.fullPath}`), target => {
  toast.success("已删除该视频的分析报告");
  emit("analysisDeleted", target.videoId);
});

function recreate(video: ReferenceVideo): void {
  void router.push({ path: "/workbench/new", query: { reference: String(video.id), ...(video.creatorId ? { creator: String(video.creatorId) } : {}) } });
}
</script>

<template>
  <ContentTransition :view-key="`${layout}:${viewKey ?? ''}`">
    <div class="video-collection" :class="layout">
    <VideoCard v-for="video in videos" :key="video.id" :video="video" :selected="selected.has(video.id)" :layout="layout"
               :avatar-url="library.creator(video.creatorId)?.avatarUrl" @toggle="emit('toggle', video.id)"
               @open="router.push(`/references/${video.id}`)" @recreate="recreate(video)"
               @report="router.push(`/references/${video.id}/analysis`)"
               @delete-report="deletion.open({ videoId: video.id, title: video.title })" />
  </div>
  </ContentTransition>
  <AnalysisDeleteDialog :target="deletion.target.value" :busy="deletion.busy.value" :error="deletion.error.value" @close="deletion.close" @confirm="deletion.confirm" />
</template>

<style scoped>
.video-collection { display: grid; gap: 12px; min-width: 0; container-type: inline-size; padding: 2px; }
.video-collection.cards { grid-template-columns: repeat(auto-fill, minmax(min(100%, 250px), 1fr)); gap: 16px; }
.video-collection.list, .video-collection.compact { grid-template-columns: minmax(0, 1fr); }
.video-collection.compact { gap: 8px; }
</style>
