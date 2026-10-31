import { computed, onScopeDispose, ref, watch, type Ref } from "vue";
import { ApiError, errorMessage, getToken, newKey } from "@/api/http";
import { workbenchApi } from "@/api/modules";
import type { MessageView, QuickOutline } from "@/types/content";
import { planBlockingTask } from "@/utils/generation-guard";
import { readWorkflow, saveWorkflow } from "@/utils/workbench-workflow-storage";

type Body = Parameters<typeof workbenchApi.prepareOutlineVideo>[1];
interface Preparation {
  outlineId: number;
  body: Body;
  taskId: number | null;
  status: QuickOutline["detailStatus"] | "PENDING";
  uncertain: boolean;
  reviewedPlanId: number | null;
}
interface Options {
  ownerId: Readonly<Ref<number | null>>;
  projectId: Readonly<Ref<number | null>>;
  messages: Readonly<Ref<MessageView[]>>;
  model: Readonly<Ref<{ textModelId: number | null; reasoningEffort: string | null; ready: boolean }>>;
  refresh: () => Promise<void>;
  openConfirmation: (planId: number) => void;
  viewTask: (taskId: number) => void;
  notify: (message: string) => void;
}

/** Preparing detailed shots is a recoverable text task. Media generation still requires the existing exact quote. */
export function useOutlineVideoPreparation(options: Options) {
  const preparation = ref<Preparation | null>(null);
  const outlines = ref(new Map<number, QuickOutline>());
  const busy = ref(false);
  const error = ref("");
  let version = 0, active = true;
  let timer: ReturnType<typeof setTimeout> | null = null;
  let controller: AbortController | null = null;
  const messages = computed(() => options.messages.value.map(message => message.outline && outlines.value.has(message.outline.id)
    ? { ...message, outline: outlines.value.get(message.outline.id)! } : message));
  const activeOutlineId = computed(() => preparation.value?.outlineId ?? null);
  const preparingOutlineId = computed(() => busy.value || preparation.value?.status === "RUNNING" ? activeOutlineId.value : null);
  function persist(): void {
    if (options.ownerId.value !== null && options.projectId.value !== null && preparation.value)
      saveWorkflow("outline-video", options.ownerId.value, options.projectId.value, preparation.value);
  }
  function scope() {
    const expected = version, owner = options.ownerId.value, project = options.projectId.value, token = getToken();
    return { owner, project, current: () => active && version === expected && owner === options.ownerId.value && project === options.projectId.value && token === getToken() };
  }
  function schedule(): void {
    if (timer) clearTimeout(timer);
    timer = setTimeout(() => { timer = null; void refreshState(); }, 2000);
  }
  async function accept(outline: QuickOutline, current: () => boolean): Promise<void> {
    const saved = preparation.value;
    if (!current() || !saved || outline.id !== saved.outlineId || outline.projectId !== options.projectId.value) return;
    outlines.value = new Map(outlines.value).set(outline.id, outline);
    saved.taskId = outline.detailTaskId;
    saved.status = outline.detailStatus;
    if (outline.detailStatus !== "IDLE") saved.uncertain = false;
    persist();
    if (outline.detailStatus === "RUNNING") { schedule(); return; }
    if (outline.detailStatus === "SUCCEEDED" && outline.detailedPlanId !== null) {
      await options.refresh();
      if (!current() || preparation.value !== saved || saved.reviewedPlanId === outline.detailedPlanId) return;
      saved.reviewedPlanId = outline.detailedPlanId; persist();
      options.openConfirmation(outline.detailedPlanId);
    } else if (["FAILED", "CANCELLED"].includes(outline.detailStatus)) {
      error.value = "视频准备未完成，点击“继续准备视频”会接续已保存的分镜。";
    }
  }
  async function refreshState(): Promise<void> {
    const saved = preparation.value;
    if (!saved || options.ownerId.value === null || options.projectId.value === null) return;
    const { current } = scope();
    controller?.abort(); controller = new AbortController();
    try {
      const outline = await workbenchApi.outline(saved.outlineId, controller.signal);
      if (!current()) return;
      error.value = "";
      if (outline.detailStatus === "IDLE" && saved.uncertain)
        error.value = "上次准备请求的结果尚未确认，点击生成视频会沿用原请求核实。";
      await accept(outline, current);
    } catch (cause) {
      if (!current()) return;
      error.value = errorMessage(cause);
      if (saved.status === "RUNNING" || saved.status === "PENDING") schedule();
    }
  }
  async function prepare(outline: QuickOutline): Promise<void> {
    const { owner, project, current } = scope();
    if (owner === null || project === null || outline.projectId !== project || busy.value) return;
    busy.value = true; error.value = "";
    if (timer) clearTimeout(timer); timer = null;
    try {
      const latest = await workbenchApi.outline(outline.id);
      if (!current()) return;
      if (latest.projectId !== project) throw Error("总体方案不属于当前项目");
      const blocked = planBlockingTask(options.messages.value);
      if (blocked && blocked.id !== latest.detailTaskId) {
        options.notify("当前任务仍在执行或待处理，请先查看原任务。"); options.viewTask(blocked.id); return;
      }
      const previous = preparation.value;
      const reuse = previous?.outlineId === outline.id && previous.uncertain && latest.detailStatus === "IDLE";
      const model = options.model.value;
      if (!["RUNNING", "SUCCEEDED"].includes(latest.detailStatus) && !reuse && !model.ready)
        throw Error("请选择可用的文字模型后准备视频");
      const body: Body = reuse ? { ...previous!.body } : { clientMessageId: newKey(), textModelId: model.textModelId,
        reasoningEffort: model.reasoningEffort, maxPoints: 20 };
      preparation.value = { outlineId: outline.id, body, taskId: latest.detailTaskId, status: latest.detailStatus,
        uncertain: false, reviewedPlanId: null };
      persist();
      if (latest.detailStatus === "RUNNING" || latest.detailStatus === "SUCCEEDED" && latest.detailedPlanId !== null) {
        await accept(latest, current); return;
      }
      preparation.value.status = "PENDING"; preparation.value.uncertain = true; persist();
      const result = await workbenchApi.prepareOutlineVideo(outline.id, body);
      if (!current()) return;
      await accept(result, current);
      await options.refresh();
    } catch (cause) {
      if (!current()) return;
      error.value = errorMessage(cause);
      if (preparation.value?.outlineId !== outline.id) { options.notify(error.value); error.value = ""; }
      if (preparation.value?.outlineId === outline.id) {
        const rejected = cause instanceof ApiError && cause.status >= 400 && cause.status < 500;
        preparation.value.uncertain = !rejected;
        if (rejected) preparation.value.status = "FAILED";
        else error.value += "；重试会沿用本次请求，不会重复创建准备任务。";
        persist();
      }
    } finally { if (current()) { busy.value = false; if (preparation.value?.status === "RUNNING" && !timer) schedule(); } }
  }
  watch([options.ownerId, options.projectId], () => {
    version++; controller?.abort(); if (timer) clearTimeout(timer); timer = null;
    preparation.value = null; outlines.value = new Map(); busy.value = false; error.value = "";
    const owner = options.ownerId.value, project = options.projectId.value;
    if (owner === null || project === null) return;
    const stored = readWorkflow<Preparation>("outline-video", owner, project);
    if (stored && Number.isSafeInteger(stored.outlineId) && stored.outlineId > 0 && typeof stored.body?.clientMessageId === "string"
      && stored.body.clientMessageId.length <= 64 && ["IDLE", "PENDING", "RUNNING", "SUCCEEDED", "FAILED", "CANCELLED"].includes(stored.status)) {
      preparation.value = stored; void refreshState();
    }
  }, { immediate: true, flush: "sync" });
  onScopeDispose(() => { active = false; version++; controller?.abort(); if (timer) clearTimeout(timer); });
  return { messages, activeOutlineId, preparingOutlineId, busy, error, prepare, refreshState };
}
