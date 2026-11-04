/** Editable studio data. IDs belong to this studio document, not global asset IDs. */
export type CreationAssetKind = "character" | "scene" | "prop";

export interface CreationAsset {
  id: string;
  kind: CreationAssetKind;
  name: string;
  description: string;
  identityId?: string;
  lookStage?: string;
  lookEvidence?: string;
  voiceDescription?: string;
  /** A fixed identity/setting cannot be edited, replaced or regenerated until explicitly unlocked. */
  identityLocked?: boolean;
  imageUrl?: string;
  /** User reference input is separate from the finished project cover. */
  /** Candidate already adopted as this cover; prevents repeat adoption after refresh. */
  imageCandidateId?: number;
  mainReferenceAssetId?: number;
  mainReferenceImageUrl?: string;
  /** Provenance of a finished setting image; absent for legacy reference-only links. */
  imageSource?: "UPLOAD" | "LIBRARY" | "GENERATED";
  /** Optional link to an uploaded Vimix asset. */
  assetId?: number;
  /** Auxiliary image assets, in the same order as referenceImages; separate from the fixed primary image. */
  referenceAssetIds?: number[];
  referenceImages?: string[];
  /** Original client image-layout selection; independent from supplementary visual requirements. */
  layoutStyle?: string;
  imageAspectRatio?: "1:1" | "2:1" | "3:4" | "4:3" | "16:9" | "9:16";
  imagePrompt?: string;
}

export interface ScriptBeat {
  id: string;
  kind: "dialogue" | "action";
  text: string;
  speaker?: string;
  sceneName: string;
  sourceOrder: number;
  episodeId?: string;
  characters?: string[];
  characterLooks?: Record<string, string>;
  /** Explicit action duration; otherwise the local planner uses a stated estimate. */
  durationSeconds?: number;
}

export interface ScreenplayParseResult {
  beats: ScriptBeat[];
  assets: CreationAsset[];
  warnings: string[];
}

export interface CreationTimelineBeat {
  startSeconds: number;
  endSeconds: number;
  dialogue: string;
  action: string;
  speaker?: string;
  sourceBeatId: string;
  /** UTF-16 offsets in the corresponding ScriptBeat.text. */
  sourceStart: number;
  sourceEnd: number;
  actionContinuation: boolean;
}

export interface StudioFirstFrameDecision {
  mode: "DIRECT" | "GENERATE" | "PREVIOUS_TAIL";
  reason: string;
}

export interface CreationShot {
  id: string;
  order: number;
  title: string;
  sceneName: string;
  episodeId?: string;
  characters: string[];
  characterLooks: Record<string, string>;
  durationSeconds: number;
  shotSize?: string;
  /** Camera movement, independent from framing and camera position. */
  camera?: string;
  cameraPosition?: string;
  visual: string;
  /** Complete 0-second still-image prompt; never mixed with temporal video direction. */
  firstFramePrompt?: string;
  dialogue: string;
  timeline: CreationTimelineBeat[];
  sourceBeatIds: string[];
  transition: "rebuild" | "continue";
  startState: string;
  endState: string;
  /** Supplementary direction for old drafts, or the exact complete prompt when promptOverride is true. */
  prompt?: string;
  /** Manual full prompt: no automatic preamble, style, reference labels, or suffix is appended. */
  promptOverride?: boolean;
  /** Per-shot video direction authored by the accepted AI storyboard result. */
  videoPrompt?: string;
  /** Compact authoring freshness marker; never a media/billing authorization. */
  videoPromptSourceKey?: string;
  /** Independent video prompt result. The decision shares its source key. */
  firstFrameDecision?: StudioFirstFrameDecision;
  /** Explicit local asset IDs augment automatic matching; exclusions take priority. */
  linkedAssetIds?: string[];
  excludedAssetIds?: string[];
  imageUrl?: string;
  videoUrl?: string;
  /** Owned preview media, including imported originals; these are not executable generation candidates. */
  imageAssetId?: number;
  videoAssetId?: number;
  imageCandidateId?: number;
  videoCandidateId?: number;
  /** A real controlled first-frame image, bound to the exact authored shot input. */
  firstFrameAssetId?: number;
  firstFrameUrl?: string;
  firstFrameSignature?: string;
  /** Absent in v1 drafts; v2 uses canonical video input, v3 identifies the
   * unchanged still input independently from generated video direction. */
  firstFrameSignatureVersion?: 2 | 3;
  /** A manual/independent still is different from the actual preceding video's tail. */
  firstFrameSource?: "MANUAL" | "GENERATED" | "PREVIOUS_TAIL";
  firstFrameSourceCandidateId?: number;
}

export interface ShotAssetBinding {
  assetId: number;
  /** Multiple roles may intentionally use one uploaded file. */
  assets: CreationAsset[];
  labels: string[];
}

export interface StoryboardBuildOptions {
  targetDurationSeconds?: number;
  maxSegments?: number;
  charactersPerSecond?: number;
}

export interface DialogueValidation {
  valid: boolean;
  errors: string[];
}

export interface ImagePromptInput {
  description: string;
  style?: string;
  composition?: string;
  lighting?: string;
  avoidText?: boolean;
}
