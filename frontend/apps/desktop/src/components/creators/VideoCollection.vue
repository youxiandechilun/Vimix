<script setup lang="ts">
import ContentTransition from "@/components/common/ContentTransition.vue";
import { useRouter } from "vue-router";
import VideoCard from "./VideoCard.vue";
import { useLibrary } from "@/stores/library";
import type { CollectionLayout } from "@/composables/useCollectionLayout";
import type { ReferenceVideo } from "@/types/content";

defineProps<{ videos: ReferenceVideo[]; selected: Set<number>; layout: CollectionLayout; viewKey?: string }>();
const emit = defineEmits<{ toggle: [id: number] }>();
const library = useLibrary();
const router = useRouter();

function recreate(video: ReferenceVideo): void {
  void router.push({ path: "/workbench/new", query: { reference: String(video.id), ...(video.creatorId ? { creator: String(video.creatorId) } : {}) } });
}
</script>

<template>
  <ContentTransition :view-key="`${layout}:${viewKey ?? ''}`">
    <div class="video-collection" :class="layout">
    <VideoCard v-for="video in videos" :key="video.id" :video="video" :selected="selected.has(video.id)" :layout="layout"
               :avatar-url="library.creator(video.creatorId)?.avatarUrl" @toggle="emit('toggle', video.id)"
               @open="router.push(`/references/${video.id}`)" @recreate="recreate(video)" />
  </div>
  </ContentTransition>
</template>

<style scoped>
.video-collection { display: grid; gap: 12px; min-width: 0; container-type: inline-size; padding: 2px; }
.video-collection.cards { grid-template-columns: repeat(auto-fill, minmax(min(100%, 250px), 1fr)); gap: 16px; }
.video-collection.list, .video-collection.compact { grid-template-columns: minmax(0, 1fr); }
.video-collection.compact { gap: 8px; }
</style>
