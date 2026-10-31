import { computed, onScopeDispose, ref, watch, type Ref } from "vue";
import { assetApi, canvasApi, modelApi, workbenchApi } from "@/api/modules";
import { ApiError, errorMessage, newKey } from "@/api/http";
import { useToast } from "@/stores/toast";
import { ACTION_LABEL, type DragSource } from "@/components/canvas/elementTypes";
import { generationGuardText, latestAudioRepairTask, planBlockingTask } from "@/utils/generation-guard";
import { latestPlanRecovery, type PlanRecovery } from "@/utils/plan-recovery";
import { readWorkflow, saveWorkflow } from "@/utils/workbench-workflow-storage";
import type { Asset, CanvasElementDraft, CanvasElementView, CanvasView, ElementAction, ProfileView, TaskView } from "@/types/content";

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
  expectedRevision?: string;
}
interface QuickSubmission {
  revision: string | undefined;
  baselineMessageId: number;
  accepted: boolean;
  rejected?: boolean;
  taskId: number | null;
  body: Parameters<typeof workbenchApi.send>[1];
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
  const blockingTask = ref<TaskView | null>(null);
  const repairTask = ref<TaskView | null>(null);
  const writeError = ref("");
  const taskStateError = ref("");
  const generationDialogOpen = ref(false);
  const generationError = ref("");
  const accepted = ref(false);
  const lastPlanResume = ref(false);
  const generationPreview = ref<{ version: number; source: string; refreshKey: string | number | undefined;
    canvasRevision: string | undefined; modelName: string; recovery: PlanRecovery | null; body: Parameters<typeof workbenchApi.send>[1] } | null>(null);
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
  const editBlockedReason = computed(() => busy.value ? "画布正在保存，请稍候再操作。" : !canvas.value ? "画布尚未载入，请重新加载。"
    : !writable.value ? refreshing.value ? "正在同步最新画布，完成后即可编辑。" : "当前画布尚未同步，请重新加载后再编辑。" : "");
  const graphKey = computed(() => [scopeVersion.value, canvas.value?.source, canvas.value?.referenceId, canvas.value?.analysis?.id].join(":"));
  const generationBlocked = computed(() => blockingTask.value ? generationGuardText(blockingTask.value) : accepted.value ? "方案任务已提交，请查看会话中的执行进度。" : taskStateError.value);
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
      const [result, tasks] = await Promise.allSettled([canvasApi.get(options.projectId.value), workbenchApi.messages(options.projectId.value)]);
      if (!valid()) return;
      if (tasks.status === "fulfilled") {
        blockingTask.value = planBlockingTask(tasks.value); repairTask.value = latestAudioRepairTask(tasks.value); taskStateError.value = ""; accepted.value = false;
        const owner = options.ownerId.value;
        if (owner !== null) {
          const saved = readWorkflow<QuickSubmission>("quick-plan", owner, options.projectId.value);
          const known = saved && tasks.value.findLast(message => message.id > saved.baselineMessageId && (message.kind === "OUTLINE"
            || message.chatTask?.steps?.some(step => step.stepType === "PLAN_OUTLINE")));
          if (saved && !saved.accepted && known) {
            saved.accepted = true; saved.taskId = known.chatTask?.id ?? null; saveWorkflow("quick-plan", owner, options.projectId.value, saved);
          }
        }
      }
      else taskStateError.value = "任务状态暂时无法读取，请刷新后再生成方案。";
      if (result.status === "rejected") throw result.reason;
      canvas.value = result.value; loadedRefreshKey.value = requestedRefreshKey;
      writeError.value = "";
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
    blockingTask.value = null; taskStateError.value = ""; accepted.value = false;
    repairTask.value = null; writeError.value = "";
    generationPreview.value = null; generationDialogOpen.value = false; generationError.value = "";
    images.value = []; audios.value = []; profiles.value = [];
    void load();
    void loadLibrary().catch(cause => { if (current(version)) toast.error(errorMessage(cause)); });
  }, { immediate: true, flush: "sync" });
  watch(options.refreshKey, () => { void load(); });
  onScopeDispose(() => { active = false; scopeVersion.value++; readSequence++; librarySequence++; });

  function checkWrite(): boolean {
    if (editBlockedReason.value) { writeError.value = editBlockedReason.value; toast.error(writeError.value); return false; }
    writeError.value = ""; return true;
  }

  async function bind(view: CanvasElementView, body: CanvasBinding): Promise<boolean> {
    if (!checkWrite()) return false;
    const version = scopeVersion.value;
    const pid = options.projectId.value;
    // 先使所有旧 GET 失效；写入期间的刷新延后到写入完成，防止旧设置覆盖刚保存的结果。
    readSequence++; refreshing.value = false; refreshError.value = "";
    busy.value = true;
    try {
      const result = await canvasApi.bind(pid, view.element.id, { ...body, expectedRevision: body.expectedRevision ?? canvas.value?.revision });
      if (!current(version)) return false;
      canvas.value = result; writeError.value = "";
      toast.success(`${view.element.name}：${body.action === "REMOVE" ? "已从当前画布移除" : body.action === "KEEP" ? "已恢复原元素" : actionLabel(body.action)}`);
      return true;
    } catch (cause) {
      if (current(version)) {
        if (cause instanceof ApiError && cause.code === "VERSION_CONFLICT") refreshError.value = "画布已经在对话或其他窗口中更新，请刷新后再保存。未保存文字仍会保留。";
        writeError.value = errorMessage(cause); toast.error(writeError.value);
      }
      return false;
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

  async function saveElement(draft: CanvasElementDraft, expectedRevision: string): Promise<boolean> {
    if (!checkWrite()) return false;
    if (!isCreation.value) { writeError.value = "参考视频元素请在详情中替换或移除。"; toast.error(writeError.value); return false; }
    if (canvas.value?.revision !== expectedRevision) {
      toast.error("画布已更新，请关闭编辑后重新打开，核对最新内容再保存。"); return false;
    }
    const version = scopeVersion.value;
    readSequence++; refreshing.value = false; refreshError.value = ""; busy.value = true;
    try {
      const result = await canvasApi.saveElements(options.projectId.value, { expectedRevision, elements: [draft] });
      if (!current(version)) return false;
      canvas.value = result; writeError.value = ""; toast.success(`${draft.name}已保存`); return true;
    } catch (cause) {
      if (current(version)) {
        if (cause instanceof ApiError && cause.code === "VERSION_CONFLICT") refreshError.value = "画布已更新，请刷新后重新编辑；当前未保存内容仍保留。";
        toast.error(errorMessage(cause));
      }
      return false;
    } finally {
      if (current(version)) { busy.value = false; if (refreshQueued) { refreshQueued = false; void load(); } }
    }
  }

  async function uploadFor(view: CanvasElementView, kind: "IMAGE" | "AUDIO", file: File): Promise<void> {
    if (!checkWrite()) return;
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

  async function prepareGenerate(resume = false): Promise<void> {
    if (generating.value) { toast.error("方案请求正在核实，请稍候。" ); return; }
    if (!checkWrite()) return;
    lastPlanResume.value = resume;
    const version = scopeVersion.value;
    const pid = options.projectId.value;
    const creation = isCreation.value;
    const source = graphKey.value;
    const refreshKey = options.refreshKey.value;
    const valid = () => current(version) && graphKey.value === source && options.refreshKey.value === refreshKey;
    generating.value = true;
    try {
      const [messages, preferences] = await Promise.all([workbenchApi.messages(pid), modelApi.preferences()]);
      if (!valid()) return;
      blockingTask.value = planBlockingTask(messages); repairTask.value = latestAudioRepairTask(messages); taskStateError.value = "";
      if (blockingTask.value) { toast.error(generationGuardText(blockingTask.value)); return; }
      if (accepted.value) return;
      // 关闭后重试保留原提交对象与请求键，避免不确定的网络结果变成第二次收费请求。
      if (resume && generationPreview.value?.version === version && generationPreview.value.source === source && generationPreview.value.refreshKey === refreshKey && generationPreview.value.canvasRevision === canvas.value?.revision) {
        generationDialogOpen.value = true; return;
      }
      const preference = preferences.find(pref => pref.kind === "TEXT");
      const modelId = preference?.selectedModelId;
      if (modelId == null || !preference?.options.some(model => model.id === modelId && model.priceReady)) {
        toast.error("请在工作台选择可用的文本模型");
        return;
      }
      const changed = views.value.filter(view => view.action === "REPLACE").map(view => `${view.element.id}${view.element.name}`).join("、");
      const removed = views.value.filter(view => view.action === "REMOVE").map(view => `${view.element.id}${view.element.name}`).join("、");
      const recovery = resume ? latestPlanRecovery(messages) : null;
      const body: Parameters<typeof workbenchApi.send>[1] = {
        text: creation
          ? `按当前项目的元素画布生成创作方案。${changed ? `使用画布中已设置的 ${changed}；` : ""}结合当前会话的创作方向、博主规则和已选资料安排剧情与分镜，先提供方案供用户确认，不直接生成图片或视频。`
          : `按元素画布生成复刻方案：沿用参考视频的镜头节奏，${changed ? `按画布替换 ${changed}` : removed ? "按当前画布的移除设置安排内容" : "画布上没有替换，保持原样复刻"}，其余元素保留。先提供方案供用户确认。`,
        clientMessageId: newKey(), textModelId: modelId, reasoningEffort: preference?.reasoningEffort ?? null, maxPoints: 20, intent: recovery ? "CANVAS_PLAN" : "QUICK_PLAN",
      };
      body.text += recovery ? "复用当前项目来源和本会话已确认的修改、过渡与声音处理，不重复询问已经确认的选择。补全逐镜画面、动作、原句、字幕、生成方式和声音策略，并保存为可编辑方案。独立音轨为空不阻塞方案保存；依据已确认需求安排视频原生对白、待生成的独立配音或无声镜头。"
        : "复用当前项目来源与已确认替换，快速保存总体文字方案：故事走向、主要段落与时长、人物场景和商品的替换策略。此阶段不展开详细分镜，不生成图片或视频；用户点击生成视频后再由系统细化分镜与声音安排。";
      if (removed) body.text += `\n当前画布已移除 ${removed}，之后的新方案不再使用这些元素。`;
      if (recovery?.savedShots) body.text += `\n服务端已保存的方案进度：${recovery.description}继续时不重写已保存镜头，保留其编号、素材绑定和已确认设定。`;
      if (!recovery) {
        const owner = options.ownerId.value;
        if (owner === null) throw Error("请先登录后生成总体方案");
        const saved = readWorkflow<QuickSubmission>("quick-plan", owner, pid);
        let submission: QuickSubmission;
        if (saved && !saved.accepted && !saved.rejected && saved.body?.intent === "QUICK_PLAN" && saved.body.clientMessageId) {
          if (saved.revision !== canvas.value?.revision) throw Error("上一次方案请求尚未确认，画布已有变化；请先在聊天中核实原任务，再生成新方案。");
          submission = saved;
        } else submission = { revision: canvas.value?.revision, baselineMessageId: Math.max(0, ...messages.map(message => message.id)),
          accepted: false, taskId: null, body };
        saveWorkflow("quick-plan", owner, pid, submission);
        const result = await workbenchApi.send(pid, submission.body);
        if (!current(version)) return;
        submission.accepted = true;
        submission.taskId = result?.findLast(message => message.chatTask)?.chatTask?.id ?? null;
        saveWorkflow("quick-plan", owner, pid, submission);
        blockingTask.value = planBlockingTask(result ?? []); accepted.value = true; generationError.value = "";
        options.onGenerated(); return;
      }
      generationPreview.value = { version, source, refreshKey, canvasRevision: canvas.value?.revision,
        modelName: preference.options.find(model => model.id === modelId)?.displayName ?? "已选文本模型", recovery, body };
      generationError.value = ""; generationDialogOpen.value = true;
    } catch (cause) {
      if (current(version)) {
        const owner = options.ownerId.value;
        if (owner !== null && cause instanceof ApiError && cause.status >= 400 && cause.status < 500) {
          const saved = readWorkflow<QuickSubmission>("quick-plan", owner, pid);
          if (saved && !saved.accepted) { saved.rejected = true; saveWorkflow("quick-plan", owner, pid, saved); }
        }
        generationError.value = errorMessage(cause); toast.error(generationError.value);
      }
    } finally { if (current(version)) generating.value = false; }
  }

  /** 会话中的方案恢复与画布按钮共享同一预览、授权和请求键。 */
  async function preparePlan(resume = false): Promise<void> {
    if (generating.value || busy.value) return;
    const version = scopeVersion.value;
    await load();
    if (current(version) && writable.value && !loadError.value && !refreshError.value) await prepareGenerate(resume);
  }
  const retryPrepareGenerate = () => prepareGenerate(lastPlanResume.value);

  async function generate(): Promise<void> {
    const preview = generationPreview.value;
    if (!generationDialogOpen.value || !preview || generating.value || busy.value || !writable.value) return;
    const version = scopeVersion.value;
    const valid = () => current(version) && preview.version === version && preview.source === graphKey.value && preview.refreshKey === options.refreshKey.value && preview.canvasRevision === canvas.value?.revision;
    if (!valid()) { generationError.value = "画布已更新，请关闭并重新核对方案生成请求。"; return; }
    generating.value = true; generationError.value = "";
    try {
      const messages = await workbenchApi.messages(options.projectId.value);
      if (!valid()) return;
      blockingTask.value = planBlockingTask(messages); repairTask.value = latestAudioRepairTask(messages);
      if (blockingTask.value) { generationError.value = generationGuardText(blockingTask.value); return; }
      const result = await workbenchApi.send(options.projectId.value, preview.body);
      // 已受理的任务仍属于这个账号和项目，来源刷新不能使工作台漏掉它。
      if (current(version)) {
        blockingTask.value = planBlockingTask(result ?? []); accepted.value = true;
        generationPreview.value = null; generationDialogOpen.value = false;
        options.onGenerated();
      }
    } catch (cause) {
      if (current(version)) {
        generationError.value = errorMessage(cause);
        if (cause instanceof ApiError && cause.status >= 400 && cause.status < 500) {
          generationPreview.value = null; generationDialogOpen.value = false;
          toast.error(generationError.value);
        }
      }
    } finally {
      if (current(version)) generating.value = false;
    }
  }

  return { canvas, loading, refreshing, loadError, refreshError, images, audios, profiles, busy, generating,
    blockingTask, repairTask, editBlockedReason, writeError, generationBlocked, generationDialogOpen, generationPreview, generationError, prepareGenerate, preparePlan, retryPrepareGenerate,
    isCreation, views, graphKey, writable, actionLabel, load, bind, saveElement, dropOn, uploadFor, generate };
}
