import type { PlanDetail, Shot } from "@/types/content";

/** 旧版单图 INPUT 是首帧；新方案 FIRST_FRAME 与辅助参考图分别保存。 */
export function videoShotInputs(detail: PlanDetail, shot: Shot): { firstFrameAssetId: number | null; referenceAssetIds: number[] } {
  const referenceAssetIds = detail.shotAssets[String(shot.id)] ?? [];
  const firstFrameAssetId = detail.firstFrameAssets?.[String(shot.id)] ?? null;
  if (firstFrameAssetId === null && shot.generationMethod === "IMAGE_TO_VIDEO" && referenceAssetIds.length === 1)
    return { firstFrameAssetId: referenceAssetIds[0]!, referenceAssetIds: [] };
  return { firstFrameAssetId, referenceAssetIds };
}
