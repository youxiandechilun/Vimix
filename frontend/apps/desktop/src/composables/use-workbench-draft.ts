import { onScopeDispose, ref, watch, type Ref } from "vue";

interface DraftProject { id: number; draftText: string | null }
interface DraftOptions {
  userId: Readonly<Ref<number | null>>;
  projectId: Readonly<Ref<number | null>>;
  project: Readonly<Ref<DraftProject | null>>;
  saveProjectDraft: (projectId: number, text: string) => Promise<void>;
}
export interface WorkbenchDraftSnapshot {
  readonly userId: number | null;
  readonly projectId: number | null;
  readonly text: string;
}
interface DraftScope { userId: number; projectId: number | null; key: string; edited: boolean; hydrated: boolean }
interface PendingSave { owner: DraftScope; value: string }

// 本机存储不可用时仍跨页面保留；同一项目的请求跨组件实例串行，避免旧保存覆盖新内容。
const memory = new Map<string, string>();
const saves = new Map<string, { value: string; promise: Promise<string | null> }>();
const keyOf = (userId: number, projectId: number | null) =>
  `vimix.workbench.draft.v1.${userId}.${projectId === null ? "new" : `project.${projectId}`}`;

function read(key: string): string | null {
  if (memory.has(key)) return memory.get(key)!;
  try {
    const value = localStorage.getItem(key);
    if (value !== null) memory.set(key, value);
    return value;
  } catch { return null; }
}
function write(key: string, value: string): void {
  memory.set(key, value);
  try { localStorage.setItem(key, value); } catch { /* 内存保留当前草稿，切页仍可恢复。 */ }
}

export function forgetProjectDraft(userId: number, projectId: number): void {
  const key = keyOf(userId, projectId);
  memory.delete(key); saves.delete(key);
  try { localStorage.removeItem(key); } catch { /* 已删除项目不再从内存恢复。 */ }
}

/** 输入即时保留到当前账号/项目；远程同步失败不会清空本地内容。 */
export function useWorkbenchDraft(options: DraftOptions) {
  const text = ref("");
  const syncError = ref<string | null>(null);
  let active: DraftScope | null = null;
  let pending: PendingSave | null = null;
  let timer: ReturnType<typeof setTimeout> | null = null;
  let restoring = false;
  let previouslyBound = false;
  let earlyEdited = false;
  let lastUserId: number | null = null;
  let excludedProject: DraftProject | null = null;
  let disposed = false;

  function queue(save: PendingSave): void {
    const { owner, value } = save;
    if (owner.projectId === null || options.userId.value !== owner.userId) return;
    let request = saves.get(owner.key);
    if (request?.value !== value) {
      const previous = request?.promise ?? Promise.resolve(null);
      const promise = previous.then(async () => {
        // 延时期间可能已退出登录、切换账号、继续输入或发送成功。
        if (options.userId.value !== owner.userId || read(owner.key) !== value) return null;
        try {
          await options.saveProjectDraft(owner.projectId!, value);
          return null;
        } catch (cause) {
          return cause instanceof Error ? cause.message : "草稿暂未同步，内容已保留在本机";
        }
      });
      request = { value, promise };
      saves.set(owner.key, request);
      void promise.finally(() => { if (saves.get(owner.key)?.promise === promise) saves.delete(owner.key); });
    }
    void request.promise.then(error => {
      if (active?.key === owner.key && text.value === value && read(owner.key) === value) syncError.value = error;
    });
  }

  function flush(): void {
    if (timer) clearTimeout(timer);
    timer = null;
    const save = pending;
    pending = null;
    if (save) queue(save);
  }

  function replace(value: string): void {
    restoring = true;
    text.value = value;
    restoring = false;
  }

  function schedule(owner: DraftScope, value: string): void {
    if (owner.projectId === null) return;
    pending = { owner, value };
    if (timer) clearTimeout(timer);
    timer = setTimeout(flush, 800);
  }

  function hydrate(): void {
    const project = options.project.value;
    if (!active || active.projectId === null || project?.id !== active.projectId || project === excludedProject || active.hydrated) return;
    active.hydrated = true;
    const local = read(active.key);
    if (!active.edited && local === null) replace(project.draftText ?? "");
    else if (local !== null && local !== (project.draftText ?? "")) {
      if (saves.get(active.key)?.value === local) queue({ owner: active, value: local });
      else schedule(active, local);
    }
  }

  watch(text, (value) => {
    if (restoring) return;
    if (!active) { earlyEdited = true; return; }
    active.edited = true;
    write(active.key, value);
    schedule(active, value);
  }, { flush: "sync" });

  watch([options.userId, options.projectId], ([userId, projectId]) => {
    flush();
    const early = !previouslyBound && earlyEdited ? text.value : null;
    active = null;
    syncError.value = null;
    if (userId === null) {
      replace("");
      earlyEdited = false;
      return;
    }
    previouslyBound = true;
    if (lastUserId !== null && lastUserId !== userId) excludedProject = options.project.value;
    lastUserId = userId;
    const key = keyOf(userId, projectId);
    const saved = early ?? read(key);
    active = { userId, projectId, key, edited: saved !== null, hydrated: false };
    replace(saved ?? "");
    earlyEdited = false;
    if (early !== null) {
      write(key, early);
      schedule(active, early);
    }
    hydrate();
  }, { immediate: true, flush: "sync" });
  watch(options.project, hydrate, { flush: "sync" });
  onScopeDispose(() => { disposed = true; flush(); });

  function capture(): WorkbenchDraftSnapshot {
    if (active) write(active.key, text.value);
    return { userId: active?.userId ?? null, projectId: active?.projectId ?? null, text: text.value };
  }

  function complete(snapshot: WorkbenchDraftSnapshot): void {
    if (snapshot.userId === null) return;
    const key = keyOf(snapshot.userId, snapshot.projectId);
    // 发起发送的组件可能已卸载；以共享草稿为准，避免清掉新组件中的后续编辑。
    if (read(key) !== snapshot.text) return;
    write(key, "");
    if (pending?.owner.key === key) {
      if (timer) clearTimeout(timer);
      timer = null;
      pending = null;
    }
    if (active?.key === key) { replace(""); active.edited = true; syncError.value = null; }
    // 排在已发出的旧保存之后，确保发送成功后服务端草稿也保持为空。
    queue({ owner: { userId: snapshot.userId, projectId: snapshot.projectId, key, edited: true, hydrated: true }, value: "" });
  }

  function moveToProject(projectId: number): void {
    if (disposed || !active || active.projectId !== null || options.projectId.value !== null
      || options.userId.value !== active.userId || (read(active.key) ?? "") !== text.value) return;
    const target = { ...active, projectId, key: keyOf(active.userId, projectId) };
    write(target.key, text.value);
    write(active.key, "");
    queue({ owner: target, value: text.value });
  }

  return { text, syncError, capture, complete, moveToProject };
}
