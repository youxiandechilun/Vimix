import { ElMessageBox } from "element-plus";
import { onScopeDispose } from "vue";
import { onBeforeRouteLeave } from "vue-router";
import { useBeforeUnload } from "@/composables/use-before-unload";

export function useEditorClose(isOpen: () => boolean, isBusy: () => boolean, hasChanges: () => boolean, close: () => void) {
  useBeforeUnload(() => isBusy() || isOpen() && hasChanges());
  let isDisposed = false;
  let isConfirming = false;
  let isLeaving = false;
  let closedPromise: Promise<void> | null = null;
  let resolveClosed: (() => void) | null = null;

  function afterClosed(): void {
    const resolve = resolveClosed;
    resolveClosed = null;
    closedPromise = null;
    resolve?.();
  }

  onScopeDispose(() => { isDisposed = true; afterClosed(); });

  async function canClose(): Promise<boolean> {
    if (isBusy() || isConfirming) return false;
    if (!isOpen() || !hasChanges()) return true;
    isConfirming = true;
    try {
      await ElMessageBox.confirm("尚有未发布的修改，关闭后这些修改不会保存。", "放弃修改？", { type: "warning", confirmButtonText: "放弃修改", cancelButtonText: "继续编辑" });
      return true;
    } catch (cause: unknown) {
      if (cause === "cancel" || cause === "close") return false;
      throw cause;
    } finally { isConfirming = false; }
  }

  function closeAndWait(): Promise<void> {
    if (closedPromise) return closedPromise;
    if (isDisposed || !isOpen()) return Promise.resolve();
    const pending = new Promise<void>((resolve) => { resolveClosed = resolve; });
    closedPromise = pending;
    try { close(); }
    catch (cause: unknown) { afterClosed(); throw cause; }
    return pending;
  }

  async function closeEditor(): Promise<void> {
    if (isLeaving || isDisposed) return;
    if (closedPromise) { await closedPromise; return; }
    if (await canClose() && !isDisposed) await closeAndWait();
  }

  onBeforeRouteLeave(async () => {
    if (isLeaving) return false;
    isLeaving = true;
    try {
      if (!await canClose()) return false;
      await closeAndWait();
      return true;
    } finally { isLeaving = false; }
  });
  return { closeEditor, afterClosed };
}
