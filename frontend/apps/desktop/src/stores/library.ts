import { defineStore } from "pinia";
import { ref } from "vue";
import { creatorApi, workApi, workbenchApi } from "@/api/modules";
import type { Creator, Project, WorkGroup } from "@/types/content";

/** 左侧导航所需的博主与创作会话列表（服务端资源的轻量缓存，变更后刷新）。 */
export const useLibrary = defineStore("library", () => {
  const creators = ref<Creator[]>([]);
  const projects = ref<Project[]>([]);
  const loaded = ref(false);
  const workGroups = ref<WorkGroup[]>([]);

  async function refresh(): Promise<void> {
    const [c, p] = await Promise.all([creatorApi.list(), workbenchApi.projects()]);
    creators.value = c;
    projects.value = p;
    loaded.value = true;
  }

  async function refreshWorkGroups(): Promise<void> {
    workGroups.value = await workApi.groups();
  }

  function projectsOf(creatorId: number | null): Project[] {
    return projects.value.filter((p) => p.creatorId === creatorId);
  }

  function creator(id: number | null | undefined): Creator | undefined {
    return creators.value.find((c) => c.id === id);
  }

  return { creators, projects, loaded, workGroups, refresh, refreshWorkGroups, projectsOf, creator };
});
