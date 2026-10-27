import type { LaomaDirectorProject, LaomaPackResult, LaomaPersistedShot, LaomaRawShot, LaomaSegmentSettings, LaomaSourcePlan } from "./laoma-kernel.js";

export interface LaomaOriginalInferenceInput {
  project: LaomaDirectorProject & { id?: string };
  chunk: string;
  duration: number;
  template: string;
  modelId: string;
  singleRequestKey: string;
  sourceScope?: { source: string; start: number; end: number };
  sourceSetupProofs?: unknown;
  previous?: LaomaRawShot[];
  precedingScript?: string;
  precedingSource?: string;
  requireContinuity?: boolean;
  requireSourceActions?: boolean;
  signal: AbortSignal;
  recovery?: Map<string | number, unknown>;
  resumeExisting?: boolean;
}
export interface LaomaOriginalResult extends LaomaPackResult {
  mode?: "director15" | "director-staged";
  notices?: { index: number; issue: string; suggestion: string }[];
}
export interface LaomaOriginalTransportOptions {
  signal?: AbortSignal;
  singleRequestKey?: string;
  maxOutputTokens?: number;
  resumeOnly?: boolean;
  [originalOption: string]: unknown;
}
export type LaomaOriginalTransport = (modelId: string, system: string, content: string,
  options?: LaomaOriginalTransportOptions) => Promise<{ content: string }>;
export function buildDirector15Prompt(input: LaomaOriginalInferenceInput): {
  system: string; content: string; cues: unknown[]; sourcePlan: LaomaSourcePlan; countGuidance: unknown;
};
export function parseDirector15(input: LaomaOriginalInferenceInput, transport: LaomaOriginalTransport,
  options?: { normalizeSourceDirections?: boolean }): Promise<LaomaOriginalResult>;
export function parseLegacy(input: LaomaOriginalInferenceInput, transport: LaomaOriginalTransport,
  depth: number, repairBudget: { remaining: number }): Promise<LaomaOriginalResult>;
export function normalizeStagedShots(project: LaomaDirectorProject, rawShots: LaomaRawShot[], settings: LaomaSegmentSettings): LaomaRawShot[];
export type LaomaOriginalProject = LaomaDirectorProject & { storyboards: LaomaPersistedShot[] };
export interface LaomaReorderNode { id: number; action: string; evidence: string; dialogue: string; speaker: string; originalSegment: number; phase: "start" | "end" | "none" }
export interface LaomaReorderContext {
  system: string;
  content: string;
  context: Record<string, unknown>;
  tasks: { shot: number; duration: number; nodes: LaomaReorderNode[] }[];
  plan: LaomaSourcePlan;
  cues: { speaker: string; text: string }[];
}
/** Original R5. Indices are zero based, maximum eight distinct existing shots. */
export function buildReorderPrompt(project: LaomaOriginalProject, indices: number[]): LaomaReorderContext;
/** Original bC. Node text, phase, evidence and speaker are restored by the parser. */
export function parseReorderReply(rawText: string, project: LaomaOriginalProject, context: LaomaReorderContext, newId?: () => string):
  { shots: LaomaPersistedShot[]; repaired: number[]; mediaAffected: number[] };
export interface LaomaReorderReceipt { content: string; validationError?: string }
export interface LaomaReorderResult { shots: LaomaPersistedShot[]; repaired: number[]; mediaAffected: number[] }
/** Original yC: preserves validated tasks for its second attempt, never applies a partial draft. */
export function runReorder(input: { project: LaomaOriginalProject; indices: number[]; modelId: string; signal: AbortSignal;
  onReceipt?: (receipts: LaomaReorderReceipt[]) => void; validate(shots: LaomaPersistedShot[]): void | Promise<void> },
  transport: LaomaOriginalTransport): Promise<LaomaReorderResult>;
/** Original hC. Kept for direct baseline/differential verification. */
export function repairLocal(project: LaomaOriginalProject, duration: number, newId?: () => string):
  { shots: LaomaPersistedShot[]; retained: number; changed: number };
/** Original t0; preserves original prompt/quoted dialogue during image numbering. */
export function buildVideoBindings(project: LaomaDirectorProject, shot: LaomaRawShot, prompt: string, actualTail?: string,
  options?: { requireImages?: boolean; modelId?: string }): {
    images: { url: string; labels: string[] }[];
    prompt: string;
    droppedProps: number;
    bindings: { assetId: string; kind: "characters" | "scenes" | "props"; name: string; imageIndex: number; url: string }[];
    warnings: string[];
  };
