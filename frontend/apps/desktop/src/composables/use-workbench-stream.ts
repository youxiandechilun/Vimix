import { computed, onScopeDispose, ref, watch, type Ref } from "vue";
import { workbenchApi } from "@/api/modules";
import { ApiError } from "@/api/http";
import type { MessageView } from "@/types/content";
import type { ChatDraftSnapshot, WorkbenchStreamEvent } from "@/types/workbench-stream";
import { consumeWorkbenchStream } from "./workbench-stream";

/** 仅订阅已有任务的临时正文；断线只重读GET快照，绝不重新提交模型请求。 */
export function useWorkbenchStream(projectId: Ref<number | null>, identity: Ref<number | null>, snapshots: Ref<MessageView[]>,
  refresh: () => Promise<void>, completed: () => Promise<void>) {
  const drafts = ref(new Map<number, ChatDraftSnapshot>());
  const messages = computed(() => snapshots.value.map(message => {
    const draft = drafts.value.get(message.id);
    if (!draft || message.role !== "AGENT" || message.kind !== "TEXT" || message.status !== "RUNNING"
      || message.chatTask?.id !== draft.taskId) return message;
    return { ...message, content: draft.content,
      chatTask: { ...message.chatTask, progressText: draft.progressText || message.chatTask.progressText } };
  }));
  const streaming = computed(() => snapshots.value.some(message => message.role === "AGENT" && message.kind === "TEXT"
    && message.status === "RUNNING" && message.chatTask !== null));
  let active = true;
  let version = 0;
  let failures = 0;
  let controller: AbortController | null = null;
  let reconnect: ReturnType<typeof setTimeout> | null = null;
  let idle: ReturnType<typeof setTimeout> | null = null;
  let fetchingUnknown = false;
  let pendingDrafts: Map<number, ChatDraftSnapshot> | null = null;
  let paintFrame: number | null = null;
  let paintScheduled = false;
  let paintVersion = 0;

  function cancelPaint(): void {
    paintVersion++;
    if (paintFrame !== null && typeof cancelAnimationFrame === "function") cancelAnimationFrame(paintFrame);
    paintFrame = null; paintScheduled = false; pendingDrafts = null;
  }
  function latestDrafts(): Map<number, ChatDraftSnapshot> { return pendingDrafts ?? drafts.value; }
  function paint(next: Map<number, ChatDraftSnapshot>): void {
    pendingDrafts = next;
    if (paintScheduled) return;
    paintScheduled = true;
    const expectedPaint = ++paintVersion;
    const apply = (): void => {
      if (!active || expectedPaint !== paintVersion) return;
      paintFrame = null; paintScheduled = false;
      if (pendingDrafts) drafts.value = pendingDrafts;
      pendingDrafts = null;
    };
    // 只绘制真实到达的内容，同一浏览器帧内合并快照；不拆字或延后回放完整回复。
    if (typeof requestAnimationFrame === "function") paintFrame = requestAnimationFrame(apply);
    else queueMicrotask(apply);
  }

  function stop(): void {
    version++;
    controller?.abort(); controller = null;
    if (reconnect) clearTimeout(reconnect);
    if (idle) clearTimeout(idle);
    reconnect = null; idle = null;
    cancelPaint();
  }
  function current(expected: number, id: number, owner: number): boolean {
    return active && version === expected && projectId.value === id && identity.value === owner;
  }
  function put(snapshot: ChatDraftSnapshot): void {
    const previous = latestDrafts().get(snapshot.messageId);
    if (!previous || snapshot.revision > previous.revision) {
      const next = new Map(latestDrafts());
      next.set(snapshot.messageId, snapshot);
      paint(next);
    }
  }
  function receive(event: WorkbenchStreamEvent, expected: number, id: number, owner: number): void {
    if (!current(expected, id, owner) || event.projectId !== id) return;
    if (event.type === "chat.sync") {
      // 每次新连接的完整集合为权威，允许服务重启后revision重新开始。
      paint(new Map(event.drafts.map(draft => [draft.messageId, draft])));
    } else if (event.type === "chat.snapshot") put(event);
    else {
      void Promise.all([refresh(), completed()]).then(() => {
        if (!current(expected, id, owner)) return;
        const next = new Map(latestDrafts()); next.delete(event.messageId); paint(next);
      }).catch(() => undefined);
      return;
    }
    if (!fetchingUnknown && [...latestDrafts().keys()].some(messageId => !snapshots.value.some(message => message.id === messageId))) {
      fetchingUnknown = true;
      void refresh().finally(() => { fetchingUnknown = false; }).catch(() => undefined);
    }
  }
  function ensure(): void {
    if (!active || !streaming.value || controller || reconnect || failures >= 6 || projectId.value === null || identity.value === null) return;
    const id = projectId.value;
    const owner = identity.value;
    const expected = version;
    const connection = new AbortController();
    controller = connection;
    const arm = (delay: number): void => {
      if (idle) clearTimeout(idle);
      idle = setTimeout(() => connection.abort(), delay);
    };
    arm(15_000);
    void (async () => {
      let denied = false;
      let healthy: ReturnType<typeof setTimeout> | null = null;
      const clearHealthy = (): void => { if (healthy !== null) clearTimeout(healthy); };
      connection.signal.addEventListener("abort", clearHealthy, { once: true });
      try {
        const response = await workbenchApi.stream(id, connection.signal);
        if (!current(expected, id, owner) || connection.signal.aborted) { await response.body?.cancel(); return; }
        arm(45_000);
        await consumeWorkbenchStream(response, connection.signal, event => {
          receive(event, expected, id, owner);
          // 收到 sync 后仍需稳定一段时间，避免服务反复发首帧后断开时无限重连。
          if (event.type === "chat.sync" && healthy === null && current(expected, id, owner)) {
            healthy = setTimeout(() => { if (current(expected, id, owner)) failures = 0; }, 10_000);
          }
        }, () => {
          if (current(expected, id, owner)) arm(45_000);
        });
      } catch (cause) {
        denied = cause instanceof ApiError && [401, 403, 404].includes(cause.status);
      } finally {
        clearHealthy();
        connection.signal.removeEventListener("abort", clearHealthy);
        if (!current(expected, id, owner)) return;
        if (idle) clearTimeout(idle);
        idle = null; controller = null;
        if (denied || !streaming.value) return;
        failures++;
        if (failures >= 6) return; // 继续普通消息GET轮询以恢复最终结果。
        reconnect = setTimeout(() => {
          reconnect = null;
          void refresh().then(() => { if (current(expected, id, owner)) ensure(); }).catch(() => undefined);
        }, Math.min(10_000, 1_000 * 2 ** (failures - 1)));
      }
    })();
  }
  watch([projectId, identity], () => { stop(); drafts.value = new Map(); failures = 0; }, { flush: "sync" });
  watch([streaming, projectId, identity], ([value]) => {
    if (value) ensure(); else { stop(); drafts.value = new Map(); failures = 0; }
  }, { immediate: true });
  watch(snapshots, list => {
    const runningIds = new Set(list.filter(message => message.status === "RUNNING").map(message => message.id));
    drafts.value = new Map([...drafts.value].filter(([messageId]) => runningIds.has(messageId)));
    if (pendingDrafts) pendingDrafts = new Map([...pendingDrafts].filter(([messageId]) => runningIds.has(messageId)));
  });
  onScopeDispose(() => { active = false; stop(); drafts.value = new Map(); });
  return { messages };
}
