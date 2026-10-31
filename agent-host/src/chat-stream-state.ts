import type { FoundationEvent } from "@local/agent-foundation";
import type { ChatStreamSnapshot, UnitStatus } from "./contracts.js";
import { recoveryProgressText } from "./unit-recovery-progress.js";
import { ChatPublicProcessState } from "./chat-public-process.js";
import { redactChatText } from "./chat-public-redaction.js";

export const CHAT_SEGMENT_LIMIT = 65_536;
export const CHAT_TOTAL_LIMIT = 262_144;
export const CHAT_SEGMENTS_LIMIT = 64;

const TOOL_PROGRESS: Readonly<Record<string, string>> = {
  vimix_project_get: "正在读取项目信息…",
  vimix_story_plan_save: "正在保存总体方案…",
  vimix_plan_save: "正在保存创作方案…",
  vimix_plan_save_batch: "正在保存本批分镜…",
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

interface SavedPlanProgress { savedShots: number; durationSec: number; targetDurationSec: number | null; complete: boolean }

/** Only bounded numeric facts from the successful backend receipt become progress, never its arbitrary message. */
function savedPlanProgress(result: unknown): SavedPlanProgress | null {
  if (!record(result) || result.isError === true || !Array.isArray(result.content) || result.content.length !== 1) return null;
  const part = result.content[0];
  if (!record(part) || part.type !== "text" || typeof part.text !== "string" || part.text.length > 8192) return null;
  try {
    const receipt: unknown = JSON.parse(part.text);
    if (!record(receipt) || receipt.draftSaved !== true || !Number.isInteger(receipt.savedShots)
      || (receipt.savedShots as number) < 1 || (receipt.savedShots as number) > 120
      || typeof receipt.durationSec !== "number" || !Number.isFinite(receipt.durationSec)
      || receipt.durationSec < 1 || receipt.durationSec > 7200 || typeof receipt.complete !== "boolean"
      || receipt.nextStartShot !== (receipt.savedShots as number) + 1) return null;
    const target = receipt.targetDurationSec;
    if (target !== null && (typeof target !== "number" || !Number.isFinite(target) || target < 1 || target > 7200
      || receipt.durationSec > target + .0005)) return null;
    if (receipt.complete && typeof target === "number" && Math.abs(receipt.durationSec - target) > .0005) return null;
    return { savedShots: receipt.savedShots as number, durationSec: receipt.durationSec,
      targetDurationSec: target as number | null, complete: receipt.complete };
  } catch { return null; }
}

function seconds(value: number): string { return Number(value.toFixed(3)).toString(); }
function savedPlanText(value: SavedPlanProgress): string {
  if (value.complete) return "完整方案已保存，正在整理结果…";
  return `已保存 ${value.savedShots} 个分镜 · ${seconds(value.durationSec)}${value.targetDurationSec === null ? "" : ` / ${seconds(value.targetDurationSec)}`} 秒，正在继续…`;
}

/** 只消费可展示正文及固定阶段；不保留推理、工具参数、工具结果或上游错误。 */
export class ChatStreamState {
  private readonly process: ChatPublicProcessState;
  private readonly messages = new Map<string, string>();
  private draftId = "";
  private draft = "";
  private progressText: string | null = null;
  private savedPlan: SavedPlanProgress | null = null;

  constructor(private readonly secrets: readonly string[] = [], options: { planTools?: readonly string[]; now?: () => number } = {}) {
    this.process = new ChatPublicProcessState(secrets, options.planTools, options.now);
  }

  apply(event: FoundationEvent): boolean {
    let processChanged = false;
    try { processChanged = this.process.apply(event); }
    catch { /* A preview failure must never suppress public reply text or affect SDK execution. */ }
    return this.applyMessages(event) || processChanged;
  }

  private applyMessages(event: FoundationEvent): boolean {
    const data = event.data;
    const recovery = recoveryProgressText(event);
    if (recovery) return this.progress(recovery);
    if (event.type === "assistant.message.started") {
      if (!messageId(data.messageId)) return false;
      this.draftId = data.messageId;
      this.draft = "";
      return this.working("正在生成回复…");
    }
    if (event.type === "assistant.message.delta") {
      if (!messageId(data.messageId) || typeof data.text !== "string") return false;
      if (this.draftId !== data.messageId) { this.draftId = data.messageId; this.draft = ""; }
      this.draft = (this.draft + data.text.slice(0, CHAT_SEGMENT_LIMIT)).slice(0, CHAT_SEGMENT_LIMIT);
      this.put(data.messageId, this.redact(this.draft, false));
      this.progressText = this.savedPlan ? savedPlanText(this.savedPlan) : "正在生成回复…";
      return true;
    }
    // 只消费活动信号，不保存或发布推理正文、工具参数。连接成功后不能继续显示“连接中”。
    if (event.type === "assistant.reasoning.delta" && typeof data.text === "string" && data.text) {
      return this.working("正在思考并组织回复…");
    }
    if (event.type === "tool.arguments.delta" && typeof data.text === "string" && data.text) {
      return this.working(this.savedPlan ? "正在编写本批分镜…" : "正在准备下一步操作…");
    }
    if (event.type === "assistant.message.discarded") {
      if (!messageId(data.messageId)) return false;
      const received = this.messages.get(data.messageId);
      if (received && !received.endsWith("（本段输出未完成，已保留收到的文字；正在继续原任务。）"))
        this.put(data.messageId, received + "\n\n（本段输出未完成，已保留收到的文字；正在继续原任务。）");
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
      if (text) this.progressText = this.savedPlan ? savedPlanText(this.savedPlan) : "正在生成回复…";
      if (this.draftId === data.messageId) { this.draftId = ""; this.draft = ""; }
      return true;
    }
    if (event.type === "model.route.selected") return this.working("正在连接模型…");
    if ((event.type === "tool.started" || event.type === "tool.settled") && typeof data.name === "string"
      && Object.hasOwn(TOOL_PROGRESS, data.name)) {
      if (event.type === "tool.started") return this.working(TOOL_PROGRESS[data.name] ?? null);
      if (data.name === "vimix_plan_save_batch" && data.isError !== true) {
        const saved = savedPlanProgress(data.result);
        if (saved && (!this.savedPlan || saved.savedShots >= this.savedPlan.savedShots && saved.durationSec >= this.savedPlan.durationSec
          && (!this.savedPlan.complete || saved.complete) && saved.targetDurationSec === this.savedPlan.targetDurationSec)) {
          this.savedPlan = saved;
          this.process.confirm(saved);
          return this.progress(savedPlanText(saved));
        }
      }
      return this.working(data.isError === true ? "工具未完成，正在整理结果…" : "工具执行完成，正在整理结果…");
    }
    return false;
  }

  snapshot(sequence: number): ChatStreamSnapshot {
    return { sequence, messages: [...this.messages].map(([sdkMessageId, text]) => ({ sdkMessageId, text })),
      progressText: this.progressText, process: this.process.snapshot() };
  }

  finish(status: UnitStatus = "failed"): boolean {
    return this.process.finish(status === "completed" ? "completed" : status === "cancelled" ? "cancelled" : "failed");
  }

  clear(): void { this.messages.clear(); this.draft = ""; this.draftId = ""; this.progressText = null; this.savedPlan = null; this.process.clear(); }

  private working(text: string | null): boolean {
    return this.progress(this.savedPlan ? savedPlanText(this.savedPlan) : text);
  }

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
    return redactChatText(text, this.secrets, complete);
  }
}
