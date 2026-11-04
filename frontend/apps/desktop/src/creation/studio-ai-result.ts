import { canCarryPreviousTail, parseScreenplay, validateDialogueCoverage } from "./algorithms";
import { readStudio, type StudioDocument } from "./studio-document";
import type { CreationAsset, CreationAssetKind, CreationShot, ScriptBeat, StudioFirstFrameDecision } from "./types";
import type { FrozenOriginalStudioRequest } from "./studio-original-operation";
import { originalProjectionCurrent, type OriginalStoryboardState } from "./original-storyboard-state";
import type { CalibrationResult } from "./original-storyboard-calibration";
import { attachCompatibleStoryboardState } from "./compatible-storyboard";
import { flatShotEditConflict } from "./shot-edit-conflict";
import { validatedScriptCreationBrief, type ScriptCreationBrief } from "./script-creation";
import { assertStudioDurationTotal, assertStudioTargetDuration, studioTargetDurationSeconds } from "./studio-target-duration";
import { bindStudioVideoPrompts, videoPromptSourceKey } from "./studio-video-prompt-source";
import { canUseStudioPreviousTail, isStudioFirstFrameDecision } from "./studio-first-frame-decision";
import { videoSettings } from "./laoma-video-settings";

export const STUDIO_AI_OPERATIONS = ["SCRIPT_RECOMMEND", "SCRIPT_CREATE", "ASSETS", "ORIGINAL_ASSETS", "ORIGINAL_ASSET_COVERAGE", "ORIGINAL_ASSET_DESCRIPTION", "STORYBOARD", "ORIGINAL_STORYBOARD", "ORIGINAL_STORYBOARD_REORDER", "ORIGINAL_STORYBOARD_CALIBRATION", "ASSET_DESCRIPTION", "ASSET_AUDIT", "STORYBOARD_SPLIT", "STORYBOARD_DETAIL", "STORYBOARD_REFINE", "STORYBOARD_REGENERATE", "VIDEO_PROMPT"] as const;
export type StudioAiOperation = typeof STUDIO_AI_OPERATIONS[number];
export interface StudioAiQuoteRequest { operation: StudioAiOperation; textModelId: number | null; reasoningEffort: string | null; maxPoints: number | null; parentTaskId?: number }
export interface StudioAiRunRequest extends StudioAiQuoteRequest { textModelId: number; maxPoints: number; expectedRevision: number; clientRequestId: string; priceVersionId: number; targetAssetId?: string; targetShotIds?: string[]; originalRequest?: FrozenOriginalStudioRequest }
export interface StudioAiDescriptionTarget { id: string; kind: CreationAssetKind; name: string; description: string }
export interface StudioAiQuote extends StudioAiQuoteRequest {
  textModelId: number; maxPoints: number;
  modelName: string; priceVersionId: number; rateUncachedInput: number; rateOutput: number;
  rateCacheRead: number; rateCacheWrite: number; isDev: boolean;
  continuationRequestId?: string; continuationBudgetMicro?: number;
}
export interface StudioAiAsset {
  kind: CreationAssetKind; name: string; description: string; sourceText: string;
  identityName?: string; lookStage?: string; voiceDescription?: string;
}
export interface StudioAiSource { beatId: string; start: number; end: number; startSeconds: number; endSeconds: number }
export interface StudioAiShot {
  id?: string;
  title: string; scene: string; visual: string; durationSeconds: number; characters: string[];
  firstFramePrompt?: string;
  videoPrompt?: string;
  firstFrameDecision?: never;
  shotSize?: string; camera?: string; cameraPosition?: string;
  props?: string[]; linkedAssetIds?: string[]; characterLooks?: Record<string,string>;
  startState: string; endState: string; transition: "rebuild" | "continue"; sources: StudioAiSource[];
}
export interface StudioAiVideoPromptShot {
  id: string; videoPrompt: string;
  firstFrameDecision?: StudioFirstFrameDecision;
  title?: never; scene?: never; visual?: never; durationSeconds?: never; sources?: never;
}
export interface StudioAiJob {
  taskId: number; projectId: number; operation: StudioAiOperation; sourceRevision: number; sourceScript: string;
  status: "RUNNING" | "UNKNOWN" | "CANCEL_REQUESTED" | "SUCCEEDED" | "FAILED" | "CANCELLED";
  textModelId: number | null; priceVersionId: number | null; isDev: boolean;
  result: { scriptRecommendation?: ScriptCreationBrief; screenplay?: string; originalResponse?: string; assets?: StudioAiAsset[]; shots?: (StudioAiShot | StudioAiVideoPromptShot)[]; assetDescription?: StudioAiDescriptionTarget; warnings?: string[];
    validatedRecoveredResult?: StudioAiJob["result"];
    recoveryCandidate?: { kind:"legacy-single-json-v1"; taskId:number; sourceRevision:number; sourceFingerprint:string; modelResponseSha256:string; message:string };
    compatibility?: { version:1;origin:"VIMIX_COMPAT";operation:string;stage:string;planningDurationSeconds:number;maxShotDurationSeconds:number;videoCapabilityKnown:boolean;
      targetDurationSeconds?:number;scopeDurationSeconds?:number;
      videoPromptVersion?:1;frameDecisionVersion?:1|2;
      sourceScope:{assets:CreationAsset[];settings:StudioDocument["settings"];shots:CreationShot[];targetDurationSeconds?:number}};
    diagnostics?: {severity:"info"|"error"|"warning";code?:string;reasonCode?:string;message:string;shot?:number}[];
    modelResponse?: string;modelResponseTruncated?: boolean;
    additions?: (StudioAiAsset & { sourceQuote: string })[];
    corrections?: { id: string; kind: CreationAssetKind; name: string; originalDescription: string; description: string; sourceQuote: string }[];
    coverage?: { sourceId: number; assets: { kind: CreationAssetKind; name: string }[] }[];
    propChecks?: { id: string; name: string; fitsAllUses: boolean; uses: { sourceId: number; state: string }[]; changeNames: string[] }[] } | null;
  errorCode: string | null; errorMessage: string | null; createdAt: string; updatedAt: string;
  /** Sanitized public host stage; never raw model text or private reasoning. */
  progressText?: string | null;
  clientRequestId?: string;
  targetAsset?: StudioAiDescriptionTarget;
  sourceAssets?: CreationAsset[];
  targetShots?: CreationShot[];
  originalRequest?: FrozenOriginalStudioRequest;
  parentTaskId?: number;
  scriptBrief?: ScriptCreationBrief;
  sourceScriptDraft?: string;
}
export interface StudioAiApplication {
  operation: StudioAiOperation; sourceScript: string; assets: CreationAsset[]; beats: ScriptBeat[];
  shots?: CreationShot[]; warnings: string[]; addedAssets: number; updatedAssets: number;
  /** Independent prompt edits: applying these must retain the entire authored/native storyboard. */
  videoPrompts?: (StudioAiVideoPromptShot & { videoPromptSourceKey: string })[];
  originalStoryboard?: OriginalStoryboardState;
  storyboardGroups?: StudioDocument["storyboardGroups"];
  assetDescription?: StudioAiDescriptionTarget;
  calibration?: CalibrationResult;
  screenplay?: string;
  scriptRecommendation?: ScriptCreationBrief;
}

/** A separate validation view; the historical job and its FAILED status are never mutated. */
export function recoveredStudioAiValidationJob(job:StudioAiJob|null|undefined):StudioAiJob|null {
  const result=job?.result?.validatedRecoveredResult;
  if(!job||job.status!=="FAILED"||job.errorCode!=="STUDIO_RESULT_INVALID"||job.isDev
    ||job.result?.recoveryCandidate?.kind!=="legacy-single-json-v1"||job.result.recoveryCandidate.taskId!==job.taskId
    ||job.result.recoveryCandidate.sourceRevision!==job.sourceRevision||typeof job.result.recoveryCandidate.sourceFingerprint!=="string"||!/^[a-f0-9]{64}$/.test(job.result.recoveryCandidate.sourceFingerprint)
    ||typeof job.result.recoveryCandidate.modelResponseSha256!=="string"||!/^[a-f0-9]{64}$/.test(job.result.recoveryCandidate.modelResponseSha256)||!result||result.recoveryCandidate||result.validatedRecoveredResult
    ||!job.operation.startsWith("STORYBOARD")||!result.compatibility)return null;
  return{...job,status:"SUCCEEDED",result};
}
const normal = (value: string) => value.normalize("NFKC").trim().toLocaleLowerCase();
const keyOf = (asset: { kind: string; name: string }) => `${asset.kind}:${normal(asset.name)}`;
const nonempty = (value: unknown): value is string => typeof value === "string" && !!value.trim();
const plainText = (value: unknown, label: string, max: number): string => {
  if (typeof value !== "string" || value.length > max) throw Error(`AI结果中的${label}格式无效`);
  return value;
};

/** Merge by kind/name without deleting user assets, replacing uploaded images, or changing existing identity links. */
export function mergeStudioAiAssets(existing: CreationAsset[], incoming: StudioAiAsset[], taskId: number, script: string) {
  if (!Array.isArray(incoming) || incoming.length > 300) throw Error("AI识别结果中的设定列表无效");
  const assets = existing.map(asset => ({ ...asset, ...(asset.referenceImages ? { referenceImages: [...asset.referenceImages] } : {}),
    ...(asset.referenceAssetIds ? { referenceAssetIds: [...asset.referenceAssetIds] } : {}) }));
  const warnings: string[] = [], newIdentities = new Map<string, string>();
  let addedAssets = 0, updatedAssets = 0;
  const updated = new Set<string>();
  for (const [position, item] of incoming.entries()) {
    if (!item || !["character", "scene", "prop"].includes(item.kind) || !nonempty(item.name)
      || item.name.length > 100 || typeof item.description !== "string" || item.description.length > 2000
      || !nonempty(item.sourceText) || !script.includes(item.sourceText)) throw Error("AI识别结果缺少有效名称、描述或原文证据");
    const matches = assets.filter(asset => keyOf(asset) === keyOf(item));
    if (matches.length > 1) { warnings.push(`“${item.name}”存在多个同名设定，已保留原设定，请手动区分后再合并。`); continue; }
    const old = matches[0];
    if (old) {
      if (old.identityLocked) { warnings.push(`“${old.name}”已固定，保留现有设定。`); continue; }
      const addition = item.description.trim();
      if (addition && !old.description.includes(addition)) {
        const description = [old.description, addition].filter(Boolean).join("\n");
        if (description.length <= 2000) old.description = description;
        else warnings.push(`“${old.name}”合并描述超过2000字，已保留原描述。`);
      }
      if (!old.voiceDescription && item.voiceDescription) old.voiceDescription = plainText(item.voiceDescription, "声音设定", 500);
      if (!old.lookStage && item.lookStage) old.lookStage = plainText(item.lookStage, "造型阶段", 100);
      // Existing independent identities remain independent even when AI suggests a relation.
      const original = existing.find(asset => asset.id === old.id);
      if (original && JSON.stringify(old) !== JSON.stringify(original) && !updated.has(old.id)) { updated.add(old.id); updatedAssets++; }
    } else {
      const asset: CreationAsset = { id: `ai-${taskId}-${item.kind}-${position}`, kind: item.kind, name: item.name.trim(), description: item.description,
        ...(item.lookStage ? { lookStage: plainText(item.lookStage, "造型阶段", 100) } : {}),
        ...(item.voiceDescription ? { voiceDescription: plainText(item.voiceDescription, "声音设定", 500) } : {}) };
      if (assets.some(old => old.id === asset.id)) throw Error("AI识别结果编号与已有设定冲突，原草稿已保留");
      assets.push(asset); addedAssets++;
      if (item.kind === "character" && item.identityName) newIdentities.set(asset.id, item.identityName);
    }
  }
  for (const [id, name] of newIdentities) {
    const asset = assets.find(item => item.id === id)!, parents = assets.filter(item => item.kind === "character" && normal(item.name) === normal(name) && item.id !== id);
    if (parents.length === 1 && !newIdentities.has(parents[0]!.id) && !parents[0]!.identityId) asset.identityId = parents[0]!.id;
    else warnings.push(`“${asset.name}”的主身份“${name}”不存在、不唯一或不是独立主角色，已保留为待关联设定。`);
  }
  if (assets.length > 300 || ["character", "scene", "prop"].some(kind => assets.filter(asset => asset.kind === kind).length > 100))
    throw Error("合并后设定超出每类100个的上限，原草稿已保留");
  return { assets, warnings, addedAssets, updatedAssets };
}

/** Reconstruct the original text and UTF-16 ranges; AI does not author or replace dialogue text. */
export function mapStudioAiShots(incoming: StudioAiShot[], beats: ScriptBeat[], taskId: number): CreationShot[] {
  if (!Array.isArray(incoming) || !incoming.length || incoming.length > 300) throw Error("AI分镜数量必须为1至300镜");
  const byId = new Map(beats.map(beat => [beat.id, beat])), seenActions = new Set<string>();
  const shots: CreationShot[] = [];
  for (const [position, item] of incoming.entries()) {
    if (!item || !Array.isArray(item.sources) || !item.sources.length || item.sources.length > 100
      || !Number.isFinite(item.durationSeconds) || item.durationSeconds < 1 || item.durationSeconds > 60
      || !Array.isArray(item.characters) || item.characters.length > 100 || item.characters.some(name => typeof name !== "string")
      || !["rebuild", "continue"].includes(item.transition)) throw Error("AI分镜结构或时长无效");
    const timeline = item.sources.map(source => {
      const beat = byId.get(source.beatId);
      if (!beat || !Number.isSafeInteger(source.start) || !Number.isSafeInteger(source.end) || source.start < 0 || source.end < source.start || source.end > beat.text.length)
        throw Error(`AI分镜${position + 1}引用的原文区间无效`);
      for (const offset of [source.start, source.end]) if (offset > 0 && offset < beat.text.length && /[\uD800-\uDBFF]/u.test(beat.text[offset - 1]!) && /[\uDC00-\uDFFF]/u.test(beat.text[offset]!))
        throw Error("AI分镜在Unicode字符中间拆分原文，原草稿已保留");
      const continuation = beat.kind === "action" && seenActions.has(beat.id);
      if (beat.kind === "action") seenActions.add(beat.id);
      return { startSeconds: source.startSeconds, endSeconds: source.endSeconds,
        dialogue: beat.kind === "dialogue" ? beat.text.slice(source.start, source.end) : "",
        action: beat.kind === "action" ? continuation ? "延续前段动作的已有进度，不重新开始动作" : beat.text : "",
        speaker: beat.speaker, sourceBeatId: beat.id, sourceStart: source.start, sourceEnd: source.end, actionContinuation: continuation };
    });
    const first = byId.get(item.sources[0]!.beatId)!;
    const shot: CreationShot = { id: `ai-shot-${taskId}-${position + 1}`, order: position + 1,
      title: plainText(item.title, "镜头标题", 100), sceneName: plainText(item.scene, "场景", 100),
      visual: plainText(item.visual, "画面描述", 1000), durationSeconds: item.durationSeconds, characters: [...new Set(item.characters)],
      ...(item.firstFramePrompt !== undefined ? { firstFramePrompt: plainText(item.firstFramePrompt, "静态首帧提示词", 2000) } : {}),
      ...(item.videoPrompt !== undefined ? { videoPrompt: plainText(item.videoPrompt, "分镜视频提示词", 16000) } : {}),
      ...(item.shotSize !== undefined ? { shotSize: plainText(item.shotSize, "景别", 160) } : {}),
      ...(item.camera !== undefined ? { camera: plainText(item.camera, "运镜", 160) } : {}),
      ...(item.cameraPosition !== undefined ? { cameraPosition: plainText(item.cameraPosition, "机位", 160) } : {}),
      characterLooks: Object.fromEntries(Object.entries(first.characterLooks || {}).filter(([name]) => item.characters.includes(name))),
      ...(item.characterLooks?{characterLooks:{...item.characterLooks}}:{}),
      ...(item.linkedAssetIds?{linkedAssetIds:[...item.linkedAssetIds]}:{}),
      episodeId: first.episodeId, timeline, sourceBeatIds: [...new Set(item.sources.map(source => source.beatId))],
      dialogue: timeline.filter(beat => beat.dialogue).map(beat => `${beat.speaker ? beat.speaker + "：" : ""}${beat.dialogue}`).join("\n"),
      transition: item.transition, startState: plainText(item.startState, "起始状态", 500), endState: plainText(item.endState, "结束状态", 500) };
    if (!position || !canCarryPreviousTail(shots[position - 1]!, shot)) shot.transition = "rebuild";
    shots.push(shot);
  }
  const validation = validateDialogueCoverage(beats, shots);
  if (!validation.valid) throw Error(validation.errors.join("；"));
  return shots;
}

const authoringSnapshotKey=(value:unknown)=>JSON.stringify(value,(_key,item)=>item&&typeof item==="object"&&!Array.isArray(item)
  ?Object.fromEntries(Object.keys(item).sort().map(key=>[key,item[key]])):item);
const authoringShots=(shots:CreationShot[])=>shots.map(({videoPrompt,videoPromptSourceKey,firstFrameDecision,imageUrl,videoUrl,imageAssetId,videoAssetId,imageCandidateId,videoCandidateId,firstFrameAssetId,firstFrameUrl,firstFrameSignature,firstFrameSignatureVersion,firstFrameSource,firstFrameSourceCandidateId,...shot})=>shot);
const authoringAssets=(assets:CreationAsset[])=>assets.map(({id,kind,name,description,identityId,lookStage,lookEvidence,voiceDescription})=>({id,kind,name,description,identityId,lookStage,lookEvidence,voiceDescription}));
const authoringSettings=(settings:StudioDocument["settings"])=>{const {video,...value}=settings;return value;};
export const studioAiAuthoringKey=(document:StudioDocument)=>authoringSnapshotKey({script:document.script,targetDurationSeconds:studioTargetDurationSeconds(document),assets:authoringAssets(document.assets),settings:authoringSettings(document.settings),shots:authoringShots(document.shots)});
/** An applied receipt alone cannot prove that these are still the current authored shots. */
export function appliedStudioAiStoryboardMatches(job:StudioAiJob,document:StudioDocument):boolean {
  if(job.status!=="SUCCEEDED"||job.isDev||!["STORYBOARD","STORYBOARD_REGENERATE"].includes(job.operation)||job.sourceScript!==document.script
    ||!document.calibrationRecords?.some(record=>record.taskId===job.taskId&&record.operation===job.operation&&record.sourceScript===job.sourceScript))return false;
  const scope=job.result?.compatibility?.sourceScope;if(!scope)return false;
  try{
    const source={...document,assets:scope.assets,settings:scope.settings,shots:scope.shots,originalStoryboard:undefined,storyboardBackup:undefined,storyboardGroups:undefined};
    const prepared=prepareStudioAiApplication(job,source);
    return !!prepared.shots&&studioAiAuthoringKey({...source,assets:prepared.assets,shots:prepared.shots})===studioAiAuthoringKey(document);
  }catch{return false;}
}

/** An applied repair can complete the local stage while the original task remains failed in history. */
export function resolvedFailedStudioStoryboard(job:StudioAiJob|null|undefined,document:StudioDocument):boolean {
  if(job?.status!=="FAILED"||job.errorCode!=="STUDIO_RESULT_INVALID"||job.isDev
    ||!["STORYBOARD","STORYBOARD_REGENERATE","ORIGINAL_STORYBOARD"].includes(job.operation)
    ||job.sourceScript!==document.script||document.storyboardSourceScript!==document.script||!document.shots.length)return false;
  const records=document.calibrationRecords??[];
  const recovered=recoveredStudioAiValidationJob(job);
  if(recovered&&records.some(record=>record.taskId===job.taskId&&record.applicationSource==="RECOVERED_RESULT")
    &&appliedStudioAiStoryboardMatches(recovered,document))return true;
  const snapshot=document.originalStoryboard;
  if(snapshot?.provenance!=="VIMIX_COMPAT"||snapshot.sourceRevision!==job.sourceRevision
    ||!records.some(record=>record.taskId===job.taskId&&record.operation==="LOCAL_REPAIR"&&record.sourceScript===document.script)
    ||!originalProjectionCurrent(document))return false;
  try {
    if(studioTargetDurationSeconds(document)===null)return false;
    assertStudioTargetDuration(document);
    return validateDialogueCoverage(document.beats,document.shots).valid;
  } catch { return false; }
}
/** A retained response no longer matches the author's current draft. This is
 * separate from a failed model task and must never overwrite the new draft. */
export class StudioAiSourceConflictError extends Error {
  constructor(message: string) { super(message); this.name = "StudioAiSourceConflictError"; }
}
function compatibleApplication(job:StudioAiJob,document:StudioDocument,application:StudioAiApplication):StudioAiApplication {
  if(application.shots){
    const supplied=new Set(job.targetShots?job.result?.shots?.filter(shot=>shot.videoPrompt!==undefined).map(shot=>shot.id)
      :application.shots.filter(shot=>shot.videoPrompt!==undefined).map(shot=>shot.id));
    const authored=application.shots.filter(shot=>supplied.has(shot.id)&&!shot.promptOverride);
    const finalDocument={...document,assets:application.assets,beats:application.beats,shots:application.shots};
    const bound=new Map(bindStudioVideoPrompts(finalDocument,authored).map(shot=>[shot.id,shot]));
    application={...application,shots:application.shots.map(shot=>bound.get(shot.id)??shot)};
  }
  if(!application.shots||!job.result?.compatibility)return application;
  const context=job.result?.compatibility;
  const result=attachCompatibleStoryboardState(document,application.shots,{sourceRevision:Math.max(1,job.sourceRevision),taskId:job.taskId,operation:job.operation,
    responseText:JSON.stringify(job.result),preferredDurationSeconds:context?.planningDurationSeconds===30?30:undefined,maxShotDurationSeconds:context?.maxShotDurationSeconds});
  return {...application,shots:result.shots,beats:result.beats,originalStoryboard:result.originalStoryboard,storyboardGroups:result.storyboardGroups,warnings:[...application.warnings,...result.warnings]};
}
export function prepareStudioAiApplication(job: StudioAiJob, document: StudioDocument): StudioAiApplication {
  if (job.status !== "SUCCEEDED" || !job.result) throw Error("任务尚未成功，不能应用结果");
  if (job.isDev || !STUDIO_AI_OPERATIONS.includes(job.operation)) throw Error("该任务不是可应用的正式AI创作结果");
  if (job.sourceScript !== document.script) throw new StudioAiSourceConflictError("当前剧本已与任务原文不同，结果已保留；请切回对应版本后应用，或按新剧本重新识别");
  if (job.operation === "SCRIPT_CREATE" || job.operation === "SCRIPT_RECOMMEND") {
    const frozen = validatedScriptCreationBrief(job.scriptBrief), current = validatedScriptCreationBrief(document.scriptBrief);
    if (JSON.stringify(frozen) !== JSON.stringify(current) || typeof job.sourceScriptDraft !== "string" || job.sourceScriptDraft !== (document.scriptDraft ?? ""))
      throw new StudioAiSourceConflictError("创作要求或剧本草稿已变化，AI结果已保留，请核对后重新创作");
    if (job.operation === "SCRIPT_RECOMMEND") {
      const recommendation = validatedScriptCreationBrief(job.result.scriptRecommendation);
      if (recommendation.idea !== frozen.idea) throw Error("AI推荐改变了原故事想法，原创作要求已保留");
      return { operation: job.operation, sourceScript: job.sourceScript, scriptRecommendation: recommendation,
        assets: document.assets, beats: document.beats, warnings: Array.isArray(job.result.warnings) ? job.result.warnings.filter((value): value is string => typeof value === "string") : [], addedAssets: 0, updatedAssets: 0 };
    }
    const screenplay = plainText(job.result.screenplay, "剧本", 50000).trim();
    if (!screenplay) throw Error("AI剧本为空，原草稿已保留");
    return { operation: job.operation, sourceScript: job.sourceScript, screenplay,
      assets: document.assets, beats: document.beats, warnings: Array.isArray(job.result.warnings) ? job.result.warnings.filter((value): value is string => typeof value === "string") : [], addedAssets: 0, updatedAssets: 0 };
  }
  const context=job.result.compatibility;
  if(context?.videoPromptVersion!==undefined&&context.videoPromptVersion!==1)throw Error("AI视频提示词版本不受支持，原结果已保留");
  if(context?.videoPromptVersion===1&&["STORYBOARD","STORYBOARD_DETAIL","STORYBOARD_REFINE","STORYBOARD_REGENERATE"].includes(job.operation)
    &&(!Array.isArray(job.result.shots)||job.result.shots.some(shot=>typeof shot.videoPrompt!=="string"||!shot.videoPrompt.trim()||shot.videoPrompt.length>16000)))
    throw Error("AI分镜缺少有效的专属视频提示词，原结果已保留");
  if(job.operation==="VIDEO_PROMPT") {
    if(!context||context.version!==1||context.origin!=="VIMIX_COMPAT"||context.operation!==job.operation||context.stage!=="VIDEO_PROMPT"
      ||context.videoPromptVersion!==1||!context.sourceScope||!Array.isArray(context.sourceScope.assets)||!Array.isArray(context.sourceScope.shots)
      ||!context.sourceScope.settings||typeof context.sourceScope.settings!=="object"||Array.isArray(context.sourceScope.settings)
      ||!Array.isArray(job.targetShots)||!job.targetShots.length||job.targetShots.length>300||!Array.isArray(job.result.shots)
      ||job.result.shots.length!==job.targetShots.length)throw Error("AI视频提示词缺少完整目标或来源快照，原结果已保留");
    const scope=context.sourceScope,source={...document,script:job.sourceScript,assets:scope.assets,settings:scope.settings,shots:scope.shots};
    const frameVersion=context.frameDecisionVersion;
    if(frameVersion!==undefined&&frameVersion!==1&&frameVersion!==2)throw Error("AI首帧策略版本不受支持，原结果已保留");
    const hasFrameDecisions=frameVersion!==undefined,referenceMode=videoSettings(scope.settings.video).referenceMode;
    if(hasFrameDecisions&&referenceMode!==videoSettings(document.settings.video).referenceMode)
      throw new StudioAiSourceConflictError("视频参考模式已变化，原首帧策略已保留，请按当前设置重新生成视频提示词");
    const targetIds=job.targetShots.map(shot=>shot.id),ordered=scope.shots.filter(shot=>targetIds.includes(shot.id));
    if(new Set(targetIds).size!==targetIds.length||ordered.length!==targetIds.length||ordered.some((shot,index)=>shot.id!==targetIds[index]))
      throw Error("AI视频提示词目标编号或顺序无效，原结果已保留");
    const seen=new Set<string>();
    const videoPrompts=job.result.shots.map((result,index)=>{
      if(!result||typeof result.id!=="string"||result.id!==targetIds[index]||seen.has(result.id)
        ||Object.keys(result).some(key=>key!=="id"&&key!=="videoPrompt"&&key!=="firstFrameDecision")||!nonempty(result.videoPrompt)||result.videoPrompt.length>16000)
        throw Error("AI视频提示词结果须逐镜提供完整正文，原文未截断");
      const decision=result.firstFrameDecision;
      if(hasFrameDecisions?!isStudioFirstFrameDecision(decision):decision!==undefined)
        throw Error("AI视频提示词缺少有效的逐镜首帧策略，原结果已保留");
      const incompatibleMode = frameVersion===2 ? decision?.mode==="DIRECT"
        : decision&&(referenceMode==="text"&&decision.mode!=="DIRECT"||referenceMode==="first"&&decision.mode==="DIRECT");
      if(incompatibleMode)
        throw Error("AI首帧策略与参考模式不一致，原结果已保留");
      seen.add(result.id);
      const frozen=job.targetShots![index]!,scopeShot=ordered[index]!;
      const currentIndex=document.shots.findIndex(shot=>shot.id===result.id),current=document.shots[currentIndex];
      if(!current||authoringSnapshotKey(authoringShots([frozen]))!==authoringSnapshotKey(authoringShots([scopeShot]))
        ||frozen.videoPrompt!==scopeShot.videoPrompt||frozen.videoPromptSourceKey!==scopeShot.videoPromptSourceKey
        ||videoPromptSourceKey(source,frozen)!==videoPromptSourceKey(document,current)
        ||frozen.videoPrompt!==current.videoPrompt||frozen.videoPromptSourceKey!==current.videoPromptSourceKey
        ||authoringSnapshotKey(frozen.firstFrameDecision)!==authoringSnapshotKey(scopeShot.firstFrameDecision)
        ||authoringSnapshotKey(frozen.firstFrameDecision)!==authoringSnapshotKey(current.firstFrameDecision))
        throw new StudioAiSourceConflictError("所选镜头结构、素材来源或视频提示词已变化，原结果已保留，请按当前内容重新生成视频提示词");
      if(decision?.mode==="PREVIOUS_TAIL"){
        const sourceIndex=scope.shots.indexOf(scopeShot);
        if(!canUseStudioPreviousTail(scope.shots[sourceIndex-1],frozen))throw Error("AI指定的前镜尾帧不符合连续条件，原结果已保留");
        if(!canUseStudioPreviousTail(document.shots[currentIndex-1],current))
          throw new StudioAiSourceConflictError("前一镜已变化，原首帧策略已保留，请重新生成视频提示词");
      }
      const firstFrameDecision=decision?{mode:decision.mode,reason:decision.reason.trim()}:undefined;
      const bound=bindStudioVideoPrompts(document,[{...current,videoPrompt:result.videoPrompt,firstFrameDecision}])[0]!;
      return{id:current.id,videoPrompt:bound.videoPrompt!,videoPromptSourceKey:bound.videoPromptSourceKey!,
        ...(firstFrameDecision?{firstFrameDecision}:{})};
    });
    return{operation:job.operation,sourceScript:job.sourceScript,assets:document.assets,beats:document.beats,videoPrompts,
      warnings:Array.isArray(job.result.warnings)?job.result.warnings.filter((warning):warning is string=>typeof warning==="string"):[],addedAssets:0,updatedAssets:0};
  }
  if(context){
    if(context.version!==1||context.origin!=="VIMIX_COMPAT"||context.operation!==job.operation||!context.sourceScope
      ||!Array.isArray(context.sourceScope.assets)||!Array.isArray(context.sourceScope.shots)
      ||!context.sourceScope.settings||typeof context.sourceScope.settings!=="object"||Array.isArray(context.sourceScope.settings))
      throw Error("AI分镜结果的来源快照无效，原草稿已保留");
    if(authoringSnapshotKey(authoringAssets(context.sourceScope.assets))!==authoringSnapshotKey(authoringAssets(document.assets))
      ||authoringSnapshotKey(authoringSettings(context.sourceScope.settings))!==authoringSnapshotKey(authoringSettings(document.settings))
      ||(context.sourceScope.targetDurationSeconds??studioTargetDurationSeconds({script:job.sourceScript,settings:context.sourceScope.settings}))!==studioTargetDurationSeconds(document)
      ||!["STORYBOARD_DETAIL","STORYBOARD_REFINE"].includes(job.operation)&&authoringSnapshotKey(authoringShots(context.sourceScope.shots))!==authoringSnapshotKey(authoringShots(document.shots)))
      throw new StudioAiSourceConflictError("分镜生成期间剧本、全片目标时长、设定、模板或镜头已变化，原结果已保留");
  }
  if (job.operation === "ASSET_DESCRIPTION") {
    const target = job.targetAsset, result = job.result.assetDescription;
    if (!target || !result || !nonempty(target.id) || !["character", "scene", "prop"].includes(target.kind)
      || typeof target.name !== "string" || typeof target.description !== "string" || result.id !== target.id
      || result.kind !== target.kind || result.name !== target.name || !nonempty(result.description) || result.description.length > 2000)
      throw Error("AI描述结果缺少匹配的目标快照");
    const matches = document.assets.filter(asset => asset.id === target.id), current = matches[0];
    if (current?.identityLocked) throw Error("该设定已固定，请先解锁再应用描述");
    if (matches.length !== 1 || !current || current.kind !== target.kind || current.name !== target.name || current.description !== target.description)
      throw Error("目标设定的名称、描述或类型已变化，结果已保留，请核对后重新优化");
    const assets = document.assets.map(asset => asset.id === target.id ? { ...asset, description: result.description } : asset);
    readStudio({ ...document, assets });
    return { operation: job.operation, sourceScript: job.sourceScript, assets, beats: document.beats,
      assetDescription: { ...result }, warnings: [], addedAssets: 0, updatedAssets: current.description === result.description ? 0 : 1 };
  }
  const canonical = parseScreenplay(job.sourceScript).beats;
  const beats = canonical.map(beat => {
    const old = document.beats.find(item => item.id === beat.id && item.kind === beat.kind && item.text === beat.text && item.speaker === beat.speaker);
    return old ? { ...old, ...(old.characters ? { characters: [...old.characters] } : {}), ...(old.characterLooks ? { characterLooks: { ...old.characterLooks } } : {}) } : beat;
  });
  const warnings = Array.isArray(job.result.warnings) ? job.result.warnings.filter((warning): warning is string => typeof warning === "string") : [];
  if (job.operation === "ASSET_AUDIT") {
    const source = job.sourceAssets;
    if (!Array.isArray(source) || !Array.isArray(job.result.additions) || !Array.isArray(job.result.corrections)
      || !Array.isArray(job.result.coverage) || !Array.isArray(job.result.propChecks)) throw Error("AI素材校对缺少完整快照或覆盖结果");
    const sourceById = new Map(source.map(asset => [asset.id, asset]));
    const seen = new Set<string>();
    let assets = document.assets.map(asset => ({ ...asset }));
    let corrected = 0;
    for (const correction of job.result.corrections) {
      const frozen = sourceById.get(correction.id), current = assets.find(asset => asset.id === correction.id);
      if (!frozen || !current || seen.has(correction.id) || current.kind !== frozen.kind || current.name !== frozen.name || current.description !== frozen.description
        || current.identityId !== frozen.identityId || current.identityLocked !== frozen.identityLocked
        || correction.kind !== frozen.kind || correction.name !== frozen.name || correction.originalDescription !== frozen.description
        || !nonempty(correction.sourceQuote) || !job.sourceScript.includes(correction.sourceQuote)
        || !nonempty(correction.description) || correction.description.length > 2000) throw Error("待补全设定已变化或缺少原文证据，请重新校对");
      seen.add(correction.id); if (current.identityLocked) { warnings.push(`“${current.name}”已固定，保留现有描述。`); continue; }
      if (current.description !== correction.description) { current.description = correction.description; corrected++; }
    }
    for(const item of job.result.additions) if(document.assets.some(asset=>keyOf(asset)===keyOf(item))) throw Error("AI补全期间已新增同名设定，请重新校对，保留当前内容");
    const additions = job.result.additions.map(item => ({ ...item, sourceText: item.sourceText || item.sourceQuote }));
    const merged = mergeStudioAiAssets(assets, additions, job.taskId, job.sourceScript); assets = merged.assets;
    for (const check of job.result.propChecks) if (!check.fitsAllUses) warnings.push(`“${check.name}”有不同使用状态，请核对造型或描述。`);
    readStudio({ ...document, assets, beats });
    return { operation: job.operation, sourceScript: job.sourceScript, assets, beats, warnings: [...warnings, ...merged.warnings],
      addedAssets: merged.addedAssets, updatedAssets: corrected + merged.updatedAssets };
  }
  if (["STORYBOARD_DETAIL", "STORYBOARD_REFINE"].includes(job.operation)) {
    if (!Array.isArray(job.targetShots) || !job.targetShots.length || !Array.isArray(job.result.shots) || job.result.shots.length !== job.targetShots.length)
      throw Error("AI分镜优化缺少目标快照");
    const sourceById = new Map(job.targetShots.map(shot => [shot.id, shot])), updates = new Map<string, StudioAiShot>();
    const authored = (shot: CreationShot) => { const { imageUrl: _i, videoUrl: _v, imageAssetId: _ia, videoAssetId: _va, imageCandidateId: _ic, videoCandidateId: _vc,
      firstFrameAssetId: _fa, firstFrameUrl: _fu, firstFrameSignature: _fs,firstFrameSignatureVersion:_fv,firstFrameSource:_fsource,firstFrameSourceCandidateId:_fromCandidate, ...rest } = shot; return rest; };
    for (const proposed of job.result.shots as StudioAiShot[]) {
      const frozen = proposed.id ? sourceById.get(proposed.id) : undefined, current = document.shots.find(shot => shot.id === proposed.id);
      let result=proposed;
      if(context&&job.operation==="STORYBOARD_DETAIL"&&frozen){
        result={...proposed,durationSeconds:frozen.durationSeconds};
        for(const [incoming,existing]of [["title","title"],["scene","sceneName"],["visual","visual"],["characters","characters"],["characterLooks","characterLooks"],["startState","startState"],["endState","endState"],["shotSize","shotSize"],["camera","camera"],["cameraPosition","cameraPosition"]] as const){
          const value=frozen[existing];if(typeof value==="string"?!!value.trim():Array.isArray(value)?!!value.length:value&&typeof value==="object"?!!Object.keys(value).length:false)
            Object.assign(result,{[incoming]:value});
        }
      }
      if (!frozen || !current || updates.has(frozen.id) || authoringSnapshotKey(authored(current)) !== authoringSnapshotKey(authored(frozen))
        || !Number.isFinite(result.durationSeconds) || result.durationSeconds < 1 || result.durationSeconds > 60 || !Array.isArray(result.sources) || result.sources.length !== frozen.timeline.length)
        throw Error("目标分镜已变化，原优化结果已保留");
      result.sources.forEach((source, index) => { const original = frozen.timeline[index]!;
        if (source.beatId !== original.sourceBeatId || source.start !== original.sourceStart || source.end !== original.sourceEnd
          || !Number.isFinite(source.startSeconds) || !Number.isFinite(source.endSeconds) || source.startSeconds < 0
          || source.endSeconds <= source.startSeconds || source.endSeconds > result.durationSeconds
          || index > 0 && source.startSeconds < result.sources[index - 1]!.endSeconds) throw Error("AI优化改变了原文区间或时间轴无效"); });
      updates.set(frozen.id, result);
    }
    assertStudioDurationTotal([...updates.values()],job.targetShots.reduce((sum,shot)=>sum+shot.durationSeconds,0),"所选分镜原总时长");
    let dependent = false;
    const shots = document.shots.map(shot => {
      const result = updates.get(shot.id);
      if (!result) { dependent = dependent && shot.transition === "continue"; return dependent ? { ...shot, videoUrl: undefined, videoAssetId: undefined, videoCandidateId: undefined } : shot; }
      const next: CreationShot = { ...shot, title: plainText(result.title, "镜头标题", 100), sceneName: plainText(result.scene, "场景", 100),
        durationSeconds: result.durationSeconds, timeline: shot.timeline.map((beat, index) => ({ ...beat, startSeconds: result.sources[index]!.startSeconds, endSeconds: result.sources[index]!.endSeconds })),
        visual: plainText(result.visual, "画面描述", 1000), characters: [...new Set(result.characters)], transition: result.transition,
        ...(result.firstFramePrompt !== undefined ? { firstFramePrompt: plainText(result.firstFramePrompt, "静态首帧提示词", 2000) } : {}),
        ...(!shot.promptOverride&&result.videoPrompt!==undefined?{videoPrompt:plainText(result.videoPrompt,"分镜视频提示词",16000),videoPromptSourceKey:undefined,firstFrameDecision:undefined}:{}),
        startState: plainText(result.startState, "起始状态", 500), endState: plainText(result.endState, "结束状态", 500),
        ...(result.shotSize !== undefined ? { shotSize: plainText(result.shotSize, "景别", 160) } : {}),
        ...(result.camera !== undefined ? { camera: plainText(result.camera, "运镜", 160) } : {}),
        ...(result.cameraPosition !== undefined ? { cameraPosition: plainText(result.cameraPosition, "机位", 160) } : {}) };
      if(result.characterLooks)next.characterLooks={...result.characterLooks};
      if(result.linkedAssetIds?.length&&!shot.linkedAssetIds?.length)next.linkedAssetIds=[...result.linkedAssetIds];
      const structure=Object.fromEntries(["sceneName","visual","dialogue","durationSeconds","timeline","shotSize","camera","cameraPosition","characters","characterLooks","startState","endState"].map(key=>[key,next[key as keyof CreationShot]])) as Partial<CreationShot>;
      const conflict=flatShotEditConflict(shot,structure);if(conflict)throw Error(conflict.message);
      const { title: _before, ...before } = authored(shot), { title: _after, ...after } = authored(next);
      dependent = JSON.stringify(before) !== JSON.stringify(after);
      return dependent ? { ...next, imageUrl: undefined, videoUrl: undefined, imageAssetId: undefined, videoAssetId: undefined, imageCandidateId: undefined, videoCandidateId: undefined,
        firstFrameAssetId: undefined, firstFrameUrl: undefined, firstFrameSignature: undefined,firstFrameSignatureVersion:undefined,firstFrameSource:undefined,firstFrameSourceCandidateId:undefined } : next;
    });
    // Older native projections keep dialogue text without the speaker prefix.
    // Normalize only this derived display summary from the retained source timeline.
    const checkedShots=context?shots.map(shot=>({...shot,dialogue:shot.timeline.filter(beat=>beat.dialogue)
      .map(beat=>`${beat.speaker?beat.speaker+"：":""}${beat.dialogue}`).join("\n")})):shots;
    const checked = validateDialogueCoverage(beats, checkedShots); if (!checked.valid) throw Error(checked.errors.join("；"));
    if(!context)readStudio({ ...document, shots:checkedShots, beats });
    return compatibleApplication(job,document,{ operation: job.operation, sourceScript: job.sourceScript, assets: document.assets, beats, shots:checkedShots, warnings, addedAssets: 0, updatedAssets: 0 });
  }
  const merged = job.operation === "ASSETS" ? mergeStudioAiAssets(document.assets, job.result.assets!, job.taskId, job.sourceScript)
    : { assets: document.assets.map(asset => ({ ...asset, ...(asset.referenceImages ? { referenceImages: [...asset.referenceImages] } : {}),
      ...(asset.referenceAssetIds ? { referenceAssetIds: [...asset.referenceAssetIds] } : {}) })), warnings: [], addedAssets: 0, updatedAssets: 0 };
  let shots = ["STORYBOARD", "STORYBOARD_SPLIT", "STORYBOARD_REGENERATE"].includes(job.operation) ? mapStudioAiShots(job.result.shots! as StudioAiShot[], beats, job.taskId) : undefined;
  if(shots)assertStudioTargetDuration(document,shots);
  if(shots&&context){
    const ranges=(shot:CreationShot)=>authoringSnapshotKey(shot.timeline.map(beat=>[beat.sourceBeatId,beat.sourceStart,beat.sourceEnd]));
    const protectedShots=document.shots.filter(shot=>shot.promptOverride),used=new Set<string>();
    shots=shots.map(shot=>{const matches=protectedShots.filter(old=>ranges(old)===ranges(shot));if(!matches.length)return shot;
      if(matches.length!==1||used.has(matches[0]!.id))throw Error("手写镜头的原文范围存在歧义，原分镜保留");
      const old=matches[0]!;used.add(old.id);return {...old,order:shot.order};});
    if(used.size!==protectedShots.length)throw Error("新拆镜无法无损保留手写完整提示词，请先核对对应镜头；原分镜和生成回复已保留");
  }
  if(shots)assertStudioTargetDuration(document,shots);
  // Reuse the persisted document validator before presenting an application callback.
  if(!context)readStudio({ ...document, assets: merged.assets, beats, ...(shots ? { shots, storyboardSourceScript: job.sourceScript } : {}) });
  return compatibleApplication(job,document,{ operation: job.operation, sourceScript: job.sourceScript, assets: merged.assets, beats, ...(shots ? { shots } : {}),
    warnings: [...warnings, ...merged.warnings], addedAssets: merged.addedAssets, updatedAssets: merged.updatedAssets });
}
