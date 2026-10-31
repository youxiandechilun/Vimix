import { computed, onScopeDispose, ref, shallowRef, watch, type Ref } from "vue";
import { workbenchApi } from "@/api/modules";
import { ApiError } from "@/api/http";
import type { MessageView } from "@/types/content";
import type { ChatProcess } from "@/types/chat-process";
import type { ChatDraftSnapshot, WorkbenchStreamEvent } from "@/types/workbench-stream";
import { consumeWorkbenchStream } from "./workbench-stream";
import { advanceChatProcess } from "./chat-process-state";

/** 仅订阅已有任务的临时正文；断线只重读GET快照，绝不重新提交模型请求。 */
export function useWorkbenchStream(projectId: Ref<number | null>, identity: Ref<number | null>, snapshots: Ref<MessageView[]>,
  refresh: () => Promise<void>, completed: () => Promise<void>) {
  const drafts = ref(new Map<number, ChatDraftSnapshot>());
  const retainedProcesses = shallowRef(new Map<number, { taskId: number; process: ChatProcess }>());
  const messages = computed(() => snapshots.value.map(message => {
    const draft = drafts.value.get(message.id);
    if (message.role !== "AGENT" || message.kind !== "TEXT") return message;
    const retained = retainedProcesses.value.get(message.id);
    const matched = draft?.taskId === message.chatTask?.id;
    // Persisted terminal data corrects the preview. A lagging GET without process must not erase it.
    const remembered = !message.chatTask || retained?.taskId === message.chatTask.id ? retained?.process : undefined;
    const process = message.status !== "RUNNING" ? message.process ?? remembered
      : advanceChatProcess(message.process ?? remembered, matched ? draft?.process : undefined);
    if (!draft || message.status !== "RUNNING" || message.chatTask?.id !== draft.taskId)
      return process && process !== message.process ? { ...message, process } : message;
    return { ...message, content: draft.content,
      process,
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
    if (!acceptDraft(snapshot)) return;
    const previous = latestDrafts().get(snapshot.messageId);
    if (!previous || snapshot.revision > previous.revision) {
      const next = new Map(latestDrafts());
      next.set(snapshot.messageId, mergeSnapshot(previous, snapshot));
      paint(next);
    }
  }
  function acceptDraft(snapshot: ChatDraftSnapshot): boolean {
    const message = snapshots.value.find(message => message.id === snapshot.messageId);
    return !message || message.role === "AGENT" && message.kind === "TEXT" && message.status === "RUNNING"
      && message.chatTask?.id === snapshot.taskId;
  }
  function mergeSnapshot(previous: ChatDraftSnapshot | undefined, snapshot: ChatDraftSnapshot): ChatDraftSnapshot {
    const sameTask = previous?.taskId === snapshot.taskId;
    const retained = retainedProcesses.value.get(snapshot.messageId);
    const before = advanceChatProcess(retained?.taskId === snapshot.taskId ? retained.process : undefined, sameTask ? previous?.process : undefined);
    const process = advanceChatProcess(before, snapshot.process);
    return { ...snapshot, content: sameTask && !snapshot.content && previous.content ? previous.content : snapshot.content,
      ...(process ? { process } : {}) };
  }
  function receive(event: WorkbenchStreamEvent, expected: number, id: number, owner: number): void {
    if (!current(expected, id, owner) || event.projectId !== id) return;
    if (event.type === "chat.sync") {
      // 重连或宿主重启的空临时集合不能撤掉已经收到的正文。保留仍运行消息，允许新连接revision重新开始。
      const running = new Map(snapshots.value.filter(message => message.status === "RUNNING").map(message => [message.id, message.chatTask?.id]));
      const next = new Map([...latestDrafts()].filter(([id, value]) => running.get(id) === value.taskId)
        .map(([id, value]) => [id, { ...value, revision: 0 }]));
      for (const value of event.drafts) {
        if (!acceptDraft(value)) continue;
        const previous = next.get(value.messageId);
        next.set(value.messageId, mergeSnapshot(previous, value));
      }
      paint(next);
    } else if (event.type === "chat.snapshot") put(event);
    else {
      void Promise.all([refresh(), completed()]).then(() => {
        if (!current(expected, id, owner)) return;
        const latest = snapshots.value.find(message => message.id === event.messageId);
        if (latest && latest.status !== "RUNNING") {
          const next = new Map(latestDrafts()); next.delete(event.messageId); paint(next);
        }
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
          void refresh().catch(() => undefined).finally(() => { if (current(expected, id, owner)) ensure(); });
        }, Math.min(10_000, 1_000 * 2 ** (failures - 1)));
      }
    })();
  }
  watch([projectId, identity], () => { stop(); drafts.value = new Map(); retainedProcesses.value = new Map(); failures = 0; }, { flush: "sync" });
  watch([streaming, projectId, identity], ([value]) => {
    if (value) ensure(); else { stop(); drafts.value = new Map(); failures = 0; }
  }, { immediate: true });
  watch(snapshots, list => {
    // Capture queued frame data before a terminal GET stops the stream and cancels that frame.
    const retained = new Map<number, { taskId: number; process: ChatProcess }>();
    for (const message of list) {
      if (message.role !== "AGENT" || message.kind !== "TEXT") continue;
      const live = latestDrafts().get(message.id);
      const before = retainedProcesses.value.get(message.id);
      const taskId = message.chatTask?.id ?? before?.taskId ?? live?.taskId;
      if (taskId === undefined) continue;
      const temporary = advanceChatProcess(before?.taskId === taskId ? before.process : undefined, live?.taskId === taskId ? live.process : undefined);
      const process = message.status === "RUNNING" ? advanceChatProcess(message.process, temporary) : message.process ?? temporary;
      if (process) retained.set(message.id, { taskId, process });
    }
    retainedProcesses.value = retained;
    const runningIds = new Set(list.filter(message => message.status === "RUNNING").map(message => message.id));
    drafts.value = new Map([...drafts.value].filter(([messageId]) => runningIds.has(messageId)));
    if (pendingDrafts) pendingDrafts = new Map([...pendingDrafts].filter(([messageId]) => runningIds.has(messageId)));
  }, { flush: "sync" });
  onScopeDispose(() => { active = false; stop(); drafts.value = new Map(); retainedProcesses.value = new Map(); });
  return { messages };
}
