import { computed, onBeforeUnmount, ref, watch, type Ref } from "vue";
import { assetApi, modelApi, workbenchApi } from "@/api/modules";
import type { KindPreference } from "@/types/api";
import type { Asset, ContextEstimate, MessageView, ProjectDetail } from "@/types/content";

/**
 * 工作台会话状态：项目、选用资料、消息与任务卡；仅在存在运行中的任务时轮询，离开时取消请求。
 * 消息与任务状态以服务端为准，客户端不保存完整资源副本。
 */
export function useWorkbench(projectId: Ref<number | null>) {
  const detail = ref<ProjectDetail | null>(null);
  const messages = ref<MessageView[]>([]);
  const estimate = ref<ContextEstimate | null>(null);
  const textPref = ref<KindPreference | null>(null);
  const selectedAssets = ref<Asset[]>([]);
  const loading = ref(false);
  let timer: ReturnType<typeof setTimeout> | null = null;
  let controller: AbortController | null = null;

  const running = computed(() => messages.value.some((m) => m.status === "RUNNING"
    || (m.task && ["QUEUED", "RUNNING", "CANCEL_REQUESTED"].includes(m.task.status))));

  async function loadModels(): Promise<void> {
    const prefs = await modelApi.preferences();
    textPref.value = prefs.find((p) => p.kind === "TEXT") ?? null;
  }

  async function selectTextModel(modelId: number | null, reasoningEffort: string | null): Promise<void> {
    textPref.value = await modelApi.update("TEXT", modelId, reasoningEffort);
    await refreshEstimate();
  }

  async function refreshSelectedAssets(): Promise<void> {
    const ids = (detail.value?.selections ?? []).filter((s) => s.itemType === "ASSET").map((s) => s.itemId);
    if (!ids.length) {
      selectedAssets.value = [];
      return;
    }
    const all = await Promise.all(ids.map((id) => assetApi.get(id).then((d) => d.asset).catch(() => null)));
    selectedAssets.value = all.filter((a): a is Asset => a !== null);
  }

  async function refreshMessages(): Promise<void> {
    if (!projectId.value) return;
    controller?.abort();
    controller = new AbortController();
    try {
      messages.value = await workbenchApi.messages(projectId.value, controller.signal);
    } catch {
      // 轮询失败保留现有内容，下次重试
    }
    schedule();
  }

  function schedule(): void {
    if (timer) clearTimeout(timer);
    timer = running.value ? setTimeout(() => void refreshMessages(), 2000) : null;
  }

  async function refreshDetail(): Promise<void> {
    if (!projectId.value) return;
    detail.value = await workbenchApi.get(projectId.value);
    await refreshSelectedAssets();
  }

  async function refreshEstimate(): Promise<void> {
    if (!projectId.value) {
      estimate.value = null;
      return;
    }
    estimate.value = await workbenchApi.context(projectId.value).catch(() => null);
  }

  async function load(): Promise<void> {
    loading.value = true;
    try {
      await loadModels();
      if (projectId.value) {
        await Promise.all([refreshDetail(), refreshMessages(), refreshEstimate()]);
      } else {
        detail.value = null;
        messages.value = [];
        selectedAssets.value = [];
        estimate.value = null;
      }
    } finally {
      loading.value = false;
    }
  }

  watch(projectId, () => void load(), { immediate: true });
  watch(running, schedule);

  onBeforeUnmount(() => {
    if (timer) clearTimeout(timer);
    controller?.abort();
  });

  return { detail, messages, estimate, textPref, selectedAssets, loading, running, load, refreshDetail, refreshMessages,
    refreshEstimate, refreshSelectedAssets, selectTextModel };
}
