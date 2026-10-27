import { workApi } from "@/api/modules";
import { errorMessage, getToken } from "@/api/http";
import { onBeforeUnmount, onDeactivated, ref, watch } from "vue";
import { useRoute } from "vue-router";
import { useSession } from "@/stores/session";
import { useToast } from "@/stores/toast";
import type { Work } from "@/types/content";

/** 作品下载／导出、延长或恢复、移入素材库：作品库、详情与恢复区共用，错误统一转为提示。 */
export function useWorkActions() {
  const session = useSession();
  const toast = useToast();
  const route = useRoute();
  const deletionTarget = ref<Work | null>(null);
  const deleting = ref(false);
  const deletionError = ref("");
  let generation = 0;
  let deletionToken: string | null = null;
  const invalidate = () => { generation++; deletionTarget.value = null; deletionError.value = ""; };
  watch(() => route.fullPath, invalidate);
  onDeactivated(invalidate);
  onBeforeUnmount(invalidate);

  function requestDeletion(work: Work): void {
    if (deleting.value) return;
    deletionToken = getToken();
    deletionError.value = "";
    deletionTarget.value = work;
  }
  function closeDeletion(): void { if (!deleting.value) invalidate(); }
  async function confirmDeletion(): Promise<Work | null> {
    const target = deletionTarget.value;
    if (!target || deleting.value) return null;
    if (deletionToken !== getToken()) { invalidate(); return null; }
    const version = generation, token = deletionToken;
    const current = () => version === generation && token === getToken();
    deleting.value = true;
    deletionError.value = "";
    try {
      await workApi.remove(target.id);
      if (!current()) return null;
      deletionTarget.value = null;
      toast.success("作品已删除");
      window.dispatchEvent(new CustomEvent("vimix:work-deleted", { detail: { workId: target.id } }));
      return target;
    } catch (e) {
      if (current()) deletionError.value = errorMessage(e);
      return null;
    } finally { deleting.value = false; }
  }

  function fileName(work: Work): string {
    const ext = work.workType === "VIDEO" ? ".mp4" : work.workType === "IMAGE" ? ".png" : ".txt";
    return work.title.replace(/[\\/:*?"<>|]/g, "_") + ext;
  }

  async function download(work: Work): Promise<void> {
    try {
      if (work.workType === "TEXT") {
        const url = URL.createObjectURL(new Blob([work.textContent ?? ""], { type: "text/plain;charset=utf-8" }));
        const a = document.createElement("a");
        a.href = url;
        a.download = fileName(work);
        a.click();
        URL.revokeObjectURL(url);
        return;
      }
      const { url } = await workApi.download(work.id);
      if (!url) throw new Error("该作品文件已不可用");
      if (!window.vimixDesktop) {
        window.open(url, "_blank");
        return;
      }
      const result = await window.vimixDesktop.download(url, fileName(work), session.settings?.downloadDir);
      if (result.ok) toast.success(`已导出到 ${result.path}`);
      else if (result.message) toast.error(result.message);
    } catch (e) {
      toast.error(errorMessage(e));
    }
  }

  async function extend(work: Work): Promise<Work | null> {
    try {
      const next = await workApi.extend(work.id);
      toast.success(work.status === "RECOVERABLE" ? "作品已恢复" : next.permanent ? "已按当前会员改为永久保存" : "保留期已延长");
      return next;
    } catch (e) {
      toast.error(errorMessage(e));
      return null;
    }
  }

  async function move(work: Work): Promise<boolean> {
    try {
      await workApi.move(work.id);
      toast.success("已添加到素材库，作品仍保留在作品库");
      return true;
    } catch (e) {
      toast.error(errorMessage(e));
      return false;
    }
  }

  return { download, extend, move, deletionTarget, deleting, deletionError, requestDeletion, closeDeletion, confirmDeletion };
}
