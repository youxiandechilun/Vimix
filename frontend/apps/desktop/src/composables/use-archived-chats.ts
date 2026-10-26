import { computed, onActivated, onDeactivated, onScopeDispose, ref, watch, type Ref } from "vue";
import { errorMessage, getToken } from "@/api/http";
import { workbenchApi } from "@/api/modules";
import { forgetProjectCache } from "@/utils/deleted-project-cache";
import type { ArchivedChat } from "@/types/content";

interface ArchivedChatOptions {
  ownerId: Readonly<Ref<number | null>>;
  pageSize: Readonly<Ref<number>>;
  refreshLibrary: () => Promise<void>;
  notify: (message: string, failed: boolean) => void;
}
interface PendingChatAction { id: number; ownerId: number; chatId: number; type: "restore" | "delete" }
interface DeleteContext { ownerId: number; token: string | null; version: number }

/** 归档列表单独查询；缓存分区返回时刷新，旧账号和过期请求不能覆盖当前结果。 */
export function useArchivedChats(options: ArchivedChatOptions) {
  const chats = ref<ArchivedChat[]>([]);
  const page = ref(1);
  const total = ref(0);
  const loading = ref(false);
  const resolved = ref(false);
  const error = ref<string | null>(null);
  const pending = ref<PendingChatAction[]>([]);
  const ownerActions = computed(() => pending.value.filter(action => action.ownerId === options.ownerId.value));
  const busyIds = computed(() => ownerActions.value.map(action => action.chatId));
  const restoringIds = computed(() => ownerActions.value.filter(action => action.type === "restore").map(action => action.chatId));
  const deleting = computed(() => ownerActions.value.some(action => action.type === "delete"));
  const deleteTarget = ref<ArchivedChat | null>(null);
  const deleteError = ref<string | null>(null);
  let deleteContext: DeleteContext | null = null;
  let controller: AbortController | null = null;
  let version = 0;
  let active = true;
  let disposed = false;
  let activatedOnce = false;
  let actionVersion = 0;
  let actionSequence = 0;

  function cancel(): void { version++; controller?.abort(); controller = null; loading.value = false; }
  function clearDelete(): void { deleteTarget.value = null; deleteError.value = null; deleteContext = null; }
  function resetActions(): void { actionVersion++; pending.value = []; clearDelete(); }
  function dismissDelete(): void { if (!deleting.value) clearDelete(); }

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
    cancel(); resetActions(); chats.value = []; total.value = 0; resolved.value = false; error.value = null;
    if (page.value !== 1) page.value = 1;
    else void load();
  }, { immediate: true, flush: "sync" });
  watch(page, () => { dismissDelete(); void load(); });
  watch(options.pageSize, () => { dismissDelete(); if (page.value !== 1) page.value = 1; else void load(); });
  onActivated(() => { active = true; if (activatedOnce) void load(); activatedOnce = true; });
  onDeactivated(() => { active = false; cancel(); resetActions(); });
  onScopeDispose(() => { disposed = true; cancel(); resetActions(); });

  function beginAction(chat: ArchivedChat, type: PendingChatAction["type"]) {
    const owner = options.ownerId.value;
    if (owner === null || loading.value || disposed || !active || busyIds.value.includes(chat.id)) return null;
    const token = getToken();
    const contextVersion = actionVersion;
    const id = ++actionSequence;
    pending.value = [...pending.value, { id, ownerId: owner, chatId: chat.id, type }];
    return { id, current: () => !disposed && active && contextVersion === actionVersion
      && owner === options.ownerId.value && token === getToken() };
  }

  async function finishAction(chat: ArchivedChat, current: () => boolean, message: string): Promise<void> {
    if (!current()) return;
    chats.value = chats.value.filter(row => row.id !== chat.id);
    total.value = Math.max(0, total.value - 1);
    let refreshFailed = false;
    try { await options.refreshLibrary(); } catch { refreshFailed = true; }
    if (!current()) return;
    await load();
    if (current()) options.notify(refreshFailed ? `${message}，侧栏刷新失败，请重新进入工作台查看` : message, refreshFailed);
  }

  async function restore(chat: ArchivedChat): Promise<void> {
    if (deleteTarget.value !== null) return;
    const action = beginAction(chat, "restore");
    if (!action) return;
    try {
      await workbenchApi.archive(chat.id, false);
      await finishAction(chat, action.current, "聊天已恢复");
    } catch (cause) {
      if (action.current()) options.notify(errorMessage(cause), true);
    } finally {
      pending.value = pending.value.filter(item => item.id !== action.id);
    }
  }

  function requestDelete(chat: ArchivedChat): void {
    const owner = options.ownerId.value;
    if (owner === null || !active || disposed || loading.value || deleting.value || busyIds.value.includes(chat.id)) return;
    if (!chats.value.some(row => row.id === chat.id)) return;
    deleteTarget.value = chat;
    deleteError.value = null;
    deleteContext = { ownerId: owner, token: getToken(), version: actionVersion };
  }

  async function confirmDelete(): Promise<void> {
    const chat = deleteTarget.value;
    const context = deleteContext;
    if (!chat || !context || deleting.value) return;
    if (context.ownerId !== options.ownerId.value || context.token !== getToken() || context.version !== actionVersion) {
      clearDelete();
      return;
    }
    const action = beginAction(chat, "delete");
    if (!action) return;
    deleteError.value = null;
    try {
      await workbenchApi.remove(chat.id);
      if (!action.current()) {
        if (deleteContext === context) clearDelete();
        return;
      }
      clearDelete();
      forgetProjectCache(context.ownerId, chat.id);
      await finishAction(chat, action.current, "聊天已删除");
    } catch (cause) {
      if (action.current()) deleteError.value = errorMessage(cause);
      else if (deleteContext === context) clearDelete();
    } finally {
      pending.value = pending.value.filter(item => item.id !== action.id);
    }
  }

  return { chats, page, total, loading, resolved, error, busyIds, restoringIds, load, restore,
    deleteTarget, deleteError, deleting, requestDelete, dismissDelete, confirmDelete };
}
