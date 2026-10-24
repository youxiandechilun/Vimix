import type { AnalysisRow } from "@/types/content";

export function requestedAnalysisVersion(value: unknown): number | null {
  if (value === undefined) return null;
  if (typeof value !== "string" || !/^[1-9]\d*$/.test(value) || !Number.isSafeInteger(Number(value))) {
    throw new Error("分析版本参数无效，请从任务列表或视频详情重新打开");
  }
  return Number(value);
}

/** 指定版本必须属于当前视频；不存在时明确失败，禁止退回最新版本。 */
export function selectAnalysisVersion(versions: AnalysisRow[], videoId: number, requested: number | null): number | null {
  const selected = requested === null ? versions[0] : versions.find(version => version.id === requested);
  if (!selected && requested === null) return null;
  if (!selected || selected.referenceVideoId !== videoId) {
    throw new Error("指定的分析版本不属于当前视频，或已不可用");
  }
  return selected.id;
}
