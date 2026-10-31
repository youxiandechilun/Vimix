import type { IsoTime, MicroString } from "./api";
import type { CreativeState, CreationOutputKind } from "./creative";
import type { ChatProcess } from "./chat-process";

/** 博主库、参考视频、评论、分析、素材、作品与工作台的接口类型。 */

export interface Creator {
  id: number;
  nickname: string;
  signature: string | null;
  homeUrl: string;
  avatarUrl: string | null;
  followerCount: number | null;
  videoCount: number | null;
  category: string | null;
  syncStatus: string;
  syncedAt: IsoTime | null;
  isDev: boolean;
  referenceCount: number;
  analyzedCount: number;
  ruleCount: number;
  tags: string[];
}

export interface SyncJob {
  id: number;
  status: string;
  requestedPages: number;
  fetchedCount: number;
  newCount: number;
  nextCursor: string | null;
  sourceAccountId: number | null;
  earliestPublishedAt: IsoTime | null;
  latestPublishedAt: IsoTime | null;
  hasMore: boolean | null;
  stopReason: string | null;
  errorMessage: string | null;
  sourceName: string;
  startedAt: IsoTime;
  finishedAt: IsoTime | null;
}

export interface CreatorDetail {
  creator: Creator;
  syncJobs: SyncJob[];
  series: string[];
}

export interface CreatorPreview {
  secUserId: string;
  nickname: string;
  signature: string | null;
  avatarUrl: string | null;
  followerCount: number | null;
  videoCount: number | null;
  guest: boolean;
  existingCreatorId: number | null;
  homeUrl: string;
}

export interface Tag {
  id: number;
  name: string;
  creatorCount: number;
}

export interface ConnectionStatus {
  status: "NONE" | "CONNECTED" | "NEEDS_RELOGIN";
  connectedAt: IsoTime | null;
  verifiedAt: IsoTime | null;
  accountCount: number;
  availableCount: number;
}

export interface SourceAccount {
  id: number;
  label: string;
  status: "PENDING" | "CONNECTED" | "NEEDS_RELOGIN" | "NEEDS_VERIFY" | "COOLDOWN";
  enabled: boolean;
  connectedAt: IsoTime;
  verifiedAt: IsoTime | null;
  lastUsedAt: IsoTime | null;
  lastError: string | null;
  verificationUrl: string | null;
}
export interface SourceAccountPolicy {
  strategy: "ROUND_ROBIN" | "FIXED";
  preferredAccountId: number | null;
  pausedUntil: IsoTime | null;
}
export interface SourceAccountPool {
  accounts: SourceAccount[];
  policy: SourceAccountPolicy;
  availableCount: number;
}

export interface ReferenceVideo {
  id: number;
  creatorId: number | null;
  sourceVideoId: string;
  sourceAuthorName: string | null;
  title: string;
  description: string | null;
  shareUrl: string;
  coverUrl: string | null;
  mediaUrl: string | null;
  mediaStatus: "NOT_FETCHED" | "FETCHED" | "FAILED" | "UNAVAILABLE";
  durationMs: number | null;
  publishedAt: IsoTime | null;
  likeCount: number | null;
  commentCount: number | null;
  shareCount: number | null;
  collectCount: number | null;
  metricsFetchedAt: IsoTime | null;
  contentType: string | null;
  seriesName: string | null;
  analysisStatus: "NONE" | "RUNNING" | "DONE" | "PARTIAL" | "FAILED";
  isDev: boolean;
}

export interface ReferencePlayback {
  url: string;
  local: boolean;
  expiresAt: IsoTime | null;
}

export interface Comment {
  id: number;
  sourceCommentId: string;
  parentSourceCommentId: string | null;
  authorName: string | null;
  avatarUrl: string | null;
  content: string;
  likeCount: number | null;
  replyCount: number | null;
  commentedAt: IsoTime | null;
  fetchedAt: IsoTime;
  isCreatorReply: boolean | null;
  creatorReplyBasis: string;
}

export interface CommentList {
  list: Comment[];
  total: number;
  coverage: { fetchedCount: number; hasMore: boolean | null; reportedTotal: number | null; sortBasis: string; fetchedAt: IsoTime | null };
  creatorComments: Comment[];
  creatorTotal: number;
}

export interface TaskRow {
  id: number;
  taskType: string;
  status: string;
  errorCode: string | null;
  errorMessage: string | null;
  progressDone: number | null;
  progressTotal: number | null;
  isDev: boolean;
  createdAt: IsoTime;
}

export interface AnalysisRow {
  id: number;
  referenceVideoId: number;
  versionNo: number;
  status: "COMPLETE" | "PARTIAL";
  contentType: string | null;
  summary: string | null;
  modelCode: string | null;
  editedByUser: boolean;
  isDev: boolean;
  createdAt: IsoTime;
}

/** 博主已分析视频的真实语音转写；正文不使用发布标题或描述代替。 */
export interface CreatorTranscript {
  referenceVideoId: number;
  analysisId: number;
  title: string;
  versionNo: number;
  text: string;
  truncated: boolean;
}

export interface AnalysisReport {
  coverage: string;
  /** 服务端实际取帧记录；旧报告未保存时不推测 frame-N 对应的时刻。 */
  visualCoverage?: {
    totalShots: number;
    sampledShots: number;
    describedShots: number;
    complete: boolean;
    frames: { label: string; shotIndex: number; atSec: number }[];
  } | null;
  /** 实际转写结果状态；旧版本报告未记录时缺省。 */
  transcription?: { available: boolean; note: string } | null;
  transcript: { startSec: number | null; endSec: number | null; text: string; source: string | null }[] | null;
  shots: { startSec: number | null; endSec: number | null; framing: string | null; subject: string | null; action: string | null;
    scene: string | null; subtitle: string | null; transition: string | null; evidenceFrame: string | null }[] | null;
  structure: { hook: string | null; progression: string | null; sellingPoints: string | null; ending: string | null } | null;
  template: string | null;
  findings: { claim: string; basis: "OBSERVED" | "COMMENT" | "INFERRED"; evidence: string | null }[] | null;
  uncertainties: string[] | null;
  /** 元素拆解（元素画布节点）；旧版本报告为 null。 */
  elements?: VideoElement[] | null;
}

export type ElementType = "CHARACTER" | "PRODUCT" | "SCENE" | "PLOT" | "VOICE" | "MUSIC" | "SFX";

export interface VideoElement {
  id: string;
  type: ElementType;
  name: string;
  description: string;
  shots: number[] | null;
  startSec: number | null;
  endSec: number | null;
  evidence: string | null;
}

export type ElementAction = "KEEP" | "REPLACE" | "REMOVE";

export interface ElementReplacement {
  kind: "ASSET" | "PROFILE" | "TEXT";
  id: number | null;
  name: string | null;
  /** 素材类型（IMAGE／AUDIO）或资料类型（PERSON／PRODUCT） */
  assetType: string | null;
  previewUrl: string | null;
  text: string | null;
  assetIds: number[];
}

export interface CanvasElementView {
  element: VideoElement;
  action: ElementAction;
  replacement: ElementReplacement | null;
  /** 选择基于旧分析版本，需要重新确认 */
  stale: boolean;
  assets?: CanvasElementAsset[];
  origin?: "MODEL" | "USER" | "PLACEHOLDER" | "REFERENCE";
  shotIds?: number[];
  planVersionId?: number | null;
}

export interface CanvasElementAsset { id: number; name: string; assetType: string; previewUrl: string | null }
export interface CanvasSelectedMaterial {
  kind: "ASSET" | "PROFILE"; id: number; name: string; type: string; previewUrl: string | null;
  assetIds: number[]; classified: boolean;
}
export interface CanvasElementDraft {
  id?: string; type: ElementType; name: string; description: string; assetIds: number[]; shotNos: number[];
}

export interface CanvasShot {
  no: number;
  startSec: number;
  endSec: number;
  caption: string | null;
  previewUrl: string | null;
}

export interface CanvasView {
  revision: string;
  creativeState: CreativeState;
  projectId: number;
  projectTitle: string;
  source: "REFERENCE" | "CREATION";
  projectMode: ProjectMode;
  referenceId: number | null;
  referenceTitle: string | null;
  durationMs: number | null;
  analysis: AnalysisRow | null;
  report: AnalysisReport | null;
  planId: number | null;
  planVersionNo: number | null;
  shots: CanvasShot[];
  elements: CanvasElementView[];
  selectedMaterials?: CanvasSelectedMaterial[];
}

export interface RuleBody {
  strategy: string | null;
  structure: string | null;
  audiovisual: string | null;
  variables: string | null;
  evidence: string | null;
  counterExamples: string | null;
  examples: string | null;
  checklist: string | null;
  confidence: "PRELIMINARY" | "STABLE" | null;
}

export interface RuleVersion {
  id: number;
  ruleId: number;
  versionNo: number;
  status: "DRAFT" | "ADOPTED" | "SUPERSEDED";
  skillMarkdown: string;
  sampleCount: number;
  author: "AGENT" | "USER";
  isDev: boolean;
  createdAt: IsoTime;
}

/** 规则版本生成的 SKILL.md；采用后的版本在创作对话中作为同名 Skill 加载。 */
export interface RuleSkill {
  name: string;
  source: string;
}

export interface RuleView {
  rule: { id: number; creatorId: number | null; referenceVideoId?: number | null; seriesName: string; currentVersionId: number | null };
  current: RuleVersion | null;
  versions: RuleVersion[];
}

export type AssetType = "IMAGE" | "VIDEO" | "AUDIO" | "TEXT";

export interface Asset {
  id: number;
  assetType: AssetType;
  name: string;
  description: string | null;
  url: string | null;
  textPreview: string | null;
  source: "UPLOAD" | "WORK_MOVE";
  sizeBytes: number | null;
  mimeType: string | null;
  width: number | null;
  height: number | null;
  durationMs: number | null;
  createdAt: IsoTime;
}

export interface AssetDetail {
  asset: Asset;
  textContent: string | null;
  references: { kind: "PROJECT" | "SHOT" | "PROFILE"; refId: number; label: string }[];
}

export interface ProfileView {
  profile: { id: number; profileType: "PERSON" | "PRODUCT"; name: string; description: string | null; factsText: string | null };
  items: { assetId: number; angleLabel: string | null; assetType: AssetType; assetName: string; url: string | null }[];
}

export interface PendingWorkCandidate {
  id: number;
  projectId: number;
  projectTitle: string;
  kind: "IMAGE" | "VIDEO" | "AUDIO" | "TEXT";
  title: string;
  shotNo: number | null;
  previewUrl: string | null;
  textContent: string | null;
  generatedAt: IsoTime;
  expiresAt: IsoTime;
  isDev: boolean;
  studio: boolean;
  canSave: boolean;
  unavailableReason: string | null;
  canDiscard: boolean;
  discardUnavailableReason: string | null;
}

export interface Work {
  id: number;
  workType: "IMAGE" | "VIDEO" | "TEXT" | "AUDIO";
  title: string;
  previewUrl: string | null;
  textContent: string | null;
  sourceGroupKey: string;
  sourceGroupName: string;
  sourceCreatorId: number | null;
  projectId: number | null;
  savedAt: IsoTime;
  expiresAt: IsoTime | null;
  permanent: boolean;
  graceDays: number;
  purgeAt: IsoTime | null;
  status: "ACTIVE" | "PERMANENT" | "RECOVERABLE" | "PURGE_PENDING" | "PURGED" | "USER_DELETED" | "MOVED";
  movedAssetId: number | null;
  isDev: boolean;
  projectTitle: string | null;
  durationMs: number | null;
}

export interface WorkGroup {
  audioCount: number;
  sourceGroupKey: string;
  sourceGroupName: string;
  sourceCreatorId: number | null;
  imageCount: number;
  videoCount: number;
  textCount: number;
  recoverableCount: number;
}

export interface WorkEvent {
  id: number;
  eventType: string;
  oldExpiresAt: IsoTime | null;
  newExpiresAt: IsoTime | null;
  oldPurgeAt: IsoTime | null;
  newPurgeAt: IsoTime | null;
  createdAt: IsoTime;
}

export interface Notification {
  id: number;
  eventType: string;
  title: string;
  body: string;
  createdAt: IsoTime;
  readAt: IsoTime | null;
}

export type ProjectMode = "SAME_STYLE" | "REFERENCE";
export type ProjectWorkspace = "WORKBENCH" | "STUDIO";
export type ReplaceMode = "NONE" | "PERSON" | "PRODUCT" | "BOTH";

export interface ArchivedChat {
  id: number;
  title: string;
  creatorId: number | null;
  mode: ProjectMode;
  updatedAt: IsoTime;
  archivedAt: IsoTime;
}

export interface ChatArchiveResult {
  id: number;
  archived: boolean;
  archivedAt: IsoTime | null;
}

export interface Project {
  id: number;
  workspace?: ProjectWorkspace;
  creatorId: number | null;
  mode: ProjectMode;
  replaceMode: ReplaceMode;
  title: string;
  status: string;
  referenceVideoId: number | null;
  ruleVersionId: number | null;
  draftText: string | null;
  textModelId: number | null;
  reasoningEffort: string | null;
  createdAt: IsoTime;
  updatedAt: IsoTime;
}

export interface Selection {
  projectId: number;
  itemType: "REFERENCE" | "ANALYSIS" | "RULE" | "ASSET" | "PROFILE";
  itemId: number;
}

export type VideoAspectRatio = "9:16" | "16:9";

export interface PlanSummary {
  outputKind?: CreationOutputKind;
  aspectRatio?: VideoAspectRatio;
  id: number;
  versionNo: number;
  title: string;
  status: "DRAFT" | "CONFIRMED" | "SUPERSEDED";
  shotCount: number;
  totalDurationMs: number;
  isDev: boolean;
}

export interface RepeatConfig {
  projectId: number;
  enabled: boolean;
  planVersionId: number;
  imageModelId: number | null;
  videoModelId: number | null;
  maxMicro: MicroString;
  pauseOnMissingAsset: boolean;
  pauseOnCapabilityChange: boolean;
}

export interface ProjectDetail {
  project: Project;
  selections: Selection[];
  latestPlan: PlanSummary | null;
  repeatConfig: RepeatConfig | null;
}

export interface CandidateView {
  id: number;
  kind: "IMAGE" | "VIDEO" | "TEXT" | "AUDIO";
  title: string;
  shotNo: number | null;
  url: string | null;
  status: "PENDING" | "AVAILABLE" | "DISCARDED" | "EXPIRED" | "SAVED";
  selectedForCompose: boolean;
  planVersionId: number | null;
  shotId: number | null;
  canRestore: boolean;
  restoreUnavailableReason: string | null;
  selectedForVideo: boolean;
  expiresAt: IsoTime;
  isDev: boolean;
}

export interface AutomaticRepairStatus {
  sourceTaskId: number;
  state: "READY" | "WATCHING" | "PLANNING" | "SUBMITTING" | "GENERATING" | "SUCCEEDED" | "FAILED" | "NEEDS_CONFIRMATION" | "NOT_NEEDED";
  canStart: boolean;
  planTaskId: number | null;
  correctedPlanId: number | null;
  generationTaskId: number | null;
  composeTaskId: number | null;
  maxMicro: string | number;
  spentMicro: string | number;
  errorMessage: string | null;
}

export interface TaskView {
  canAutoRepair?: boolean;
  errorCode?: string | null;
  audioTimingRepair?: { shotNo: number; windowDurationMs: number; actualDurationMs: number | null;
    shotDurationMs: number | null; startMs: number; endMs: number; speed: number; suggestedSpeed: number | null; autoAdaptable?: boolean } | null;
  qualityReviews?: VideoQualityReview[];
  outputKind?: CreationOutputKind;
  id: number;
  taskType: string;
  planVersionId: number | null;
  generationStage: GenerationStage | null;
  canResume?: boolean;
  resumeUnavailableReason?: string | null;
  continuationTaskId?: number | null;
  canRecoverResult?: boolean;
  recoveryInProgress?: boolean;
  recoveredResultCount?: number;
  recoveryNote?: string | null;
  status: string;
  progressDone: number | null;
  progressTotal: number | null;
  errorMessage: string | null;
  progressText: string | null;
  steps: { stepNo: number; stepType: string; shotNo: number | null; status: string; errorCode?: string | null; errorMessage: string | null; resultRecovered?: boolean }[];
  candidates: CandidateView[];
  isDev: boolean;
}

export interface TaskResultRecovery {
  taskId: number;
  items: { stepNo: number; status: "RECOVERED" | "RUNNING" | "UNKNOWN" | "FAILED" | "CHECKING" | "UNAVAILABLE";
    candidateId: number | null; message: string; retrievedAt: IsoTime | null; expiresAt: IsoTime | null }[];
}

export interface MessageAttachment {
  id: number;
  name: string;
  assetType: AssetType;
  mimeType: string | null;
  url: string | null;
  thumbnailUrl: string | null;
}

export interface MessageView {
  id: number;
  role: "USER" | "AGENT";
  kind: "TEXT" | "PLAN" | "OUTLINE" | "TASK" | "NOTICE";
  content: string;
  status: string;
  createdAt: IsoTime;
  plan: PlanSummary | null;
  task: TaskView | null;
  chatTask: TaskView | null;
  attachments?: MessageAttachment[];
  process?: ChatProcess | null;
  outline?: QuickOutline | null;
}

export interface QuickOutline {
  id: number;
  projectId: number;
  title: string;
  summary: string;
  script: string;
  scriptSource: "INHERITED" | "PROVIDED" | "GENERATED_FROM_SEGMENTS";
  targetDurationSec: number;
  aspectRatio: "9:16" | "16:9";
  segments: { title: string; content: string; startSec: number; endSec: number }[];
  keepNotes: string;
  changeNotes: string;
  detailTaskId: number | null;
  detailedPlanId: number | null;
  detailStatus: "IDLE" | "RUNNING" | "SUCCEEDED" | "FAILED" | "CANCELLED";
}

export interface Shot {
  executionJson?: string | null;
  id: number;
  planVersionId: number;
  shotNo: number;
  durationMs: number;
  visual: string;
  copyText: string | null;
  subtitle: string | null;
  audioNote: string | null;
  generationMethod: "TEXT_TO_IMAGE" | "IMAGE_EDIT" | "IMAGE_TO_VIDEO" | "VIDEO_TO_VIDEO" | "TEXT_TO_VIDEO" | "REFERENCE_TO_VIDEO";
  prompt: string;
  sourceRange: string | null;
  needsUpdate: boolean;
}

export interface PlanDetail {
  plan: { id: number; projectId: number; outputKind?: CreationOutputKind; aspectRatio?: VideoAspectRatio | "1:1" | "2:1"; versionNo: number; status: "DRAFT" | "CONFIRMED" | "SUPERSEDED"; title: string;
    topic: string | null; scriptText: string; voicePlan: string | null; subtitlePlan: string | null; keepNotes: string | null;
    changeNotes: string | null; author: string; isDev: boolean; createdAt: IsoTime; confirmedAt: IsoTime | null };
  shots: Shot[];
  shotAssets: Record<string, number[]>;
  /** Explicit first-frame bindings; shotAssets contains auxiliary reference images. */
  firstFrameAssets?: Record<string, number>;
  studioAssetItems?: Record<string, { shotId: number; assetKey: string; identitySourceShotId: number | null; aspectRatio: string }>;
}

export interface QuoteLine {
  kind: "IMAGE" | "VIDEO" | "SPEECH";
  modelId: number;
  modelName: string;
  priceVersionId: number;
  unitPriceMicro: MicroString;
  units: number;
  subtotalMicro: MicroString;
  isDev: boolean;
  source: string;
}

export type GenerationStage = "IMAGES" | "VIDEOS" | "AUTO" | "CONTINUOUS" | "SMART" | "DIRECT_VIDEO";
export interface ImageSelection { shotId: number; candidateId: number }

export interface Quote {
  review?: VideoReviewQuote | null;
  planVersionId: number;
  stage: GenerationStage;
  lines: QuoteLine[];
  totalMicro: MicroString;
  availableMicro: MicroString;
  shortfallMicro: MicroString;
  blockers: string[];
  units: { stepNo: number; stepType: string; shotNo: number; shotId: number; method: string; inputCandidateId: number | null;
    inputAssetId?: number | null; referenceAssetIds?: number[] }[];
}

export interface VideoReviewQuote {
  modelId: number; modelName: string; priceVersionId: number; unitBudgetMicro: MicroString; units: number;
  maxMicro: MicroString; reasoningEffort: string | null; fingerprint: string; isDev: boolean;
}
export interface VideoExecution {
  transition: "REBUILD" | "CONTINUE"; scene: string; camera: string; firstFramePrompt: string;
  shotSize?: string; cameraPosition?: string;
  startState: string; endState: string; motionRequired: boolean;
  continuity?: { type: "DIRECT" | "TRAVEL" | "CUT"; fromScene: string; toScene: string;
    route?: string; cause?: string; result?: string; cutReason?: string } | null;
  speech: { speaker: string; voice: string; text: string; startMs: number; endMs: number; speed?: number;
    source: "NATIVE" | "SYNTHESIZED"; kind: "NARRATION" | "DIALOGUE" | "OFFSCREEN_DIALOGUE" }[];
  effects: { type: "MONOCHROME"; startMs: number; endMs: number }[];
  acceptance: string[];
}
export interface VideoQualityReview {
  stepId: number; stepNo: number; shotNo: number | null; state: string;
  report: { verdict: "PASS" | "REWORK" | "NEEDS_REVIEW"; summary: string;
    checks: { name: string; result: string; detail: string }[] } | null;
}

export interface ContextEstimate {
  modelName: string | null;
  contextWindow: number | null;
  maxOutputTokens: number | null;
  estimatedTokens: number | null;
  estimatedRatio: number | null;
  basis: string;
  lastRequest: { inputTokens: number | null; outputTokens: number | null; cacheReadTokens: number | null; at: IsoTime } | null;
  measuredAt: IsoTime;
}
