import { computed, onScopeDispose, ref, watch, type Ref } from "vue";
import { assetApi, modelApi, workbenchApi } from "@/api/modules";
import { useSession } from "@/stores/session";
import type { KindPreference } from "@/types/api";
import type { Asset, ContextEstimate, MessageView, ProjectDetail, Selection } from "@/types/content";
import { useWorkbenchStream } from "./use-workbench-stream";
import { creativeApi } from "@/api/creative";
import type { ImageDesign } from "@/types/creative";

/** 会话快照与临时流分离，账号/项目/页面切换后取消读取并忽略旧响应。 */
export function useWorkbench(projectId: Ref<number | null>, ownerId?: Ref<number | null>) {
  const session = ownerId ? null : useSession();
  const identity = ownerId ?? computed(() => session?.profile?.id ?? null);
  const detail = ref<ProjectDetail | null>(null);
  const snapshots = ref<MessageView[]>([]);
  const estimate = ref<ContextEstimate | null>(null);
  const textPref = ref<KindPreference | null>(null);
  const selectedAssets = ref<Asset[]>([]);
  const designs = ref<ImageDesign[]>([]);
  const loading = ref(false);
  let timer: ReturnType<typeof setTimeout> | null = null;
  let messagesController: AbortController | null = null;
  let contextController = new AbortController();
  let generation = 0;
  let messageVersion = 0;
  let modelVersion = 0;
  let detailVersion = 0;
  let estimateVersion = 0;
  let assetsVersion = 0;
  let designsVersion = 0;
  let active = true;

  const running = computed(() => snapshots.value.some(message => message.status === "RUNNING" || message.chatTask?.status === "UNKNOWN"
    || (message.task && (message.task.recoveryInProgress || ["QUEUED", "RUNNING", "CANCEL_REQUESTED"].includes(message.task.status)))));
  const { messages } = useWorkbenchStream(projectId, identity, snapshots, refreshMessages, async () => {
    await Promise.all([refreshDetail(), refreshEstimate()]);
  });
  const current = (expected: number): boolean => active && expected === generation && identity.value !== null;

  async function loadModels(): Promise<void> {
    const expected = generation; const request = ++modelVersion;
    const prefs = await modelApi.preferences(contextController.signal);
    if (current(expected) && request === modelVersion) textPref.value = prefs.find(pref => pref.kind === "TEXT") ?? null;
  }

  async function selectTextModel(modelId: number | null, reasoningEffort: string | null): Promise<void> {
    const expected = generation; const request = ++modelVersion;
    const preference = await modelApi.update("TEXT", modelId, reasoningEffort);
    if (!current(expected) || request !== modelVersion) return;
    textPref.value = preference;
    await refreshEstimate();
  }

  async function refreshSelectedAssets(): Promise<void> {
    const expected = generation; const request = ++assetsVersion;
    const ids = (detail.value?.selections ?? []).filter(selection => selection.itemType === "ASSET").map(selection => selection.itemId);
    if (!ids.length) { selectedAssets.value = []; return; }
    const all = await Promise.all(ids.map(id => assetApi.get(id).then(value => value.asset).catch(() => null)));
    if (current(expected) && request === assetsVersion) selectedAssets.value = all.filter((asset): asset is Asset => asset !== null);
  }

  async function refreshMessages(): Promise<void> {
    const id = projectId.value;
    if (id === null || identity.value === null || !active) return;
    messagesController?.abort();
    const controller = new AbortController(); messagesController = controller;
    const expected = generation; const request = ++messageVersion;
    try {
      const result = await workbenchApi.messages(id, controller.signal);
      if (current(expected) && request === messageVersion && !controller.signal.aborted) snapshots.value = result;
    } catch { /* 读取失败保留快照，下一轮只重读GET。 */ }
    if (current(expected) && request === messageVersion) schedule();
  }

  function schedule(): void {
    if (timer) clearTimeout(timer);
    timer = active && running.value ? setTimeout(() => { void refreshMessages(); }, 2_000) : null;
  }

  async function refreshDetail(): Promise<void> {
    const id = projectId.value;
    if (id === null || identity.value === null || !active) return;
    const expected = generation; const request = ++detailVersion;
    const result = await workbenchApi.get(id, contextController.signal);
    if (!current(expected) || request !== detailVersion) return;
    detail.value = result;
    await Promise.all([refreshSelectedAssets(), refreshDesigns()]);
  }

  async function refreshDesigns(): Promise<void> {
    const id = projectId.value; if (id === null || identity.value === null || !active) return;
    const expected = generation; const request = ++designsVersion;
    try { const result = await creativeApi.designs(id, contextController.signal); if (current(expected) && request === designsVersion) designs.value = result; }
    catch { /* 设计后台刷新失败时保留已有设计；原消息仍可查看生成方案。 */ }
  }

  async function applySelections(id: number, selections: Selection[]): Promise<void> {
    if (id !== projectId.value || !detail.value || identity.value === null) return;
    detailVersion++;
    detail.value = { ...detail.value, selections,
      project: { ...detail.value.project, ruleVersionId: selections.find(row => row.itemType === "RULE")?.itemId ?? null,
        referenceVideoId: selections.some(row => row.itemType === "REFERENCE" && row.itemId === detail.value?.project.referenceVideoId)
          ? detail.value.project.referenceVideoId : null } };
    await refreshSelectedAssets();
  }

  async function refreshEstimate(): Promise<void> {
    const id = projectId.value;
    if (id === null || identity.value === null || !active) { estimate.value = null; return; }
    const expected = generation; const request = ++estimateVersion;
    const result = await workbenchApi.context(id, contextController.signal).catch(() => null);
    if (current(expected) && request === estimateVersion) estimate.value = result;
  }

  async function load(): Promise<void> {
    const expected = generation;
    if (!current(expected)) return;
    loading.value = true;
    try {
      await Promise.all([loadModels(), refreshDetail(), refreshMessages(), refreshEstimate()]);
    } catch { /* 保留已有快照，手动返回或后台GET可继续读取。 */ }
    finally { if (current(expected)) loading.value = false; }
  }

  watch([projectId, identity], () => {
    generation++;
    contextController.abort(); contextController = new AbortController();
    messagesController?.abort();
    if (timer) clearTimeout(timer);
    timer = null;
    detail.value = null; snapshots.value = []; selectedAssets.value = []; designs.value = []; estimate.value = null; textPref.value = null; loading.value = false;
    void load();
  }, { immediate: true, flush: "sync" });
  watch(running, schedule);
  onScopeDispose(() => {
    active = false; generation++;
    if (timer) clearTimeout(timer);
    contextController.abort(); messagesController?.abort();
  });

  return { detail, messages, estimate, textPref, selectedAssets, designs, loading, running, load, refreshDetail, refreshMessages, refreshDesigns,
    refreshEstimate, refreshSelectedAssets, selectTextModel, applySelections };
}
