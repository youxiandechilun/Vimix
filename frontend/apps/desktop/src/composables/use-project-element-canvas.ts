import { computed, onScopeDispose, ref, watch, type Ref } from "vue";
import { assetApi, canvasApi, modelApi, workbenchApi } from "@/api/modules";
import { ApiError, errorMessage, newKey } from "@/api/http";
import { useToast } from "@/stores/toast";
import { ACTION_LABEL, type DragSource } from "@/components/canvas/elementTypes";
import type { Asset, CanvasElementView, CanvasView, ElementAction, ProfileView } from "@/types/content";

interface CanvasOptions {
  projectId: Readonly<Ref<number>>;
  ownerId: Readonly<Ref<number | null>>;
  token: Readonly<Ref<string | null>>;
  refreshKey: Readonly<Ref<string | number | undefined>>;
  onGenerated: () => void;
}
export interface CanvasBinding {
  action: ElementAction;
  assetId?: number | null;
  profileId?: number | null;
  text?: string | null;
}

/** 项目画布的请求与写入具有独立代次；后台刷新保留当前画布，不接受写入前的旧快照。 */
export function useProjectElementCanvas(options: CanvasOptions) {
  const toast = useToast();
  const canvas = ref<CanvasView | null>(null);
  const loading = ref(true);
  const refreshing = ref(false);
  const loadError = ref("");
  const refreshError = ref("");
  const images = ref<Asset[]>([]);
  const audios = ref<Asset[]>([]);
  const profiles = ref<ProfileView[]>([]);
  const busy = ref(false);
  const generating = ref(false);
  const scopeVersion = ref(0);
  const loadedRefreshKey = ref<string | number | undefined>();
  let active = true;
  let readSequence = 0;
  let librarySequence = 0;
  let refreshQueued = false;
  const current = (version: number) => active && version === scopeVersion.value;
  const isCreation = computed(() => canvas.value?.source === "CREATION");
  const views = computed(() => canvas.value?.elements ?? []);
  const writable = computed(() => canvas.value !== null && loadedRefreshKey.value === options.refreshKey.value);
  const graphKey = computed(() => [scopeVersion.value, canvas.value?.source, canvas.value?.referenceId, canvas.value?.analysis?.id].join(":"));
  const actionLabel = (action: ElementAction) => isCreation.value
    ? ({ KEEP: "未设置", REPLACE: "已设置", REMOVE: "不使用" }[action]) : ACTION_LABEL[action];

  async function load(): Promise<void> {
    if (busy.value) { refreshQueued = true; return; }
    const version = scopeVersion.value;
    const sequence = ++readSequence;
    const requestedRefreshKey = options.refreshKey.value;
    const initial = canvas.value === null;
    loading.value = initial;
    refreshing.value = !initial;
    loadError.value = "";
    refreshError.value = "";
    const valid = () => current(version) && sequence === readSequence;
    try {
      const result = await canvasApi.get(options.projectId.value);
      if (valid()) { canvas.value = result; loadedRefreshKey.value = requestedRefreshKey; }
    } catch (cause) {
      if (valid()) {
        if (initial) loadError.value = errorMessage(cause);
        else refreshError.value = errorMessage(cause);
      }
    } finally {
      if (valid()) { loading.value = false; refreshing.value = false; }
    }
  }

  async function loadLibrary(): Promise<void> {
    const version = scopeVersion.value;
    const sequence = ++librarySequence;
    const [img, aud, prof] = await Promise.all([
      assetApi.list("IMAGE", "", 1, 60), assetApi.list("AUDIO", "", 1, 60), assetApi.profiles(),
    ]);
    if (current(version) && sequence === librarySequence) {
      images.value = img.list; audios.value = aud.list; profiles.value = prof;
    }
  }

  watch([options.projectId, options.ownerId, options.token], () => {
    scopeVersion.value++;
    const version = scopeVersion.value;
    readSequence++; librarySequence++; refreshQueued = false;
    canvas.value = null; loadedRefreshKey.value = undefined; loadError.value = ""; refreshError.value = "";
    busy.value = false; generating.value = false;
    images.value = []; audios.value = []; profiles.value = [];
    void load();
    void loadLibrary().catch(cause => { if (current(version)) toast.error(errorMessage(cause)); });
  }, { immediate: true, flush: "sync" });
  watch(options.refreshKey, () => { void load(); });
  onScopeDispose(() => { active = false; scopeVersion.value++; readSequence++; librarySequence++; });

  async function bind(view: CanvasElementView, body: CanvasBinding): Promise<void> {
    if (!writable.value || busy.value) return;
    const version = scopeVersion.value;
    const pid = options.projectId.value;
    // 先使所有旧 GET 失效；写入期间的刷新延后到写入完成，防止旧设置覆盖刚保存的结果。
    readSequence++; refreshing.value = false; refreshError.value = "";
    busy.value = true;
    try {
      const result = await canvasApi.bind(pid, view.element.id, { ...body, expectedRevision: canvas.value?.revision });
      if (!current(version)) return;
      canvas.value = result;
      toast.success(`${view.element.name}：${body.action === "KEEP" ? (isCreation.value ? "已清除设置" : "恢复原样") : actionLabel(body.action)}`);
    } catch (cause) {
      if (current(version)) {
        if (cause instanceof ApiError && cause.code === "VERSION_CONFLICT") refreshError.value = "画布已经在对话或其他窗口中更新，请刷新后再保存。未保存文字仍会保留。";
        toast.error(errorMessage(cause));
      }
    } finally {
      if (current(version)) {
        busy.value = false;
        if (refreshQueued) { refreshQueued = false; void load(); }
      }
    }
  }

  async function dropOn(view: CanvasElementView, source: DragSource): Promise<void> {
    await bind(view, source.kind === "PROFILE" ? { action: "REPLACE", profileId: source.id } : { action: "REPLACE", assetId: source.id });
  }

  async function uploadFor(view: CanvasElementView, kind: "IMAGE" | "AUDIO", file: File): Promise<void> {
    if (!writable.value || busy.value) return;
    const version = scopeVersion.value;
    try {
      busy.value = true;
      const detail = await assetApi.upload(kind, file);
      if (!current(version)) return;
      await loadLibrary();
      if (!current(version)) return;
      busy.value = false;
      await bind(view, { action: "REPLACE", assetId: detail.asset.id });
    } catch (cause) {
      if (current(version)) { busy.value = false; toast.error(errorMessage(cause)); }
    } finally {
      if (current(version) && !busy.value && refreshQueued) { refreshQueued = false; void load(); }
    }
  }

  async function generate(): Promise<void> {
    if (!writable.value || generating.value || busy.value) return;
    const version = scopeVersion.value;
    const pid = options.projectId.value;
    const creation = isCreation.value;
    const source = graphKey.value;
    const refreshKey = options.refreshKey.value;
    const valid = () => current(version) && graphKey.value === source && options.refreshKey.value === refreshKey;
    generating.value = true;
    try {
      const preference = (await modelApi.preferences()).find(pref => pref.kind === "TEXT");
      if (!valid()) return;
      const modelId = preference?.selectedModelId;
      if (modelId == null || !preference?.options.some(model => model.id === modelId && model.priceReady)) {
        toast.error("请在工作台选择可用的文本模型");
        return;
      }
      const changed = views.value.filter(view => view.action !== "KEEP").map(view => `${view.element.id}${view.element.name}`).join("、");
      await workbenchApi.send(pid, {
        text: creation
          ? `按当前项目的元素画布生成创作方案。${changed ? `使用画布中已设置的 ${changed}；` : ""}结合当前会话的创作方向、博主规则和已选资料安排剧情与分镜，先提供方案供用户确认，不直接生成图片或视频。`
          : `按元素画布生成复刻方案：沿用参考视频的镜头节奏，${changed ? `按画布替换 ${changed}` : "画布上没有替换，保持原样复刻"}，其余元素保留。先提供方案供用户确认。`,
        clientMessageId: newKey(), textModelId: modelId, reasoningEffort: preference?.reasoningEffort ?? null, maxPoints: 20,
      });
      // 已受理的任务仍属于这个账号和项目，来源刷新不能使工作台漏掉它。
      if (current(version)) options.onGenerated();
    } catch (cause) {
      if (current(version)) toast.error(errorMessage(cause));
    } finally {
      if (current(version)) generating.value = false;
    }
  }

  return { canvas, loading, refreshing, loadError, refreshError, images, audios, profiles, busy, generating,
    isCreation, views, graphKey, writable, actionLabel, load, bind, dropOn, uploadFor, generate };
}
