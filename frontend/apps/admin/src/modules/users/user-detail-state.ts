import { ref } from "vue";

/** 查看状态与路由生命周期分开，权限变化和写入保护都在打开入口校验。 */
export function createUserDetailView(canView: () => boolean) {
  const selectedId = ref<number | null>(null);
  const busy = ref(false);

  function open(id: number): boolean {
    if (busy.value || !canView() || !Number.isSafeInteger(id) || id <= 0) return false;
    selectedId.value = id;
    return true;
  }
  function close(): void {
    if (!busy.value) selectedId.value = null;
  }
  function setBusy(value: boolean): void { busy.value = value; }
  return { selectedId, busy, open, close, setBusy };
}
