import { buildVideoBindings } from "./laoma-director-engine.js";
import { canUseOriginalTail, videoSettings } from "./laoma-video-settings";
import { originalProjectionCurrent, originalShot } from "./original-storyboard-state";
import { resolveShotAssets, resolveShotAssetDefinitions } from "./algorithms";
import { resolveScriptStylePrompt } from "./visual-presets";
import { studioVideoPromptIsCurrent } from "./studio-video-prompt-source";
import type { StudioDocument } from "./studio-document";
import type { CreationShot } from "./types";
import type { MediaPlanInput } from "@/components/studio/use-media-studio";
import { canUseStudioPreviousTail } from "./studio-first-frame-decision";

export function hasManualStudioFirstFrame(shot: CreationShot): boolean {
  return !!shot.firstFrameAssetId && (!shot.firstFrameSource || shot.firstFrameSource === "MANUAL");
}

export function studioFirstFrameMode(document: StudioDocument, shot: CreationShot) {
  const index = document.shots.findIndex(item => item.id === shot.id);
  const previous = document.shots[index - 1];
  if (previous && !(previous.videoAssetId && !previous.videoCandidateId)
    && canUseStudioPreviousTail(previous, shot)) return "PREVIOUS_TAIL";
  if (hasManualStudioFirstFrame(shot)) return undefined;
  if (!previous || previous.videoAssetId && !previous.videoCandidateId) return "GENERATE";
  if (!shot.firstFrameDecision && videoSettings(document.settings.video).carryTail
    && document.originalStoryboard?.provenance !== "VIMIX_COMPAT" && originalProjectionCurrent(document)) {
    const raw = originalShot(document.originalStoryboard, shot.id);
    if (raw && canUseOriginalTail(originalShot(document.originalStoryboard, previous.id), raw)) return "PREVIOUS_TAIL";
  }
  return "GENERATE";
}

export type StudioVideoPromptOrigin = "manual"|"ai"|"original"|"legacy";
export function studioVideoPromptOrigin(document:StudioDocument,shot:CreationShot):StudioVideoPromptOrigin {
  if(shot.promptOverride)return "manual";
  if(shot.videoPrompt!==undefined)return "ai";
  if(document.originalStoryboard?.provenance!=="VIMIX_COMPAT"&&originalProjectionCurrent(document)
    &&originalShot(document.originalStoryboard,shot.id)?.prompt)return "original";
  return "legacy";
}

/** Historical drafts contain authored facts, not an AI-authored video paragraph.
 * Keep that distinction visible and avoid manufacturing a generic rules essay. */
function legacyPrompt(document:StudioDocument,shot:CreationShot,hasReferences:boolean):string {
  const raw=document.originalStoryboard?.provenance==="VIMIX_COMPAT"?originalShot(document.originalStoryboard,shot.id):undefined;
  const supplement=shot.prompt&&shot.prompt!==raw?.prompt?shot.prompt:"";
  const definitions=hasReferences?[]:resolveShotAssetDefinitions(shot,document.assets).map(asset=>{
    let description=asset.description;
    if(asset.kind==="scene"&&shot.characters.length)description=description
      .replace(/^视觉画面[：:]\s*[（(]空镜头[）)]\s*[,，]\s*[（(]无人物[）)]\s*[,，。]?\s*/u, "");
    return [asset.name,description,asset.voiceDescription].filter(Boolean).join("：");
  });
  const stages=shot.timeline.map(piece=>`[${piece.startSeconds}–${piece.endSeconds}秒] ${[
    piece.action,piece.dialogue?`${piece.speaker||"原文说话人"}：${piece.dialogue}`:""].filter(Boolean).join(" ")}`);
  return [shot.visual,resolveScriptStylePrompt(document.settings.visualStyle,{includeCamera:false}),
    `本镜${shot.durationSeconds}秒，${document.settings.aspectRatio}；场景：${shot.sceneName}`,
    [shot.shotSize,shot.cameraPosition,shot.camera].filter(Boolean).join("；"),
    shot.startState?`起始：${shot.startState}`:"",...stages,shot.endState?`结束：${shot.endState}`:"",
    supplement,...definitions].filter(Boolean).join("\n\n");
}

/** AI writes the shot-specific body. Code checks its source and appends only
 * the actual image roles needed for this submission. Preview uses this path too. */
function videoParts(document: StudioDocument, shot: CreationShot, modelId?: string) {
  const settings = videoSettings(document.settings.video);
  const firstFrame = shot.firstFrameAssetId ?? null;
  const raw = !shot.promptOverride&&originalProjectionCurrent(document) ? originalShot(document.originalStoryboard, shot.id) : undefined;
  const compatible = document.originalStoryboard?.provenance === "VIMIX_COMPAT";
  let referenceAssetIds = settings.referenceMode === "all" ? resolveShotAssets(shot, document.assets).map(item => item.assetId).filter(id => id !== firstFrame) : [];
  const origin=studioVideoPromptOrigin(document,shot);
  let prompt:string;
  if(origin==="manual")prompt=shot.prompt??"";
  else if(origin==="ai"){
    if(typeof shot.videoPrompt!=="string"||!shot.videoPrompt.trim()||shot.videoPrompt.length>16000)throw Error("AI视频提示词需为1至16000字符，原稿已保留");
    if(!studioVideoPromptIsCurrent(document,shot))throw Error("分镜或素材已变化，请先AI优化本镜的视频提示词；原正文与已有视频保留");
    prompt=shot.videoPrompt;
  }else if(origin==="original")prompt=raw!.prompt;
  else prompt=legacyPrompt(document,shot,referenceAssetIds.length>0);
  if (origin==="original" && raw && !compatible && settings.referenceMode === "all") {
    const group = (kind: "character" | "scene" | "prop") => document.assets.filter(asset => asset.kind === kind).map(asset => ({ ...asset,
      imageUrl: asset.imageUrl ?? "", referenceImages: asset.referenceImages ?? [] }));
    const result = buildVideoBindings({ scriptText: document.script, visualStyle: document.settings.visualStyle,
      characters: group("character"), scenes: group("scene"), props: group("prop") }, raw, prompt,
      shot.firstFrameSource === "PREVIOUS_TAIL" ? shot.firstFrameUrl : undefined, { requireImages: false, modelId });
    const imageIds = new Map(document.assets.filter(asset => asset.assetId && asset.imageUrl).map(asset => [asset.imageUrl!, asset.assetId!]));
    if (firstFrame && shot.firstFrameUrl) imageIds.set(shot.firstFrameUrl, firstFrame);
    referenceAssetIds = result.images.map(image => {
      const id = imageIds.get(image.url);
      if (!id) throw Error("原分镜引用的图片未关联有效素材，请重新选择对应成品图");
      return id;
    }).filter(id => id !== firstFrame);
    prompt = result.prompt;
  }
  if(origin==="ai"||origin==="legacy"){
    const bindings=resolveShotAssets(shot,document.assets).filter(binding=>referenceAssetIds.includes(binding.assetId));
    const roles=referenceAssetIds.map((id,index)=>`图${index+1}=${bindings.find(binding=>binding.assetId===id)?.labels.join("、")||"本镜素材"}`);
    if(firstFrame)prompt=`输入首帧：本镜第0秒画面。开场沿用这张图的取景、人物位置与大小、姿态及持物状态。从图中已有的状态开始表演，再按镜内时序完成动作。\n\n${prompt}`;
    if(roles.length)prompt+=`\n\n参考图对应：${roles.join("；")}`;
  }
  if (!prompt.trim() || prompt.length > 20000) throw Error("视频提示词需为1至20000字符，不会截断后提交");
  return { prompt, referenceAssetIds: [...new Set(referenceAssetIds)], firstFrameAssetId: firstFrame };
}

/** Available even before selecting a required first frame, so the editor can show
 * the exact full text that will be submitted after generation prerequisites pass. */
export function studioVideoPrompt(document: StudioDocument, shot: CreationShot, modelId?: string): string {
  return videoParts(document, shot, modelId).prompt;
}

/** Can run before spending on prose, without requiring a fresh body or frame. */
export function assertStudioVideoTiming(shot:CreationShot,maxSeconds=30):void {
  const duration = shot.durationSeconds;
  if (shot.prompt?.startsWith("【短剧专用｜15秒】") && duration !== 15) throw Error("短剧专用固定为15秒，请将分镜时长设为15秒");
  if (!Number.isSafeInteger(duration) || duration < 1 || duration > 30) throw Error("视频时长请选择1至30秒整数，分镜原时长不会被截短");
  if(duration>maxSeconds)throw Error(`当前视频模型每镜最多${maxSeconds}秒，请先调整镜长或拆分镜头`);
  const requiredDuration = Math.max(0, ...shot.timeline.map(piece => piece.endSeconds));
  if (duration < requiredDuration) throw Error(`该分镜需要至少 ${requiredDuration} 秒，当前选择 ${duration} 秒，请调整视频时长`);
}

export function studioVideoInput(document: StudioDocument, shot: CreationShot, modelId?: string): MediaPlanInput {
  // The visible shot duration owns this request, including historical projects.
  assertStudioVideoTiming(shot);
  const duration=shot.durationSeconds;
  const parts = videoParts(document, shot, modelId);
  const decision = studioFirstFrameMode(document, shot);
  if (decision === "GENERATE" && (!parts.firstFrameAssetId || shot.firstFrameSource !== "GENERATED"))
    throw Error(`镜头 ${shot.order} 需要先生成并固定本镜首帧`);
  if (decision === "PREVIOUS_TAIL") {
    if (!parts.firstFrameAssetId || shot.firstFrameSource !== "PREVIOUS_TAIL" || !shot.firstFrameSourceCandidateId)
      throw Error(`镜头 ${shot.order} 需要先提取前一镜的实际尾帧`);
  }
  if (!parts.firstFrameAssetId || !Number.isSafeInteger(parts.firstFrameAssetId) || parts.firstFrameAssetId < 1)
    throw Error("请先为当前镜头固定有效的首帧图");
  return { kind: "VIDEO", title: shot.title.slice(0, 100), count: 1, ...parts,
    aspectRatio: document.settings.aspectRatio, durationSeconds: duration };
}
