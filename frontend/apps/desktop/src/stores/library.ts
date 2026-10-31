import { defineStore } from "pinia";
import { ref } from "vue";
import { creatorApi, workApi, workbenchApi } from "@/api/modules";
import { getToken } from "@/api/http";
import type { Creator, Project, WorkGroup } from "@/types/content";

/** 左侧导航所需的博主与创作会话列表（服务端资源的轻量缓存，变更后刷新）。 */
export const useLibrary = defineStore("library", () => {
  const creators = ref<Creator[]>([]);
  const projects = ref<Project[]>([]);
  const studioProjects = ref<Project[]>([]);
  const loaded = ref(false);
  const workGroups = ref<WorkGroup[]>([]);
  let refreshVersion = 0;
  let workRefreshVersion = 0;

  async function refresh(): Promise<void> {
    const version = ++refreshVersion;
    const token = getToken();
    const [c, p, s] = await Promise.all([creatorApi.list(), workbenchApi.projects(), workbenchApi.projects("STUDIO")]);
    if (version !== refreshVersion || token !== getToken()) return;
    creators.value = c;
    projects.value = p.filter(project => project.workspace !== "STUDIO");
    studioProjects.value = s.filter(project => project.workspace !== "WORKBENCH");
    loaded.value = true;
  }

  async function refreshWorkGroups(): Promise<void> {
    const version = ++workRefreshVersion, token = getToken();
    const groups = await workApi.groups();
    if (version === workRefreshVersion && token === getToken()) workGroups.value = groups;
  }

  function reset(): void {
    refreshVersion++; workRefreshVersion++;
    creators.value = []; projects.value = []; studioProjects.value = []; workGroups.value = []; loaded.value = false;
  }

  function projectsOf(creatorId: number | null): Project[] {
    return projects.value.filter((p) => p.creatorId === creatorId && p.workspace !== "STUDIO");
  }

  function creator(id: number | null | undefined): Creator | undefined {
    return creators.value.find((c) => c.id === id);
  }

  return { creators, projects, studioProjects, loaded, workGroups, refresh, refreshWorkGroups, reset, projectsOf, creator };
});
