import { workApi } from "@/api/modules";
import { errorMessage } from "@/api/http";
import { useSession } from "@/stores/session";
import { useToast } from "@/stores/toast";
import type { Work } from "@/types/content";

/** 作品下载／导出、延长或恢复、移入素材库：作品库、详情与恢复区共用，错误统一转为提示。 */
export function useWorkActions() {
  const session = useSession();
  const toast = useToast();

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
      toast.success("已移入素材库，永久保留");
      return true;
    } catch (e) {
      toast.error(errorMessage(e));
      return false;
    }
  }

  return { download, extend, move };
}
