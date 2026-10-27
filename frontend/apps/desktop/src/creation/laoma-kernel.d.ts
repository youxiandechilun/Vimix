/**
 * Original client 0.1.219 data contract. Source: chunk-EHNCYQAV.js
 * SHA256 403be6d6ad5f49f4eedcd1fc3339beefb64476fe4284dcb0da75eb7f1b6925e0.
 * These are original names and units, not CreationShot aliases. Unknown persisted
 * fields remain on raw snapshots; the original normalizers deliberately whitelist
 * fields at request/model boundaries.
 */
export interface LaomaSegmentSettings {
  duration: 15 | 30;
  timingMode: "fixed" | "intelligent";
  density: "compact" | "relaxed";
  speechRate?: "fast";
  promptTemplate?: "short-drama-15" | "short-drama-30";
  promptTemplateRevision?: 2 | 3 | 4;
}
export interface LaomaAssetInput {
  id: string;
  name: string;
  description: string;
  aliases?: string[];
  voiceDescription?: string;
  identityId?: string;
  lookStage?: string;
  lookEvidence?: string;
  imageUrl?: string;
  referenceImages?: string[];
}
export interface LaomaSegmentInput {
  script: string;
  characters: LaomaAssetInput[];
  scenes: LaomaAssetInput[];
  props: LaomaAssetInput[];
  settings?: LaomaSegmentSettings;
  visualStyle?: string;
}
export interface LaomaContinuityState {
  start: string;
  end: string;
  domain: string;
  changeAt: "start" | "end" | "none";
  evidence: string;
}
export interface LaomaCharacterLook { character: string; assetName: string }
export interface LaomaStructuredPrompt {
  characters: string[];
  scenes: string[];
  props: string[];
  voiceBindings: { character: string; voice: string }[];
  characterLooks?: LaomaCharacterLook[];
  sceneState: string;
  performance: string;
  continuity: string;
  visualStyle: string;
  globalRules: string;
}
export interface LaomaTimelineBeat {
  startSeconds: number;
  endSeconds: number;
  shotSize: string;
  camera: string;
  action: string;
  dialogue?: string;
  speaker?: string;
  continuityState?: LaomaContinuityState;
  verifiedSourceAction?: string;
  actionContinuation?: boolean;
  director15Pace?: "careful" | "normal" | "brisk" | "fluent";
  direction?: { pauseSeconds?: number; performance?: string; [originalDirection: string]: unknown };
  /** Numbered source references in model replies, before the source validator fills text. */
  actionIds?: number[];
  dialogueIds?: number[];
  [persistedField: string]: unknown;
}
export interface LaomaRawShot {
  title: string;
  sceneName: string;
  visual: string;
  dialogue: string;
  prompt: string;
  durationSeconds: number;
  timeline: LaomaTimelineBeat[];
  structuredPrompt?: LaomaStructuredPrompt;
  [persistedField: string]: unknown;
}
export interface LaomaPackResult {
  version: 1;
  durationSeconds: number;
  /** Immutable source-model snapshot, before local packing. */
  rawShots: LaomaRawShot[];
  shots: LaomaRawShot[];
}
export interface LaomaPackOptions {
  maximumDurationSeconds?: number;
  preferDialogueContinuity?: boolean;
  continuousSceneTransition?: (previous: LaomaRawShot, next: LaomaRawShot) => boolean;
  boundary?: (previous: LaomaRawShot, next: LaomaRawShot) => boolean;
  beatBoundary?: (previous: LaomaTimelineBeat, next: LaomaTimelineBeat) => boolean;
  /** Callbacks are the original algorithm's extension points. */
  [originalOption: string]: unknown;
}
export interface LaomaParseOptions {
  workingTimelineLimit?: number;
  allowSceneCuts?: boolean;
  allowDirector15Pace?: boolean;
}
export interface LaomaDirectorProject {
  scriptText: string;
  characters: LaomaAssetInput[];
  scenes: LaomaAssetInput[];
  props: LaomaAssetInput[];
  visualStyle?: string;
}
export interface LaomaPersistedShot extends LaomaRawShot {
  id: string;
  episodeId?: string;
  imageUrl?: string;
  videoTaskId?: string;
  referenceImages?: string[];
  linkedAssetIds?: string[];
  excludedAssetIds?: string[];
  automaticAssetIds?: string[];
}
export interface LaomaDirectorContext {
  sourceScope?: { source: string; start: number; end: number };
  [originalContext: string]: unknown;
}
export interface LaomaDialogueUnit { id: number; speaker: string; text: string }
export interface LaomaSourcePlan {
  dialogueUnits: LaomaDialogueUnit[];
  actionUnits: { id: number; text: string; subject?: string; phase?: string; [sourceField: string]: unknown }[];
  sourceOrder: { id: number; kind: "action" | "dialogue" }[];
  omittedStages: { text: string; [sourceField: string]: unknown }[];
  [sourceField: string]: unknown;
}
export function normalizeSegmentSettings(value: unknown): LaomaSegmentSettings;
export function normalizeSegmentInput(value: unknown): LaomaSegmentInput;
export function parseStructuredShots(json: string, targetSeconds: number, strict?: boolean,
  maxShots?: number, options?: LaomaParseOptions): LaomaRawShot[];
export function packStoryboards(shots: LaomaRawShot[], targetSeconds: number, maxTimelineSegments?: number,
  intelligent?: boolean, onSources?: (sourceIndices: number[]) => void, options?: LaomaPackOptions): LaomaPackResult;
export function buildDirectorPrompt(project: LaomaDirectorProject, script: string, targetSeconds: number,
  template: string, previousShots: LaomaRawShot[], precedingScript?: string, numberedActions?: boolean,
  sourceContext?: string, context?: LaomaDirectorContext): { system: string; content: string };
export function countSpokenCharacters(text: string): number;
export function speechDurationTicks(text: string): number;
export function dialogueCapacity(seconds: number): number;
export function splitDialogueAtoms(text: string, capacity: number, count?: (text: string) => number): string[];
export function renderStructuredPrompt(shot: LaomaRawShot, template?: string): string;
export function hasModifiedFullPrompt(shot: LaomaRawShot): boolean;
export function automaticAssetIds(project: LaomaDirectorProject, shot: LaomaRawShot): string[];
export function parseSourceDialogue(script: string, characterNames: string[], strict?: boolean): { speaker: string; text: string }[];
export function buildDialogueUnits(dialogue: { speaker: string; text: string }[], targetSeconds: number): LaomaDialogueUnit[];
export function buildSourcePlan(script: string, characterNames: string[], dialogue: { speaker: string; text: string }[], units: LaomaDialogueUnit[], strict?: boolean): LaomaSourcePlan;
export function restoreSourceActions(json: string, sourcePlan: LaomaSourcePlan, assets?: { characters: string[]; props: string[] }): string;
export function restoreDialogueIds(json: string, units: LaomaDialogueUnit[]): string;
export function normalizeVoiceReferences(value: unknown): { characterId: string; url: string; name: string; durationSeconds: number }[];
/** Original qn accepts complete shots, timeline beats, or continuity snapshots. */
export function hasBeatBoundary(previous: LaomaRawShot | LaomaTimelineBeat | LaomaContinuityState,
  next: LaomaRawShot | LaomaTimelineBeat | LaomaContinuityState): boolean;
export function modelMinimumDuration(modelId: string): number;
/** Original Xu. UI must not invent permission to set overwriteManualPrompt. */
export function patchOriginalShot<T extends LaomaRawShot>(shot: T, patch: Partial<T>,
  options?: { overwriteManualPrompt?: boolean; sceneAssets?: LaomaAssetInput[] }): T;
/** LC.G uses this actual prompt prefix; it is independent of the current template selection. */
export function hasDirectorDesignPrefix(prompt?: string): boolean;
/** Untyped source binding namespace for separately verified original feature facades.
 * Includes Ht/Xa/hl/oi/ul/fl/At/na for the asset-design facade. Constants and
 * functions coexist, so each feature narrows its own original binding contract.
 */
export const ORIGINAL_SHARED: Readonly<Record<string, unknown>>;
export const ORIGINAL_KERNEL_SOURCE: Readonly<{ version: string; sha256: string; member: string }>;
