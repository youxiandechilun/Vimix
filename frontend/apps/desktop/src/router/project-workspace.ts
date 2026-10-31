import type { RouteLocationNormalized } from "vue-router";

interface WorkspaceLookup {
  token(): string | null;
  project(id: number): Promise<{ project: { id: number; workspace?: string } }>;
}

/** Resolve old or external Studio links against the authenticated project owner. */
export async function studioWorkspaceRedirect(to: Pick<RouteLocationNormalized, "path" | "params">, lookup: WorkspaceLookup) {
  if (!/^\/studio\/\d+$/.test(to.path)) return;
  const id = Number(to.params.projectId), token = lookup.token();
  if (!token || !Number.isSafeInteger(id) || id < 1) return;
  try {
    const detail = await lookup.project(id);
    if (token !== lookup.token()) return false;
    if (detail.project.id === id && detail.project.workspace === "WORKBENCH") return { path: `/workbench/${id}`, replace: true };
  } catch {
    // Keep normal page errors (expired session, missing project, network) authoritative.
    if (token !== lookup.token()) return false;
  }
}
