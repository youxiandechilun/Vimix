import { ApiError, getToken } from "@/api/http";
import { workbenchApi } from "@/api/modules";
import { forgetProjectDraft } from "@/composables/use-workbench-draft";
import { forgetProjectContext } from "@/composables/use-workbench-pending-context";

export function forgetProjectCache(owner: number, project: number): void {
  forgetProjectDraft(owner, project); forgetProjectContext(owner, project);
  try { localStorage.removeItem(`vimix.chat.fork.v1.${owner}:${project}`); } catch { /* 不恢复已删除的聊天。 */ }
}

/** 只依据当前身份的业务NOT_FOUND清理旧草稿；归档、断网、401和403都不等同删除。 */
export async function clearDeletedProjectCaches(owner: number): Promise<number[]> {
  const token = getToken(), ids = new Set<number>(), removed: number[] = [];
  if (!token) return removed;
  const prefix = `vimix.workbench.draft.v1.${owner}.project.`;
  try {
    for (let i = 0; i < localStorage.length; i++) {
      const key = localStorage.key(i);
      if (key?.startsWith(prefix) && /^[1-9]\d*$/.test(key.slice(prefix.length))) {
        const id = Number(key.slice(prefix.length)); if (Number.isSafeInteger(id)) ids.add(id);
      }
    }
  } catch { return removed; }
  for (const id of ids) {
    if (getToken() !== token) break;
    try { await workbenchApi.get(id); }
    catch (cause) {
      if (getToken() === token && cause instanceof ApiError && cause.status === 404 && cause.code === "NOT_FOUND") {
        forgetProjectCache(owner, id); removed.push(id);
      }
    }
  }
  return removed;
}
