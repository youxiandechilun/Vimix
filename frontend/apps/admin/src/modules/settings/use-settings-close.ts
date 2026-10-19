import { onBeforeRouteLeave } from "vue-router";
import { ElMessageBox } from "element-plus";
import { useBeforeUnload } from "@/composables/use-before-unload";

/** 统一保护配置草稿：弹窗关闭、路由离开和浏览器刷新使用同一份脏状态。 */
export function useSettingsClose(snapshot: () => string, isBusy: () => boolean, onClose: () => void | Promise<void>): { close: () => Promise<void> } {
  const original = snapshot();
  const isDirty = (): boolean => snapshot() !== original;
  async function allowDiscard(): Promise<boolean> {
    if (isBusy()) return false;
    if (!isDirty()) return true;
    try {
      await ElMessageBox.confirm("配置尚未保存，继续将丢弃本次修改。", "放弃修改", { confirmButtonText: "放弃修改", cancelButtonText: "继续编辑", type: "warning" });
      return true;
    } catch { return false; }
  }
  useBeforeUnload(() => isDirty() || isBusy());
  onBeforeRouteLeave(async () => {
    if (!await allowDiscard()) return false;
    await onClose();
    return true;
  });
  return { close: async () => { if (await allowDiscard()) await onClose(); } };
}
