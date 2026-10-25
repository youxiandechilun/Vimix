import { onBeforeUnmount, ref, watch, type Ref } from "vue";
import { workbenchApi } from "@/api/modules";
import { errorMessage } from "@/api/http";
import type { CandidateView } from "@/types/content";

type Action = "save" | "discard" | "select" | "restore" | "chooseImage";

/** 单张与批量操作共用忙态；切换会话或账号后停止余下写入。 */
export function useCandidateActions(scope: Ref<string>, refresh: () => Promise<void>, notify: (text: string, failed: boolean) => void) {
  const busyIds = ref<number[]>([]);
  let generation = 0;
  let active = true;
  watch(scope, () => { generation++; busyIds.value = []; }, { flush: "sync" });
  onBeforeUnmount(() => { active = false; generation++; });

  async function run(action: Action, candidates: CandidateView[], selected = false): Promise<void> {
    const rows = candidates.filter((c, i) => !busyIds.value.includes(c.id) && candidates.findIndex(x => x.id === c.id) === i);
    if (!rows.length) return;
    const version = generation;
    const current = () => active && version === generation;
    busyIds.value = [...busyIds.value, ...rows.map(c => c.id)];
    let done = 0;
    const failures: string[] = [];
    try {
      for (const c of rows) {
        if (!current()) return;
        try {
          if (action === "save") await workbenchApi.saveCandidate(c.id);
          else if (action === "discard") await workbenchApi.discard(c.id);
          else if (action === "restore") await workbenchApi.restore(c.id);
          else if (action === "chooseImage") await workbenchApi.selectImage(c.id, !c.selectedForVideo);
          else await workbenchApi.selectCandidate(c.id, selected);
          done++;
        } catch (cause) { failures.push(errorMessage(cause)); }
      }
      if (!current()) return;
      await refresh();
      if (!current()) return;
      if (failures.length) notify(`${done ? `已完成 ${done} 项，` : ""}${failures.length} 项未完成：${failures[0]}`, true);
      else if (action === "save") notify("已保存到作品库", false);
      else if (action === "restore") notify(`已找回 ${done} 个结果`, false);
    } catch (cause) { if (current()) notify(errorMessage(cause), true); }
    finally { if (current()) busyIds.value = busyIds.value.filter(id => !rows.some(c => c.id === id)); }
  }
  return { busyIds, run };
}
