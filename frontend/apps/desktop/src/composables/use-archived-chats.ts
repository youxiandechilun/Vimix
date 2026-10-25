import { computed, onActivated, onDeactivated, onScopeDispose, ref, watch, type Ref } from "vue";
import { errorMessage, getToken } from "@/api/http";
import { workbenchApi } from "@/api/modules";
import type { ArchivedChat } from "@/types/content";

interface ArchivedChatOptions {
  ownerId: Readonly<Ref<number | null>>;
  pageSize: Readonly<Ref<number>>;
  refreshLibrary: () => Promise<void>;
  notify: (message: string, failed: boolean) => void;
}

/** 归档列表单独查询；缓存分区返回时刷新，旧账号和过期请求不能覆盖当前结果。 */
export function useArchivedChats(options: ArchivedChatOptions) {
  const chats = ref<ArchivedChat[]>([]);
  const page = ref(1);
  const total = ref(0);
  const loading = ref(false);
  const resolved = ref(false);
  const error = ref<string | null>(null);
  const pending = ref<string[]>([]);
  const busyIds = computed(() => pending.value.filter(key => key.startsWith(`${options.ownerId.value}:`)).map(key => Number(key.split(":")[1])));
  let controller: AbortController | null = null;
  let version = 0;
  let active = true;
  let disposed = false;
  let activatedOnce = false;

  function cancel(): void { version++; controller?.abort(); controller = null; loading.value = false; }

  async function load(): Promise<boolean> {
    const owner = options.ownerId.value;
    if (!active || disposed || owner === null) return false;
    cancel();
    const request = version;
    const token = getToken();
    const current = () => active && !disposed && request === version && owner === options.ownerId.value && token === getToken();
    const abort = new AbortController(); controller = abort;
    loading.value = true;
    error.value = null;
    try {
      const result = await workbenchApi.archived(page.value, options.pageSize.value, abort.signal);
      if (!current()) return false;
      total.value = result.total;
      const last = Math.max(1, Math.ceil(result.total / options.pageSize.value));
      if (page.value > last) { page.value = last; return false; }
      chats.value = result.list;
      resolved.value = true;
      return true;
    } catch (cause) {
      if (current() && !abort.signal.aborted) error.value = errorMessage(cause);
      return false;
    } finally {
      if (current()) loading.value = false;
    }
  }

  watch(options.ownerId, () => {
    cancel(); chats.value = []; total.value = 0; resolved.value = false; error.value = null;
    if (page.value !== 1) page.value = 1;
    else void load();
  }, { immediate: true, flush: "sync" });
  watch(page, () => { void load(); });
  watch(options.pageSize, () => { if (page.value !== 1) page.value = 1; else void load(); });
  onActivated(() => { active = true; if (activatedOnce) void load(); activatedOnce = true; });
  onDeactivated(() => { active = false; cancel(); });
  onScopeDispose(() => { disposed = true; cancel(); });

  async function restore(chat: ArchivedChat): Promise<void> {
    const owner = options.ownerId.value;
    if (owner === null || loading.value || disposed || !active) return;
    const scope = `${owner}:${chat.id}`;
    if (pending.value.includes(scope)) return;
    const token = getToken();
    const sameOwner = () => !disposed && owner === options.ownerId.value && token === getToken();
    pending.value = [...pending.value, scope];
    try {
      await workbenchApi.archive(chat.id, false);
      if (!sameOwner()) return;
      chats.value = chats.value.filter(row => row.id !== chat.id);
      total.value = Math.max(0, total.value - 1);
      let refreshFailed = false;
      try { await options.refreshLibrary(); } catch { refreshFailed = true; }
      if (!sameOwner() || !active) return;
      await load();
      if (sameOwner() && active) options.notify(refreshFailed ? "聊天已恢复，侧栏刷新失败，请重新进入工作台查看" : "聊天已恢复", refreshFailed);
    } catch (cause) {
      if (sameOwner() && active) options.notify(errorMessage(cause), true);
    } finally {
      pending.value = pending.value.filter(key => key !== scope);
    }
  }

  return { chats, page, total, loading, resolved, error, busyIds, load, restore };
}
