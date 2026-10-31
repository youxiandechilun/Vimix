import { ApiError } from "@/api/http";
import type { ChatDraftSnapshot, WorkbenchStreamEvent } from "@/types/workbench-stream";
import { isChatProcess } from "./chat-process-state";

const id = (value: unknown): value is number => typeof value === "number" && Number.isSafeInteger(value) && value > 0;
const record = (value: unknown): value is Record<string, unknown> => value !== null && typeof value === "object" && !Array.isArray(value);
const snapshot = (value: unknown): value is ChatDraftSnapshot => record(value) && id(value.projectId) && id(value.taskId)
  && id(value.messageId) && typeof value.revision === "number" && Number.isSafeInteger(value.revision) && value.revision >= 0
  && typeof value.content === "string" && typeof value.progressText === "string"
  && (value.process === undefined || value.process === null || isChatProcess(value.process));
const invalid = (): never => { throw new ApiError("BAD_RESPONSE", "对话流返回格式不完整，将重新读取任务状态", 0, null, ""); };

export function parseWorkbenchEvent(type: string, json: string): WorkbenchStreamEvent | null {
  if (!["chat.sync", "chat.snapshot", "chat.finished"].includes(type)) return null;
  let value: unknown;
  try { value = JSON.parse(json); } catch { return invalid(); }
  if (!record(value) || !id(value.projectId)) return invalid();
  if (type === "chat.sync" && Array.isArray(value.drafts) && value.drafts.every(snapshot)
    && value.drafts.every(draft => draft.projectId === value.projectId)) {
    return { type, projectId: value.projectId, drafts: value.drafts };
  }
  if (type === "chat.snapshot" && snapshot(value)) return { ...value, type };
  if (type === "chat.finished" && id(value.taskId) && id(value.messageId) && typeof value.status === "string") {
    return { type, projectId: value.projectId, taskId: value.taskId, messageId: value.messageId, status: value.status };
  }
  return invalid();
}

/** 按SSE帧解码，支持UTF-8/CRLF跨chunk；事件正文是替换快照，不在客户端拼接文本。 */
export async function consumeWorkbenchStream(response: Response, signal: AbortSignal,
  receive: (event: WorkbenchStreamEvent) => void, activity: () => void = () => {}): Promise<void> {
  if (!response.body) return invalid();
  const reader = response.body.getReader();
  const decoder = new TextDecoder();
  let buffer = "";
  let eventType = "message";
  let data: string[] = [];
  let frameLength = 0;
  const abort = (): void => { void reader.cancel().catch(() => undefined); };
  signal.addEventListener("abort", abort, { once: true });
  function line(value: string): void {
    if (!value) {
      if (data.length) {
        const event = parseWorkbenchEvent(eventType, data.join("\n"));
        if (event && !signal.aborted) receive(event);
      }
      eventType = "message"; data = []; frameLength = 0;
      return;
    }
    frameLength += value.length;
    if (frameLength > 2_000_000) invalid();
    if (value.startsWith(":")) return;
    const separator = value.indexOf(":");
    const field = separator < 0 ? value : value.slice(0, separator);
    const raw = separator < 0 ? "" : value.slice(separator + 1);
    const text = raw.startsWith(" ") ? raw.slice(1) : raw;
    if (field === "event") eventType = text;
    if (field === "data") data.push(text);
  }
  try {
    if (signal.aborted) return;
    while (!signal.aborted) {
      const next = await reader.read();
      if (signal.aborted) break;
      if (next.done) break;
      activity();
      buffer += decoder.decode(next.value, { stream: true });
      if (buffer.length > 2_000_000) invalid();
      let newline: number;
      while ((newline = buffer.indexOf("\n")) >= 0) {
        const value = buffer.slice(0, newline);
        buffer = buffer.slice(newline + 1);
        line(value.endsWith("\r") ? value.slice(0, -1) : value);
      }
    }
    // 缺少空行终结的末帧不发布；重连的sync负责恢复完整状态。
  } finally {
    signal.removeEventListener("abort", abort);
    await reader.cancel().catch(() => undefined);
    reader.releaseLock();
  }
}
