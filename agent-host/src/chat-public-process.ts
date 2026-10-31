import type { FoundationEvent } from "@local/agent-foundation";
import type { ChatDraftShot, ChatProcessActivity, ChatPublicProcess } from "./contracts.js";
import { object, PlanArgumentScanner, PLAN_PREVIEW_CALL_LIMIT, PLAN_PREVIEW_TEXT_LIMIT, projectPlanArguments, type PlanArgumentPreview } from "./plan-argument-preview.js";

export const CHAT_PROCESS_JSON_LIMIT = 131_072;
const SHOTS_JSON_LIMIT = 100_000;
const SHOT_TEXT_FIELDS = ["visual", "action", "copy", "subtitle", "audioNote"] as const;
const TOOL_LABELS: Readonly<Record<string, string>> = {
  vimix_story_plan_save: "正在保存总体方案",
  vimix_project_get: "正在读取项目信息", vimix_analysis_get: "正在读取视频分析", vimix_asset_inspect: "正在查看素材",
  vimix_plan_save: "正在保存分镜", vimix_plan_save_batch: "正在保存分镜", vimix_canvas_save: "正在整理人物与场景",
  vimix_canvas_bind: "正在更新画布", vimix_audio_get: "正在读取音轨", vimix_audio_analyze: "正在分析音频",
  vimix_audio_save: "正在保存音轨", vimix_image_design_save: "正在准备图片设计", skill_load: "正在读取创作规则",
  skill_resource_read: "正在读取创作规则", vimix_analysis_save: "正在保存视频分析", vimix_profile_save: "正在保存创作规则",
  vimix_media_evidence: "正在获取视频证据",
};

export const CHAT_PROCESS_LABELS = [...new Set([...Object.values(TOOL_LABELS), "正在连接模型", "正在思考", "正在生成回复",
  "正在编写分镜（未保存）", "模型正在自动重连", "本批输出未完成，草稿未保存", "本批参数未通过校验，草稿未保存",
  "本轮已完成", "本轮未完成", "本轮已停止"])];

function identifier(value: unknown): value is string {
  return typeof value === "string" && /^[A-Za-z0-9_-]{1,128}$/.test(value);
}

interface CallPreview { messageId: string; scanner: PlanArgumentScanner; name?: string }

/** Fixed public activities and bounded business previews. Provider/SDK internal text never enters this model. */
export class ChatPublicProcessState {
  private readonly activities: ChatProcessActivity[] = [];
  private readonly activityKeys = new Map<string, string>();
  private readonly calls = new Map<string, CallPreview>();
  private readonly shots = new Map<number, ChatDraftShot>();
  private started: number;
  private serial = 0;
  private activePhase: string | null = null;
  private title: string | null = null;
  private target: number | null = null;
  private savedShots = 0;
  private duration = 0;
  private complete = false;
  private terminal = false;

  constructor(private readonly secrets: readonly string[], private readonly planTools: readonly string[] = [],
    private readonly now: () => number = () => performance.now()) { this.started = now(); }

  apply(event: FoundationEvent): boolean {
    if (this.terminal) return false;
    const d = event.data;
    const message = identifier(d.messageId) ? d.messageId : "current";
    const callId = identifier(d.toolCallId) ? d.toolCallId : null;
    if (event.type === "assistant.message.started") return this.phase("正在连接模型", `connect:${message}`);
    if (event.type === "model.route.selected") return this.phase("正在连接模型", `route:${message}`);
    if (event.type === "assistant.reasoning.delta" && typeof d.text === "string" && d.text)
      return this.phase("正在思考", `think:${message}`);
    if (event.type === "assistant.message.delta" && typeof d.text === "string" && d.text)
      return this.phase("正在生成回复", `reply:${message}`);
    if (event.type === "tool.arguments.delta" && typeof d.text === "string" && d.text && callId && this.planTools.length) {
      let call = this.calls.get(callId);
      if (!call) {
        if (this.calls.size >= PLAN_PREVIEW_CALL_LIMIT) return false;
        call = { messageId: message, scanner: new PlanArgumentScanner() }; this.calls.set(callId, call);
      }
      if (!call.scanner.append(d.text)) return false;
      const mode = call.name ?? (this.planTools.includes("vimix_plan_save") ? undefined : "vimix_plan_save_batch");
      const preview = call.scanner.preview(this.secrets, mode);
      if (!preview) return call.scanner.isPlanShape(mode) ? this.phase("正在编写分镜（未保存）", `write:${callId}`) : false;
      const changed = this.preview(preview);
      return this.phase("正在编写分镜（未保存）", `write:${callId}`) || changed;
    }
    if (event.type === "assistant.message.committed" && object(d.message) && Array.isArray(d.message.content)) {
      let changed = false;
      for (const part of d.message.content) if (object(part) && part.type === "toolCall" && typeof part.name === "string") {
        if (!this.planTools.includes(part.name)) {
          if (identifier(part.id) && this.calls.has(part.id)) {
            this.calls.get(part.id)?.scanner.clear(); this.calls.delete(part.id);
            changed = this.phase("本批输出未完成，草稿未保存", `other:${part.id}`, "FAILED") || changed;
          }
          continue;
        }
        const preview = projectPlanArguments(part.arguments, this.secrets, part.name);
        if (preview) changed = this.preview(preview) || changed;
        if (identifier(part.id)) {
          const call = this.calls.get(part.id); if (call) call.name = part.name;
        }
      }
      return changed;
    }
    if (event.type === "assistant.message.discarded") {
      let draft = false;
      for (const [id, call] of this.calls) if (call.messageId === message) {
        call.scanner.clear(); this.calls.delete(id); draft = true;
      }
      this.finishRunning("FAILED");
      return this.phase(draft || this.shots.size ? "本批输出未完成，草稿未保存" : "模型正在自动重连",
        `discard:${message}`, "FAILED");
    }
    if (event.type === "model.recovery.scheduled") {
      this.finishRunning("FAILED");
      return this.phase("模型正在自动重连", `recovery:${this.serial}`);
    }
    if (["tool.dispatched", "tool.requested", "tool.started", "tool.input.updated", "tool.settled"].includes(event.type)
      && typeof d.name === "string" && Object.hasOwn(TOOL_LABELS, d.name)) {
      const key = `tool:${callId ?? d.name}`;
      let changed = false;
      if ((event.type === "tool.requested" || event.type === "tool.input.updated") && this.planTools.includes(d.name)) {
        const preview = projectPlanArguments(d.args, this.secrets, d.name);
        if (preview) changed = this.preview(preview) || changed;
      }
      if (event.type !== "tool.settled") return this.phase(TOOL_LABELS[d.name]!, key) || changed;
      const failed = d.isError === true || object(d.result) && d.result.isError === true;
      changed = this.setStatus(key, failed ? "FAILED" : "DONE") || changed;
      if (callId) { this.calls.get(callId)?.scanner.clear(); this.calls.delete(callId); }
      if (failed && this.planTools.includes(d.name))
        return this.phase("本批参数未通过校验，草稿未保存", `invalid:${callId ?? this.serial}`, "FAILED") || changed;
      return changed;
    }
    if (event.type === "run.status" && ["completed", "failed", "cancelled", "interrupted"].includes(String(d.status)))
      return this.finish(d.status === "completed" ? "completed" : d.status === "cancelled" ? "cancelled" : "failed");
    return false;
  }

  confirm(saved: { savedShots: number; durationSec: number; targetDurationSec: number | null; complete: boolean }): void {
    this.savedShots = saved.savedShots; this.duration = saved.durationSec;
    this.target = saved.targetDurationSec; this.complete = saved.complete;
  }

  finish(status: "completed" | "failed" | "cancelled" = "failed"): boolean {
    if (this.terminal) return false;
    this.terminal = true;
    this.finishRunning(status === "completed" ? "DONE" : "FAILED");
    for (const call of this.calls.values()) call.scanner.clear(); this.calls.clear();
    return this.phase(status === "completed" ? "本轮已完成" : status === "cancelled" ? "本轮已停止" : "本轮未完成",
      "terminal", status === "completed" ? "DONE" : "FAILED");
  }

  snapshot(): ChatPublicProcess {
    return { activities: this.activities.map(item => ({ ...item })), draft: this.shots.size || this.savedShots ? {
      title: this.title, targetDurationSec: this.target, savedShots: this.savedShots, durationSec: this.duration,
      complete: this.complete, shots: [...this.shots.values()].sort((a, b) => a.shotNo - b.shotNo).map(shot => ({ ...shot })),
    } : null };
  }

  clear(): void {
    for (const call of this.calls.values()) call.scanner.clear();
    this.calls.clear(); this.shots.clear(); this.activities.length = 0; this.activityKeys.clear();
    this.activePhase = null; this.title = null; this.target = null; this.savedShots = 0; this.duration = 0;
    this.complete = false; this.terminal = false; this.serial = 0; this.started = this.now();
  }

  private preview(preview: PlanArgumentPreview): boolean {
    let changed = false;
    if (preview.title !== null && preview.title !== this.title) { this.title = preview.title; changed = true; }
    if (preview.targetDurationSec !== null && preview.targetDurationSec !== this.target) { this.target = preview.targetDurationSec; changed = true; }
    for (const source of preview.shots) {
      const old = this.shots.get(source.shotNo);
      const otherBytes = [...this.shots.values()].reduce((sum, value) => sum + (value.shotNo === source.shotNo ? 0 : JSON.stringify(value).length + 1), 0);
      const otherText = [...this.shots.values()].reduce((sum, value) => sum + (value.shotNo === source.shotNo ? 0
        : SHOT_TEXT_FIELDS.reduce((count, key) => count + value[key].length, 0)), 0);
      // Reserve a small row for every remaining shot, so an early verbose page cannot hide the tail.
      const budget = Math.max(200, SHOTS_JSON_LIMIT - otherBytes - (120 - this.shots.size - (old ? 0 : 1)) * 200);
      const shot = { ...source };
      let size = JSON.stringify(shot).length;
      let textSize = SHOT_TEXT_FIELDS.reduce((sum, key) => sum + shot[key].length, 0);
      for (let trim = 0; (size > budget || textSize + otherText > PLAN_PREVIEW_TEXT_LIMIT) && trim < 5; trim++) {
        const longest = SHOT_TEXT_FIELDS.reduce((a, b) => shot[a].length >= shot[b].length ? a : b);
        const excess = Math.max(size - budget, textSize + otherText - PLAN_PREVIEW_TEXT_LIMIT);
        shot[longest] = shot[longest].slice(0, Math.max(0, shot[longest].length - excess)).replace(/[\uD800-\uDBFF]$/, "");
        size = JSON.stringify(shot).length;
        textSize = SHOT_TEXT_FIELDS.reduce((sum, key) => sum + shot[key].length, 0);
      }
      if (JSON.stringify(old) !== JSON.stringify(shot)) { this.shots.set(shot.shotNo, shot); changed = true; }
    }
    return changed;
  }

  private phase(label: string, key: string, status: ChatProcessActivity["status"] = "RUNNING"): boolean {
    if (this.activityKeys.has(key)) return false;
    const adjacent = this.activities.at(-1);
    if (label === "正在连接模型" && status === "RUNNING" && adjacent?.label === label && adjacent.status === "RUNNING") {
      this.activityKeys.set(key, adjacent.id); this.activePhase = key;
      while (this.activityKeys.size > 256) this.activityKeys.delete(this.activityKeys.keys().next().value!);
      return false;
    }
    if (this.activePhase) this.setStatus(this.activePhase, "DONE");
    const item: ChatProcessActivity = { id: `activity-${++this.serial}`, label, status,
      elapsedMs: Math.min(86_400_000, Math.max(0, Math.round(this.now() - this.started))) };
    this.activities.push(item); this.activityKeys.set(key, item.id); this.activePhase = status === "RUNNING" ? key : null;
    while (this.activities.length > 64) {
      const removed = this.activities.shift();
      for (const [oldKey, id] of this.activityKeys) if (id === removed?.id) this.activityKeys.delete(oldKey);
    }
    return true;
  }

  private setStatus(key: string, status: ChatProcessActivity["status"]): boolean {
    const id = this.activityKeys.get(key), at = this.activities.findIndex(item => item.id === id);
    if (at < 0 || this.activities[at]?.status === status) return false;
    this.activities[at] = { ...this.activities[at]!, status };
    if (this.activePhase === key && status !== "RUNNING") this.activePhase = null;
    return true;
  }

  private finishRunning(status: "DONE" | "FAILED"): void {
    for (let i = 0; i < this.activities.length; i++) if (this.activities[i]?.status === "RUNNING")
      this.activities[i] = { ...this.activities[i]!, status };
    this.activePhase = null;
  }
}
