import type { CreationAsset, CreationShot, ScriptBeat } from "./types";
import { compileFirstFramePrompt, compileShotPrompt, parseScreenplay, resolveShotAssets, validateDialogueCoverage } from "./algorithms";
import type { VideoExecution } from "@/types/content";
import type { LaomaInferenceSettings } from "./laoma-inference-settings";
import type { LaomaVideoSettings } from "./laoma-video-settings";
import { LAOMA_DIRECTOR_TEMPLATES } from "./laoma-inference-settings";
import { originalProjectionCurrent, validateOriginalStoryboardState, type OriginalStoryboardState } from "./original-storyboard-state";
import { readScriptCreationBrief, type ScriptCreationBrief } from "./script-creation";
import { isStudioFirstFrameDecision } from "./studio-first-frame-decision";

export interface StoryboardSettings {
  targetDurationSeconds?: number | null;
  /** Exact script for which the film target was explicitly adopted. */
  targetDurationSourceScript?: string;
  inference?: LaomaInferenceSettings;
  video?: Partial<LaomaVideoSettings>;
  storyboardTemplate?: "SMART" | "FIXED_15" | "FIXED_30";
  storyboardDensity?: "RELAXED" | "STANDARD" | "DENSE";
  directorRevision?: 4;
}
export interface StoryboardGroup {
  id: string; title: string; targetDurationSeconds: number; shotIds: string[];
}
export interface StoryboardBackup {
  originalStoryboard?: OriginalStoryboardState;
  createdAt: string; script: string; sourceScript: string;
  shots: CreationShot[]; groups?: StoryboardGroup[];
}
export interface StudioCalibrationRecord {
  taskId: number; operation: string; createdAt: string; sourceScript: string; warnings: string[];
  applicationSource?: "RECOVERED_RESULT";
  assets?: { id: string; kind: "character" | "scene" | "prop"; name: string; description: string }[];
  shots?: { id: string; title: string; sceneName: string; sourceQuotes: string[] }[];
}
export interface StudioDocument {
  /** Lossless original model response and packed timeline; never reconstructed from presentation shots. */
  originalStoryboard?: OriginalStoryboardState;
  schemaVersion: 1;
  script: string;
  scriptBrief?: ScriptCreationBrief;
  scriptRecommendationIdea?: string;
  scriptDraft?: string;
  scriptBackup?: { script:string; createdAt:string };
  analysedScript: string;
  /** Exact script snapshot used to arrange the current shots. Older drafts must re-arrange. */
  storyboardSourceScript?: string;
  beats: ScriptBeat[];
  assets: CreationAsset[];
  /** Current-script recognition evidence; permits derived names without retaining older-script defaults. */
  assetScope?: { script:string; ids:string[] };
  shots: CreationShot[];
  storyboardGroups?: StoryboardGroup[];
  storyboardBackup?: StoryboardBackup;
  calibrationRecords?: StudioCalibrationRecord[];
  settings: { visualStyle: string; durationSeconds: number; aspectRatio: "9:16" | "16:9" } & StoryboardSettings;
}
export const emptyStudio = (): StudioDocument => ({ schemaVersion: 1, script: "", analysedScript: "", storyboardSourceScript: "", beats: [], assets: [], shots: [],
  settings: { visualStyle: "电影写实", durationSeconds: 15, aspectRatio: "9:16" } });

/** Reject malformed imports instead of replacing a good draft with a partial document. */
export function readStudio(value: unknown): StudioDocument {
  if (!value || typeof value !== "object" || Array.isArray(value)) throw Error("创作项目格式不正确");
  const v = value as Record<string, unknown>;
  if (!Object.keys(v).length) return emptyStudio();
  // The API's revision-zero document has only these empty containers. Do not
  // convert a nonempty or unknown schema into an empty project on read failure.
  const emptyKeys = ["schemaVersion", "script", "analysedScript", "storyboardSourceScript", "beats", "assets", "shots", "settings"];
  if (v.schemaVersion === 1 && Object.keys(v).every(key => emptyKeys.includes(key)) && v.script === ""
    && (v.analysedScript === undefined || v.analysedScript === "")
    && (v.storyboardSourceScript === undefined || v.storyboardSourceScript === "")
    && [v.beats, v.assets, v.shots].every(list => list === undefined || Array.isArray(list) && !list.length)
    && v.settings && typeof v.settings === "object" && !Array.isArray(v.settings) && !Object.keys(v.settings).length) return emptyStudio();
  if (v.schemaVersion !== 1 || typeof v.script !== "string" || v.script.length > 50000 || typeof v.analysedScript !== "string"
    || v.analysedScript.length > 50000 || !Array.isArray(v.beats) || !Array.isArray(v.assets) || !Array.isArray(v.shots)
    || !v.settings || typeof v.settings !== "object" || Array.isArray(v.settings)) throw Error("创作项目格式或版本不受支持，原草稿已保留");
  const d = v as unknown as StudioDocument;
  if(d.settings.targetDurationSeconds!=null&&(typeof d.settings.targetDurationSeconds!=="number"||!Number.isFinite(d.settings.targetDurationSeconds)
    ||d.settings.targetDurationSeconds<1||d.settings.targetDurationSeconds>3600)
    ||d.settings.targetDurationSourceScript!==undefined&&(typeof d.settings.targetDurationSourceScript!=="string"||d.settings.targetDurationSourceScript.length>50000))
    throw Error("全片目标时长或剧本来源无效，原草稿保留");
  if(d.scriptDraft!==undefined&&(typeof d.scriptDraft!=="string"||d.scriptDraft.length>50000))throw Error("剧本创作草稿无效，原草稿保留");
  if(d.scriptBackup!==undefined&&(!d.scriptBackup||typeof d.scriptBackup.script!=="string"||d.scriptBackup.script.length>50000
    ||typeof d.scriptBackup.createdAt!=="string"||d.scriptBackup.createdAt.length>100))throw Error("剧本备份无效，原草稿保留");
  if(d.scriptBrief!==undefined)readScriptCreationBrief(d.scriptBrief);
  if(d.scriptRecommendationIdea!==undefined&&(typeof d.scriptRecommendationIdea!=="string"||d.scriptRecommendationIdea.length>4000))throw Error("剧本推荐来源无效，原草稿保留");
  if(d.assetScope!==undefined&&(!d.assetScope||typeof d.assetScope.script!=="string"||d.assetScope.script.length>50000
    ||!Array.isArray(d.assetScope.ids)||d.assetScope.ids.length>300||d.assetScope.ids.some(id=>typeof id!=="string"||!id)
    ||new Set(d.assetScope.ids).size!==d.assetScope.ids.length))throw Error("剧本设定归属记录无效，原草稿保留");
  if (d.originalStoryboard !== undefined) validateOriginalStoryboardState(d.originalStoryboard);
  const nativeAuthoring=originalProjectionCurrent(d);
  if (d.settings.inference !== undefined) {
    const inference = d.settings.inference;
    if (!inference || typeof inference !== "object" || !LAOMA_DIRECTOR_TEMPLATES.includes(inference.template)
      || ![10,15,30].includes(inference.preferredDuration) || !["fast","same"].includes(inference.stateReviewMode)
      || inference.timingMode !== undefined && !["fixed","intelligent"].includes(inference.timingMode)
      || inference.density !== undefined && !["compact","relaxed"].includes(inference.density)
      || inference.speechRate !== undefined && inference.speechRate !== "fast"
      || inference.promptTemplateRevision !== undefined && ![2,3,4].includes(inference.promptTemplateRevision))
      throw Error("原版分镜模板设置无效，原草稿已保留");
  }
  if (d.storyboardSourceScript !== undefined && (typeof d.storyboardSourceScript !== "string" || d.storyboardSourceScript.length > 50000))
    throw Error("分镜原文快照无效，请重新编排分镜");
  const stringList = (list: unknown, limit = 300) => Array.isArray(list) && list.length <= limit && list.every(item => typeof item === "string");
  const stringMap = (map: unknown) => !!map && typeof map === "object" && !Array.isArray(map)
    && Object.entries(map).length <= 100 && Object.values(map).every(item => typeof item === "string");
  const optionalString = (text: unknown) => text === undefined || typeof text === "string";
  const direction = (text: unknown) => text === undefined || typeof text === "string" && text.length <= 160;
  const localIds = (list: unknown) => list === undefined || stringList(list) && new Set(list as string[]).size === (list as string[]).length
    && (list as string[]).every(id => !!id.trim());
  const candidateId = (id: unknown) => id === undefined || typeof id === "number" && Number.isSafeInteger(id) && id > 0;
  const uniqueIds = (list: { id: string }[]) => new Set(list.map(item => item.id)).size === list.length;
  if (d.assets.length > 300 || d.shots.length > 300 || d.beats.length > 10000
    || d.assets.some(a => !a || typeof a.id !== "string" || !a.id || !["character", "scene", "prop"].includes(a.kind) || typeof a.name !== "string" || typeof a.description !== "string"
      || !optionalString(a.identityId) || !optionalString(a.imageUrl) || !optionalString(a.lookStage) || !optionalString(a.lookEvidence)
      || !candidateId(a.imageCandidateId)
      || !optionalString(a.mainReferenceImageUrl) || a.mainReferenceAssetId !== undefined && (!Number.isSafeInteger(a.mainReferenceAssetId) || a.mainReferenceAssetId <= 0)
      || !optionalString(a.voiceDescription) || a.assetId !== undefined && (!Number.isSafeInteger(a.assetId) || a.assetId <= 0)
      || !optionalString(a.layoutStyle) || !optionalString(a.imagePrompt)
      || a.imageAspectRatio !== undefined && !["1:1","2:1","3:4","4:3","16:9","9:16"].includes(a.imageAspectRatio)
      || a.identityLocked !== undefined && typeof a.identityLocked !== "boolean"
      || a.imageSource !== undefined && !["UPLOAD", "LIBRARY", "GENERATED"].includes(a.imageSource)
      || a.referenceImages !== undefined && !stringList(a.referenceImages, 16)
      || a.referenceAssetIds !== undefined && (!Array.isArray(a.referenceAssetIds) || a.referenceAssetIds.length > 5
        || a.referenceAssetIds.some(id => !Number.isSafeInteger(id) || id <= 0) || new Set(a.referenceAssetIds).size !== a.referenceAssetIds.length
        || !Array.isArray(a.referenceImages) || a.referenceImages.length !== a.referenceAssetIds.length || a.referenceImages.some(url => typeof url !== "string" || !url.trim())))
    || d.beats.some(b => !b || typeof b.id !== "string" || !b.id || typeof b.text !== "string" || !["dialogue", "action"].includes(b.kind)
      || typeof b.sceneName !== "string" || !Number.isSafeInteger(b.sourceOrder) || b.sourceOrder < 0 || !optionalString(b.speaker)
      || b.characters !== undefined && !stringList(b.characters, 100) || b.characterLooks !== undefined && !stringMap(b.characterLooks))
    || d.shots.some(s => !s || typeof s.id !== "string" || !s.id || !Array.isArray(s.timeline) || !nativeAuthoring&&!s.timeline.length || s.timeline.length > (nativeAuthoring?10000:100)
      || !stringList(s.characters, 100) || !stringList(s.sourceBeatIds, 10000) || !stringMap(s.characterLooks)
      || typeof s.title !== "string" || typeof s.sceneName !== "string" || typeof s.visual !== "string" || typeof s.dialogue !== "string"
      || s.firstFramePrompt !== undefined && (typeof s.firstFramePrompt !== "string" || s.firstFramePrompt.length > 2000)
      || s.videoPrompt !== undefined && (typeof s.videoPrompt!=="string"||!s.videoPrompt.trim()||s.videoPrompt.length>16000)
      || s.videoPromptSourceKey !== undefined && (typeof s.videoPromptSourceKey!=="string"||!/^svps1:[0-9a-z]{1,11}$/.test(s.videoPromptSourceKey)||s.videoPrompt===undefined)
      || s.firstFrameDecision !== undefined && (!isStudioFirstFrameDecision(s.firstFrameDecision) || s.videoPromptSourceKey === undefined)
      || typeof s.startState !== "string" || typeof s.endState !== "string" || !["rebuild", "continue"].includes(s.transition)
      || !Number.isSafeInteger(s.order) || s.order < 1 || !Number.isFinite(s.durationSeconds) || s.durationSeconds < 1 || s.durationSeconds > 300
      || !direction(s.shotSize) || !direction(s.camera) || !direction(s.cameraPosition)
      || !localIds(s.linkedAssetIds) || !localIds(s.excludedAssetIds)
      || !candidateId(s.imageCandidateId) || !candidateId(s.videoCandidateId) || !candidateId(s.imageAssetId) || !candidateId(s.videoAssetId)
      || !candidateId(s.firstFrameAssetId) || s.firstFrameUrl !== undefined && (typeof s.firstFrameUrl !== "string" || !s.firstFrameUrl.trim() || s.firstFrameUrl.length > 2000)
      || s.firstFrameSignature !== undefined && (typeof s.firstFrameSignature !== "string" || !/^[a-f0-9]{64}$/.test(s.firstFrameSignature))
      || s.firstFrameSignatureVersion !== undefined && (![2,3].includes(s.firstFrameSignatureVersion) || s.firstFrameSignature === undefined)
      || [s.firstFrameAssetId, s.firstFrameUrl, s.firstFrameSignature].some(item => item !== undefined)
        && [s.firstFrameAssetId, s.firstFrameUrl, s.firstFrameSignature].some(item => item === undefined)
      || s.firstFrameSource !== undefined && (!["MANUAL", "GENERATED", "PREVIOUS_TAIL"].includes(s.firstFrameSource) || s.firstFrameAssetId === undefined)
      || !candidateId(s.firstFrameSourceCandidateId)
      || s.firstFrameSourceCandidateId !== undefined && (s.firstFrameSource !== "PREVIOUS_TAIL" || s.firstFrameAssetId === undefined)
      || s.firstFrameSource === "PREVIOUS_TAIL" && s.firstFrameSourceCandidateId === undefined
      || !optionalString(s.prompt) || s.promptOverride!==undefined&&typeof s.promptOverride!=="boolean"
      || s.promptOverride===true&&(typeof s.prompt!=="string"||s.prompt.length>20000)
      || s.timeline.some(b => !b || typeof b.dialogue !== "string" || typeof b.action !== "string"
        || typeof b.sourceBeatId !== "string" || !optionalString(b.speaker) || !Number.isSafeInteger(b.sourceStart) || !Number.isSafeInteger(b.sourceEnd)
        || b.sourceStart < 0 || b.sourceEnd < b.sourceStart || !Number.isFinite(b.startSeconds) || !Number.isFinite(b.endSeconds)
        || b.startSeconds < 0 || b.endSeconds <= b.startSeconds || !nativeAuthoring&&b.endSeconds > s.durationSeconds || typeof b.actionContinuation !== "boolean"))
    || !["9:16", "16:9"].includes(d.settings.aspectRatio) || !Number.isFinite(d.settings.durationSeconds)
    || d.settings.durationSeconds < 1 || d.settings.durationSeconds > 30 || typeof d.settings.visualStyle !== "string"
    || d.settings.storyboardTemplate !== undefined && !["SMART", "FIXED_15", "FIXED_30"].includes(d.settings.storyboardTemplate)
    || d.settings.storyboardDensity !== undefined && !["RELAXED", "STANDARD", "DENSE"].includes(d.settings.storyboardDensity)
    || d.settings.directorRevision !== undefined && d.settings.directorRevision !== 4
    || !uniqueIds(d.assets) || !uniqueIds(d.beats) || !uniqueIds(d.shots)
    || ["character", "scene", "prop"].some(kind => d.assets.filter(asset => asset.kind === kind).length > 100)) throw Error("创作项目包含无效的素材或分镜数据");
  const recordObject = (item: unknown): item is Record<string, unknown> => !!item && typeof item === "object" && !Array.isArray(item);
  const recordText = (text: unknown, max: number, allowEmpty = true): text is string => typeof text === "string" && text.length <= max
    && (allowEmpty || !!text.trim());
  if (d.calibrationRecords !== undefined && (!Array.isArray(d.calibrationRecords) || d.calibrationRecords.length > 3
    || d.calibrationRecords.some(record => !recordObject(record) || !Number.isSafeInteger(record.taskId) || record.taskId <= 0
      || !recordText(record.operation, 64, false) || !/^[A-Z][A-Z_0-9]{0,63}$/.test(record.operation)
      || record.applicationSource !== undefined && record.applicationSource !== "RECOVERED_RESULT"
      || !recordText(record.createdAt, 80, false) || !/^\d{4}-\d{2}-\d{2}T/.test(record.createdAt) || !Number.isFinite(Date.parse(record.createdAt))
      || !recordText(record.sourceScript, 50000, ["SCRIPT_CREATE","SCRIPT_RECOMMEND"].includes(record.operation)) || !Array.isArray(record.warnings) || record.warnings.length > 100
      || record.warnings.some(warning => !recordText(warning, 2000))
      || record.assets !== undefined && (!Array.isArray(record.assets) || record.assets.length > 300
        || record.assets.some(asset => !recordObject(asset) || !recordText(asset.id, 100, false)
          || typeof asset.kind !== "string" || !["character", "scene", "prop"].includes(asset.kind) || !recordText(asset.name, 100) || !recordText(asset.description, 2000))
        || new Set(record.assets.map(asset => asset.id)).size !== record.assets.length)
      || record.shots !== undefined && (!Array.isArray(record.shots) || record.shots.length > 300
        || record.shots.some(shot => !recordObject(shot) || !recordText(shot.id, 100, false) || !recordText(shot.title, 20000)
          || !recordText(shot.sceneName, 20000) || !Array.isArray(shot.sourceQuotes) || shot.sourceQuotes.length > 1000
          || shot.sourceQuotes.some(quote => !recordText(quote, 50000, false) || !record.sourceScript.includes(quote)))
        || new Set(record.shots.map(shot => shot.id)).size !== record.shots.length))
    || new Set(d.calibrationRecords.map(record => record.taskId)).size !== d.calibrationRecords.length))
    throw Error("全片校准记录包含无效的任务、原文或结果数据");
  const validGroups = (groups: unknown) => groups === undefined || Array.isArray(groups) && groups.length <= 300
    && groups.every(group => group && typeof group.id === "string" && !!group.id && group.id.length <= 100
      && typeof group.title === "string" && group.title.length <= 200 && [15, 30].includes(group.targetDurationSeconds)
      && stringList(group.shotIds, 300) && group.shotIds.length > 0 && new Set(group.shotIds).size === group.shotIds.length)
    && new Set(groups.map(group => group.id)).size === groups.length
    && new Set(groups.flatMap(group => group.shotIds)).size === groups.flatMap(group => group.shotIds).length;
  if (!validGroups(d.storyboardGroups)) throw Error("导演段落数据无效");
  if (d.storyboardBackup !== undefined) {
    const backup = d.storyboardBackup;
    if (!backup || typeof backup !== "object" || Array.isArray(backup) || typeof backup.createdAt !== "string"
      || !Number.isFinite(Date.parse(backup.createdAt)) || typeof backup.script !== "string" || typeof backup.sourceScript !== "string"
      || backup.script.length > 50000 || backup.sourceScript.length > 50000 || !validGroups(backup.groups)) throw Error("分镜备份数据无效");
    readStudio({ ...d, script: backup.script, analysedScript: backup.script, storyboardSourceScript: backup.sourceScript,
      shots: backup.shots, storyboardGroups: backup.groups, originalStoryboard: backup.originalStoryboard, storyboardBackup: undefined });
  }
  const serialized = JSON.stringify(d);
  if (new TextEncoder().encode(serialized).byteLength > 2 * 1024 * 1024) throw Error("创作项目超过 2MiB，请使用素材链接并按集拆分");
  return JSON.parse(serialized) as StudioDocument;
}

export function studioPlanDraft(document: StudioDocument, title: string, options: { maxShotDurationSeconds?: number } = {}) {
  document = readStudio(document);
  if (!document.shots.length || document.shots.length > 300) throw Error("请先生成 1–300 个分镜");
  if (document.script !== document.analysedScript) throw Error("剧本已经修改，请重新识别并编排分镜");
  if (document.storyboardSourceScript !== document.script) throw Error("分镜对应的剧本已经变化或缺少原文快照，请重新编排分镜");
  const sourceBeats = parseScreenplay(document.script).beats;
  const signature = (beats: ScriptBeat[]) => JSON.stringify(beats.map(({ id, kind, text, speaker, sourceOrder }) => ({ id, kind, text, speaker, sourceOrder })));
  if (signature(sourceBeats) !== signature(document.beats)) throw Error("分镜原文依据与剧本不一致，请重新识别并编排");
  const validation = validateDialogueCoverage(document.beats, document.shots);
  if (!validation.valid) throw Error(validation.errors[0] || "原文校验未通过");
  return { title, topic: "剧本与分镜创作", scriptText: document.script, voicePlan: "画内对白使用视频原声，旁白使用独立配音",
    subtitlePlan: "未填写字幕的镜头不添加字幕", keepNotes: "保留原始对白与说话人", changeNotes: "创作空间编排",
    aspectRatio: document.settings.aspectRatio,
    shots: document.shots.map(shot => {
      if (options.maxShotDurationSeconds !== undefined && shot.durationSeconds > options.maxShotDurationSeconds)
        throw Error(`分镜 ${shot.order} 的 ${shot.durationSeconds} 秒超过当前模型 ${options.maxShotDurationSeconds} 秒上限，请调整时长或拆分镜头`);
      if (shot.durationSeconds < 1 || shot.durationSeconds > 60 || shot.timeline.some(b => b.endSeconds > shot.durationSeconds + .001)) throw Error(`分镜 ${shot.order} 的时间轴超出镜头时长`);
      const assetIds = resolveShotAssets(shot, document.assets).map(binding => binding.assetId);
      if (assetIds.length > 7) throw Error(`分镜 ${shot.order} 的参考素材超过当前模型入口的 7 张上限`);
      const prompt = compileShotPrompt(shot, document.assets, document.settings.visualStyle);
      const copyText = shot.timeline.filter(beat => beat.dialogue).map(beat => beat.dialogue).join("");
      if (prompt.length > 4000 || shot.visual.length > 1000 || copyText.length > 1000) throw Error(`分镜 ${shot.order} 内容超出长度限制，请拆分镜头`);
      const execution: VideoExecution = { transition: shot.transition === "continue" ? "CONTINUE" : "REBUILD", scene: shot.sceneName,
        camera: shot.camera || "", ...(shot.shotSize ? { shotSize: shot.shotSize } : {}), ...(shot.cameraPosition ? { cameraPosition: shot.cameraPosition } : {}),
        firstFramePrompt: compileFirstFramePrompt(shot, document.assets, document.settings.visualStyle), startState: shot.startState, endState: shot.endState, motionRequired: true,
        speech: shot.timeline.filter(b => b.dialogue).map(b => ({ speaker: b.speaker || "旁白", voice: "alloy", text: b.dialogue, speed: 1,
          startMs: Math.round(b.startSeconds * 1000), endMs: Math.round(b.endSeconds * 1000),
          source: /旁白|画外|解说/.test(b.speaker || "旁白") ? "SYNTHESIZED" : "NATIVE",
          kind: /旁白|解说/.test(b.speaker || "旁白") ? "NARRATION" : /画外/.test(b.speaker || "") ? "OFFSCREEN_DIALOGUE" : "DIALOGUE" })),
        effects: [], acceptance: ["人物、场景与本镜头一致", "保留原句与说话人，不添加额外对白"] };
      return { durationMs: Math.round(shot.durationSeconds * 1000), visual: shot.visual, copyText, subtitle: "", audioNote: "",
        generationMethod: "IMAGE_TO_VIDEO", prompt, sourceRange: shot.sourceBeatIds.length ? `${shot.sourceBeatIds[0]}–${shot.sourceBeatIds.at(-1)}`.slice(0, 40) : "", assetIds, execution,
        ...(shot.firstFrameAssetId && shot.firstFrameSource !== "PREVIOUS_TAIL" ? {firstFrameAssetId:shot.firstFrameAssetId} : {}) };
    }) };
}
