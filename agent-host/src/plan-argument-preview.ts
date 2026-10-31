import type { ChatDraftShot } from "./contracts.js";
import { publicBusinessText } from "./chat-public-redaction.js";

export const PLAN_ARGUMENT_CHAR_LIMIT = 262_144;
export const PLAN_PREVIEW_CALL_LIMIT = 4;
export const PLAN_PREVIEW_TEXT_LIMIT = 80_000;

export function object(value: unknown): value is Record<string, unknown> {
  return value !== null && typeof value === "object" && !Array.isArray(value);
}

function number(value: unknown, min: number, max: number): value is number {
  return typeof value === "number" && Number.isFinite(value) && value >= min && value <= max;
}

export interface PlanArgumentPreview {
  title: string | null;
  targetDurationSec: number | null;
  startShot: number;
  shots: ChatDraftShot[];
}

function onlyBusinessShot(value: unknown): unknown {
  if (!object(value)) return null;
  const execution = object(value.execution) ? value.execution : {};
  return { durationSec: value.durationSec, prompt: value.prompt, copy: value.copy, subtitle: value.subtitle,
    audioNote: value.audioNote, execution: { firstFramePrompt: execution.firstFramePrompt,
      speech: Array.isArray(execution.speech) ? execution.speech.slice(0, 8).filter(object).map(cue => ({ text: cue.text })) : [] } };
}

export function projectPlanArguments(args: unknown, secrets: readonly string[], confirmedName?: string): PlanArgumentPreview | null {
  if (!object(args) || !Array.isArray(args.shots)) return null;
  if (args.finalBatch !== undefined && typeof args.finalBatch !== "boolean") return null;
  const batch = Number.isInteger(args.startShot) && number(args.startShot, 1, 120);
  const full = args.startShot === undefined && (args.title === undefined || typeof args.title === "string")
    && (args.script === undefined || typeof args.script === "string");
  if (confirmedName === "vimix_plan_save_batch" ? !batch : confirmedName === "vimix_plan_save" ? !full : !batch && !full) return null;
  const startShot = batch ? args.startShot as number : 1;
  const shots: ChatDraftShot[] = [];
  for (const raw of args.shots.slice(0, 120)) {
    if (startShot + shots.length > 120) break;
    // Schema-shaped preview only: a complete object is still unvalidated and remains WRITING.
    if (!object(raw) || !number(raw.durationSec, 1, 60) || !object(raw.execution)
      || typeof raw.prompt !== "string" || !raw.prompt.trim()
      || typeof raw.execution.firstFramePrompt !== "string" || !raw.execution.firstFramePrompt.trim()) return null;
    const speech = Array.isArray(raw.execution.speech) ? raw.execution.speech.slice(0, 8) : [];
    const copy = typeof raw.copy === "string" ? raw.copy
      : speech.filter(object).map(cue => typeof cue.text === "string" ? cue.text : "").join("");
    shots.push({ shotNo: startShot + shots.length, durationSec: raw.durationSec,
      visual: publicBusinessText(raw.execution.firstFramePrompt, 1000, secrets),
      action: publicBusinessText(raw.prompt, 1000, secrets), copy: publicBusinessText(copy, 1000, secrets),
      subtitle: publicBusinessText(raw.subtitle, 500, secrets), audioNote: publicBusinessText(raw.audioNote, 500, secrets), state: "WRITING" });
  }
  if (!shots.length) return null;
  return { title: typeof args.title === "string" ? publicBusinessText(args.title, 100, secrets) : null,
    targetDurationSec: number(args.targetDurationSec, 1, 7200) ? args.targetDurationSec : null, startShot, shots };
}

/** One pass over deltas. Only closed top-level shots are parsed; partial strings/objects are never published. */
export class PlanArgumentScanner {
  private buffer = "";
  private position = 0;
  private readonly stack: string[] = [];
  private quoted = false;
  private escaped = false;
  private stringStart = 0;
  private key = "";
  private keyExpected = false;
  private valueExpected = false;
  private valueStart = -1;
  private shotsDepth = -1;
  private seenShots = false;
  private shotStart = -1;
  private stopped = false;
  private readonly metadata: Record<string, unknown> = {};
  private readonly shots: unknown[] = [];

  append(text: string): boolean {
    if (this.stopped || this.buffer.length + text.length > PLAN_ARGUMENT_CHAR_LIMIT) { this.clear(); this.stopped = true; return false; }
    this.buffer += text;
    let changed = false;
    for (; this.position < this.buffer.length; this.position++) {
      const at = this.position, char = this.buffer[at]!;
      if (this.quoted) {
        if (this.escaped) { this.escaped = false; continue; }
        if (char === "\\") { this.escaped = true; continue; }
        if (char !== '"') continue;
        this.quoted = false;
        if (this.stack.length === 1 && this.keyExpected) {
          try { this.key = JSON.parse(this.buffer.slice(this.stringStart, at + 1)) as string; }
          catch { this.stopped = true; return false; }
          this.keyExpected = false;
        }
        continue;
      }
      if (char === '"') {
        this.quoted = true; this.stringStart = at;
        if (this.stack.length === 1 && this.valueExpected && this.valueStart < 0) this.valueStart = at;
        continue;
      }
      if (char === "{" || char === "[") {
        if (!this.stack.length) {
          if (char !== "{") { this.stopped = true; return false; }
          this.stack.push(char); this.keyExpected = true; continue;
        }
        if (this.stack.length === 1 && this.valueExpected && this.valueStart < 0) {
          this.valueStart = at;
          if (this.key === "shots" && char === "[") { this.shotsDepth = 2; this.seenShots = true; changed = true; }
        } else if (this.stack.length === this.shotsDepth && char === "{") this.shotStart = at;
        this.stack.push(char); continue;
      }
      if (char === "}" || char === "]") {
        if (this.stack.at(-1) !== (char === "}" ? "{" : "[")) { this.stopped = true; return false; }
        if (char === "}" && this.stack.length === this.shotsDepth + 1 && this.shotStart >= 0) {
          try {
            if (this.shots.length < 120) { this.shots.push(onlyBusinessShot(JSON.parse(this.buffer.slice(this.shotStart, at + 1)))); changed = true; }
          } catch { this.stopped = true; return false; }
          this.shotStart = -1;
        }
        if (this.stack.length === 1) changed = this.finishValue(at) || changed;
        if (this.stack.length === this.shotsDepth && char === "]") this.shotsDepth = -1;
        this.stack.pop();
        if (!this.stack.length) this.stopped = true;
        continue;
      }
      if (this.stack.length === 1) {
        if (char === ":" && this.key) { this.valueExpected = true; continue; }
        if (char === ",") {
          changed = this.finishValue(at) || changed;
          this.key = ""; this.keyExpected = true; this.valueExpected = false; this.valueStart = -1;
        } else if (this.valueExpected && this.valueStart < 0 && !/\s/.test(char)) this.valueStart = at;
      }
    }
    return changed;
  }

  preview(secrets: readonly string[], confirmedName?: string): PlanArgumentPreview | null {
    return projectPlanArguments({ ...this.metadata, shots: this.shots }, secrets, confirmedName);
  }

  isPlanShape(confirmedName?: string): boolean {
    if (!this.seenShots || this.metadata.finalBatch !== undefined && typeof this.metadata.finalBatch !== "boolean") return false;
    const batch = Number.isInteger(this.metadata.startShot) && number(this.metadata.startShot, 1, 120);
    const full = this.metadata.startShot === undefined && typeof this.metadata.title === "string"
      && (this.metadata.script === undefined || typeof this.metadata.script === "string");
    return confirmedName === "vimix_plan_save_batch" ? batch : confirmedName === "vimix_plan_save" ? full : batch || full;
  }

  clear(): void {
    this.buffer = ""; this.position = 0; this.stack.length = 0; this.shots.length = 0;
    this.quoted = false; this.escaped = false; this.stringStart = 0; this.key = ""; this.keyExpected = false;
    this.valueExpected = false; this.valueStart = -1; this.shotsDepth = -1; this.shotStart = -1;
    this.seenShots = false; this.stopped = false;
    for (const key of Object.keys(this.metadata)) delete this.metadata[key];
  }

  private finishValue(end: number): boolean {
    if (this.valueStart < 0 || !["title", "targetDurationSec", "startShot", "finalBatch", "script"].includes(this.key)) return false;
    try {
      const value: unknown = JSON.parse(this.buffer.slice(this.valueStart, end));
      // script is only a shape marker, never public text or retained after parsing.
      this.metadata[this.key] = this.key === "script" && typeof value === "string" ? "" : value;
      return true;
    } catch { return false; }
  }
}
