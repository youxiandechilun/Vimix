import { buildVideoBindings } from "./laoma-director-engine.js";
import { videoSettings } from "./laoma-video-settings";
import { originalProjectionCurrent, originalShot } from "./original-storyboard-state";
import { compileShotPrompt, resolveShotAssets } from "./algorithms";
import type { StudioDocument } from "./studio-document";
import type { CreationShot } from "./types";
import type { MediaPlanInput } from "@/components/studio/use-media-studio";

/** User-selected first frame remains separate, as requested. Auxiliary images
 * for original timelines use the original client's t0 ordering and prompt bindings. */
export function studioVideoInput(document: StudioDocument, shot: CreationShot, modelId?: string): MediaPlanInput {
  const settings = videoSettings(document.settings.video);
  const duration=settings.duration??shot.durationSeconds;
  if(shot.prompt?.startsWith("【短剧专用｜15秒】")&&(shot.durationSeconds!==15||duration!==15))throw Error("短剧专用固定为15秒，请将视频时长设为跟随分镜或15秒");
  if(!Number.isSafeInteger(duration)||duration<1||duration>30)throw Error("视频时长请选择1至30秒整数，分镜原时长不会被截短");
  const requiredDuration=Math.max(0,...shot.timeline.map(piece=>piece.endSeconds));
  if(duration<requiredDuration)throw Error(`该分镜需要至少 ${requiredDuration} 秒，当前选择 ${duration} 秒，请调整视频时长`);
  const firstFrame = settings.referenceMode === "text" ? null : shot.firstFrameAssetId ?? null;
  if (settings.referenceMode === "first" && !firstFrame) throw Error("请先为当前镜头选择首帧图");
  const raw = !shot.promptOverride&&originalProjectionCurrent(document) ? originalShot(document.originalStoryboard, shot.id) : undefined;
  let prompt = raw?.prompt || compileShotPrompt(settings.referenceMode === "all" ? shot : { ...shot, characterLooks: {} },
    settings.referenceMode === "all" ? document.assets : [], document.settings.visualStyle);
  let referenceAssetIds = settings.referenceMode === "all" ? resolveShotAssets(shot, document.assets).map(item => item.assetId).filter(id => id !== firstFrame) : [];
  if (raw && settings.referenceMode === "all") {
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
  if (!prompt.trim() || prompt.length > 20000) throw Error("视频提示词需为1至20000字符，不会截断后提交");
  return { kind: "VIDEO", title: shot.title.slice(0, 100), count: 1, prompt, referenceAssetIds: [...new Set(referenceAssetIds)],
    firstFrameAssetId: firstFrame, aspectRatio: document.settings.aspectRatio, durationSeconds: duration };
}
