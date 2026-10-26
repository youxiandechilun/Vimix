import type { FoundationEvent } from "@local/agent-foundation";
import type { ChatStreamSnapshot } from "./contracts.js";
import { recoveryProgressText } from "./unit-recovery-progress.js";

export const CHAT_SEGMENT_LIMIT = 65_536;
export const CHAT_TOTAL_LIMIT = 262_144;
export const CHAT_SEGMENTS_LIMIT = 64;

const TOOL_PROGRESS: Readonly<Record<string, string>> = {
  vimix_project_get: "正在读取项目信息…",
  vimix_plan_save: "正在保存创作方案…",
  vimix_canvas_save: "正在整理人物、场景与素材…",
  vimix_canvas_bind: "正在更新画布元素…",
  vimix_analysis_get: "正在读取视频分析…",
  vimix_media_evidence: "正在提取视频证据…",
  vimix_analysis_save: "正在保存视频分析…",
  vimix_profile_save: "正在保存创作规则…",
  skill_load: "正在读取创作规则…",
  skill_resource_read: "正在读取创作规则…",
};

function record(value: unknown): value is Record<string, unknown> {
  return value !== null && typeof value === "object" && !Array.isArray(value);
}

function messageId(value: unknown): value is string {
  return typeof value === "string" && /^[A-Za-z0-9_-]{1,128}$/.test(value);
}

/** 只消费可展示正文及固定阶段；不保留推理、工具参数、工具结果或上游错误。 */
export class ChatStreamState {
  private readonly messages = new Map<string, string>();
  private draftId = "";
  private draft = "";
  private progressText: string | null = null;

  constructor(private readonly secrets: readonly string[] = []) {}

  apply(event: FoundationEvent): boolean {
    const data = event.data;
    const recovery = recoveryProgressText(event);
    if (recovery) return this.progress(recovery);
    if (event.type === "assistant.message.started") {
      if (!messageId(data.messageId)) return false;
      this.draftId = data.messageId;
      this.draft = "";
      return this.progress("正在生成回复…");
    }
    if (event.type === "assistant.message.delta") {
      if (!messageId(data.messageId) || typeof data.text !== "string") return false;
      if (this.draftId !== data.messageId) { this.draftId = data.messageId; this.draft = ""; }
      this.draft = (this.draft + data.text.slice(0, CHAT_SEGMENT_LIMIT)).slice(0, CHAT_SEGMENT_LIMIT);
      this.put(data.messageId, this.redact(this.draft, false));
      this.progressText = "正在生成回复…";
      return true;
    }
    // 只消费活动信号，不保存或发布推理正文、工具参数。连接成功后不能继续显示“连接中”。
    if (event.type === "assistant.reasoning.delta" && typeof data.text === "string" && data.text) {
      return this.progress("正在思考并组织回复…");
    }
    if (event.type === "tool.arguments.delta" && typeof data.text === "string" && data.text) {
      return this.progress("正在准备下一步操作…");
    }
    if (event.type === "assistant.message.discarded") {
      if (!messageId(data.messageId)) return false;
      this.messages.delete(data.messageId);
      if (this.draftId === data.messageId) { this.draftId = ""; this.draft = ""; }
      return true;
    }
    if (event.type === "assistant.message.committed") {
      if (!messageId(data.messageId) || !record(data.message) || data.message.role !== "assistant"
        || !Array.isArray(data.message.content)) return false;
      let text = "";
      for (const part of data.message.content) {
        if (record(part) && part.type === "text" && typeof part.text === "string") {
          text += part.text.slice(0, CHAT_SEGMENT_LIMIT - text.length);
          if (text.length >= CHAT_SEGMENT_LIMIT) break;
        }
      }
      this.put(data.messageId, this.redact(text, true));
      if (text) this.progressText = "正在生成回复…";
      if (this.draftId === data.messageId) { this.draftId = ""; this.draft = ""; }
      return true;
    }
    if (event.type === "model.route.selected") return this.progress("正在连接模型…");
    if ((event.type === "tool.started" || event.type === "tool.settled") && typeof data.name === "string"
      && Object.hasOwn(TOOL_PROGRESS, data.name)) {
      if (event.type === "tool.started") return this.progress(TOOL_PROGRESS[data.name] ?? null);
      return this.progress(data.isError === true ? "工具未完成，正在整理结果…" : "工具执行完成，正在整理结果…");
    }
    return false;
  }

  snapshot(sequence: number): ChatStreamSnapshot {
    return { sequence, messages: [...this.messages].map(([sdkMessageId, text]) => ({ sdkMessageId, text })),
      progressText: this.progressText };
  }

  clear(): void { this.messages.clear(); this.draft = ""; this.draftId = ""; this.progressText = null; }

  private progress(text: string | null): boolean {
    if (text === this.progressText) return false;
    this.progressText = text;
    return true;
  }

  private put(id: string, text: string): void {
    if (text) this.messages.set(id, text.slice(0, CHAT_SEGMENT_LIMIT));
    else this.messages.delete(id);
    let total = [...this.messages.values()].reduce((sum, value) => sum + value.length, 0);
    while (this.messages.size > CHAT_SEGMENTS_LIMIT || total > CHAT_TOTAL_LIMIT) {
      const oldest = this.messages.entries().next().value;
      if (!oldest) break;
      this.messages.delete(oldest[0]);
      total -= oldest[1].length;
    }
  }

  private redact(text: string, complete: boolean): string {
    for (const secret of this.secrets) {
      if (!secret) continue;
      text = text.split(secret).join("[已隐藏]");
      // 草稿刚好结束于凭据前缀时暂不展示，下一段到达后再判断，防止跨delta泄露。
      if (!complete) for (let length = Math.min(secret.length - 1, text.length); length > 0; length--) {
        if (text.endsWith(secret.slice(0, length))) { text = text.slice(0, -length); break; }
      }
    }
    return text;
  }
}
