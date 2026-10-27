import { computed, onBeforeUnmount, ref, watch, type Ref } from "vue";
import { ApiError, errorMessage, getToken, http } from "@/api/http";
import { emptyStudio, readStudio, type StudioDocument } from "@/creation/studio-document";

interface StudioRecord { projectId: number; revision: number; document: unknown; updatedAt: string | null }
interface LocalDraft { baseRevision: number; dirty: boolean; document: StudioDocument }
interface Context {
  owner: number | null; project: number | null; name: string | null; token: string | null;
  edits: number; inFlight: boolean; corrupt: string | null; unreadable: boolean;
}

function checkedRecord(record: StudioRecord, projectId: number): StudioRecord {
  if (!record || record.projectId !== projectId || !Number.isSafeInteger(record.revision) || record.revision < 0)
    throw Error("创作项目响应与当前项目不一致，请重新读取");
  return { ...record, document: readStudio(record.document) };
}

/** Account/project-scoped journal and one revision-checked save loop per context. */
export function useStudioDocument(projectId: Ref<number | null>, ownerId: Ref<number | null>) {
  const document = ref<StudioDocument>(emptyStudio());
  const revision = ref(0), loading = ref(false), saving = ref(false), error = ref("");
  const updatedAt = ref<string | null>(null);
  const dirty = ref(false), ready = ref(false), conflict = ref<StudioRecord | null>(null);
  const status = computed(() => !ownerId.value ? "等待账号加载" : loading.value ? "正在读取" : saving.value ? "正在保存"
    : conflict.value ? "存在版本冲突" : error.value ? localError ? "本机草稿需处理" : "等待同步"
      : dirty.value ? "本机已保存" : projectId.value ? "已同步" : "本机草稿");
  let active: Context | null = null, suppress = false, localError = "";
  let saveTimer: ReturnType<typeof setTimeout> | undefined;
  let activeSave: { context: Context; promise: Promise<boolean> } | null = null;
  const current = (context: Context) => active === context;
  const authenticated = (context: Context) => current(context) && context.token === getToken();

  function journal(archiveCorrupt = false): boolean {
    const context = active; if (!context?.name) return false;
    try {
      const checked = readStudio(document.value);
      if (context.unreadable && context.corrupt === null) {
        if (!archiveCorrupt) return false;
        // A previous getItem may have failed. Re-read before writing, rather than
        // assuming an inaccessible original record did not exist.
        context.corrupt = localStorage.getItem(context.name);
        context.unreadable = false;
      }
      if (context.corrupt !== null) {
        if (!archiveCorrupt) return false;
        // Never silently replace an unreadable draft. Preserve its exact bytes first.
        localStorage.setItem(`${context.name}:unreadable:${Date.now()}:${Math.random().toString(36).slice(2)}`, context.corrupt);
        context.corrupt = null;
        context.unreadable = false;
      }
      localStorage.setItem(context.name, JSON.stringify({ baseRevision: revision.value,
        dirty: dirty.value || context.inFlight, document: checked }));
      if (localError && error.value === localError) error.value = "";
      localError = ""; return true;
    } catch (cause) {
      localError = cause instanceof Error && /创作项目|素材|分镜/u.test(cause.message)
        ? cause.message : "本机存储空间不足或不可用，请导出项目备份后重试";
      error.value = localError; return false;
    }
  }

  function readLocal(context: Context): LocalDraft | null {
    if (!context.name) return null;
    let raw: string | null = null;
    try {
      raw = localStorage.getItem(context.name); if (raw === null) return null;
      const parsed = JSON.parse(raw) as LocalDraft;
      if (!Number.isSafeInteger(parsed.baseRevision) || parsed.baseRevision < 0 || typeof parsed.dirty !== "boolean") throw Error();
      return { baseRevision: parsed.baseRevision, dirty: parsed.dirty, document: readStudio(parsed.document) };
    } catch {
      context.corrupt = raw;
      context.unreadable = true;
      localError = "本机草稿无法读取，原记录已保留；编辑或保存前会先备份原记录";
      error.value = localError; return null;
    }
  }

  function assign(value: StudioDocument): void {
    suppress = true;
    try { document.value = value; } finally { suppress = false; }
  }
  function schedule(delay = 1000): void {
    clearTimeout(saveTimer); const context = active;
    saveTimer = setTimeout(() => { if (active === context) void save(); }, delay);
  }
  function changedAuthentication(context: Context): void {
    if (!current(context)) return;
    context.inFlight = false; dirty.value = true; ready.value = false;
    journal(); error.value = "登录状态已变化，请重新读取项目后再保存";
  }

  async function load(): Promise<void> {
    clearTimeout(saveTimer);
    const id = projectId.value, owner = ownerId.value;
    let anonymous: StudioDocument | null = null;
    if (active?.owner === null && active.project === id && dirty.value) {
      try { anonymous = readStudio(document.value); } catch { /* Invalid anonymous input cannot migrate across an account boundary. */ }
    }
    if (active) journal();
    const context: Context = { owner, project: id, name: owner ? `vimix.studio.v1:${owner}:${id ?? "new"}` : null,
      token: getToken(), edits: 0, inFlight: false, corrupt: null, unreadable: false };
    active = context; activeSave = null; saving.value = false; loading.value = false;
    ready.value = false; error.value = ""; localError = ""; conflict.value = null; dirty.value = false; revision.value = 0; updatedAt.value = null;
    const local = readLocal(context);
    assign(local?.document ?? anonymous ?? emptyStudio()); dirty.value = !!local?.dirty || !!anonymous;
    revision.value = local?.baseRevision ?? 0;
    if (!id || !owner) { ready.value = true; if (anonymous && owner) journal(); return; }
    loading.value = true;
    try {
      const server = checkedRecord(await http.get<StudioRecord>(`/api/v1/projects/${id}/studio`), id);
      if (!current(context)) return;
      if (!authenticated(context)) { changedAuthentication(context); return; }
      updatedAt.value = server.updatedAt;
      // The user may have typed while this GET was in flight.
      if (dirty.value) {
        if (revision.value !== server.revision) conflict.value = server;
      } else {
        assign(readStudio(server.document)); revision.value = server.revision; dirty.value = false;
      }
      ready.value = true;
      if (!conflict.value) journal();
      if (dirty.value && !conflict.value) schedule(1200);
    } catch (cause) { if (current(context)) error.value = errorMessage(cause); }
    finally { if (current(context)) loading.value = false; }
  }

  async function save(): Promise<boolean> {
    const context = active;
    if (!context || !authenticated(context)) { if (context) changedAuthentication(context); return false; }
    if (!journal(true)) return false;
    if (!context.project) return true;
    if (activeSave?.context === context) return activeSave.promise;
    if (!ready.value || conflict.value || !context.owner) return false;
    const id = context.project;
    saving.value = true;
    const operation = { context, promise: Promise.resolve(false) };
    activeSave = operation;
    operation.promise = (async () => {
      while (dirty.value && authenticated(context)) {
        if (!journal()) return false;
        const body = JSON.stringify(readStudio(document.value));
        dirty.value = false; context.inFlight = true;
        try {
          const server = checkedRecord(await http.put<StudioRecord>(`/api/v1/projects/${id}/studio`,
            { expectedRevision: revision.value, document: JSON.parse(body) }), id);
          if (!current(context)) return false;
          if (!authenticated(context)) { changedAuthentication(context); return false; }
          context.inFlight = false;
          revision.value = server.revision; updatedAt.value = server.updatedAt; error.value = ""; journal();
        } catch (cause) {
          if (!current(context)) return false;
          if (!authenticated(context)) { changedAuthentication(context); return false; }
          context.inFlight = false; dirty.value = true; error.value = errorMessage(cause); journal();
          if (cause instanceof ApiError && cause.status === 409) {
            try {
              const server = checkedRecord(await http.get<StudioRecord>(`/api/v1/projects/${id}/studio`), id);
              if (authenticated(context)) conflict.value = server;
            } catch { /* Keep the original base revision until an explicit retry. */ }
          }
          return false;
        }
      }
      return authenticated(context);
    })();
    try { return await operation.promise; }
    finally {
      // An old project's completion cannot clear a newer project's active save.
      if (activeSave === operation) { activeSave = null; if (current(context)) saving.value = false; }
    }
  }

  function resolveConflict(useLocal: boolean): void {
    const server = conflict.value; if (!server) return;
    if (!useLocal) assign(readStudio(server.document));
    revision.value = server.revision; updatedAt.value = server.updatedAt; conflict.value = null; dirty.value = useLocal; error.value = ""; journal(true);
    if (useLocal) schedule(0);
  }
  function replace(value: StudioDocument): void { document.value = readStudio(value); }
  watch(document, () => {
    if (suppress) return;
    if (active) active.edits++;
    dirty.value = true; journal(true); clearTimeout(saveTimer);
    if (ready.value && !conflict.value) schedule();
  }, { deep: true, flush: "sync" });
  watch([projectId, ownerId], () => { void load(); }, { immediate: true, flush: "sync" });
  onBeforeUnmount(() => { journal(); clearTimeout(saveTimer); active = null; activeSave = null; });
  return { document, revision, updatedAt, loading, saving, dirty, ready, error, conflict, status, save, replace, load, resolveConflict };
}
