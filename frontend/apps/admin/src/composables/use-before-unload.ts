import { onMounted, onScopeDispose } from "vue";

/** 浏览器刷新或关闭时保护未保存输入及尚未确认的写入。 */
export function useBeforeUnload(shouldWarn: () => boolean): void {
  const beforeUnload = (event: BeforeUnloadEvent): void => {
    if (!shouldWarn()) return;
    event.preventDefault();
    event.returnValue = "";
  };
  onMounted(() => window.addEventListener("beforeunload", beforeUnload));
  onScopeDispose(() => window.removeEventListener("beforeunload", beforeUnload));
}
