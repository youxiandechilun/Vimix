import { computed, onScopeDispose, ref, type Ref } from "vue";
import { ApiError, errorMessage, getToken } from "@/api/http";
import { workbenchApi } from "@/api/modules";

interface ChatActionOptions {
  ownerId: Readonly<Ref<number | null>>;
  routePath: Readonly<Ref<string>>;
  currentProjectId: Readonly<Ref<number>>;
  refresh: () => Promise<void>;
  navigate: (path: string) => Promise<unknown>;
  notify: (message: string, failed: boolean) => void;
}

const forkKeys = new Map<string, string | null>();
const UUID = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
function forkKey(scope: string): string {
  const key = `vimix.chat.fork.v1.${scope}`;
  let value = forkKeys.get(key);
  if (!forkKeys.has(key)) {
    try { const saved = localStorage.getItem(key); if (saved && UUID.test(saved)) value = saved; } catch { /* 内存仍保留重试标识。 */ }
  }
  if (!value) value = crypto.randomUUID();
  forkKeys.set(key, value);
  try { localStorage.setItem(key, value); } catch { /* 当前窗口可使用相同标识重试。 */ }
  return value;
}

function clearForkKey(scope: string): void {
  const key = `vimix.chat.fork.v1.${scope}`;
  forkKeys.set(key, null);
  try { localStorage.removeItem(key); } catch { /* 下一次读取仍以当前窗口内存为准。 */ }
}

/** 归档可幂等重试；分叉在结果未确认时保留 UUID，避免重建同一份对话。 */
export function useChatActions(options: ChatActionOptions) {
  const pending = ref<string[]>([]);
  let active = true;
  const busyIds = computed(() => pending.value.filter(key => key.startsWith(`${options.ownerId.value}:`)).map(key => Number(key.split(":")[1])));
  onScopeDispose(() => { active = false; });

  async function run(id: number, kind: "fork" | "archive"): Promise<void> {
    const owner = options.ownerId.value;
    if (owner === null) return;
    const scope = `${owner}:${id}`;
    if (pending.value.includes(scope)) return;
    const path = options.routePath.value;
    const token = getToken();
    const sameOwner = () => active && options.ownerId.value === owner && getToken() === token;
    const samePage = () => sameOwner() && options.routePath.value === path;
    pending.value = [...pending.value, scope];
    let completed = false;
    try {
      const result = kind === "fork" ? await workbenchApi.fork(id, forkKey(scope)) : await workbenchApi.archive(id, true);
      completed = true;
      if (!sameOwner()) return;
      let refreshFailed = false;
      try { await options.refresh(); } catch { refreshFailed = true; }
      if (!samePage()) return;
      const destination = kind === "fork" ? `/workbench/${result.id}`
        : options.currentProjectId.value === id ? "/workbench/new" : null;
      if (destination) {
        const failure = await options.navigate(destination);
        if (!sameOwner()) return;
        if (failure) { options.notify("操作已完成，页面未切换，请从聊天列表打开", true); return; }
      }
      if (kind === "fork") clearForkKey(scope);
      options.notify(refreshFailed ? "操作已完成，聊天列表刷新失败，请重新进入工作台查看"
        : kind === "fork" ? "已分叉对话" : "已归档，可在设置中恢复", refreshFailed);
    } catch (cause) {
      if (!samePage()) return;
      if (completed) { options.notify("操作已完成，页面暂未打开，请从聊天列表查看", true); return; }
      const uncertain = kind === "fork" && (!(cause instanceof ApiError) || cause.status === 0 || cause.status >= 500 || cause.code === "BAD_RESPONSE");
      options.notify(uncertain ? "分叉结果暂未确认，请重试；重试会沿用本次请求，不会重复创建对话" : errorMessage(cause), true);
    } finally {
      pending.value = pending.value.filter(key => key !== scope);
    }
  }

  return { busyIds, fork: (id: number) => run(id, "fork"), archive: (id: number) => run(id, "archive") };
}
