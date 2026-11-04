import { validatedScriptCreationBrief } from "./script-creation";
import type { StudioDocument } from "./studio-document";
import type { CreationShot } from "./types";

/** The film target is independent from the 15/30-second director planning segment. */
export function studioTargetDurationSeconds(document: Pick<StudioDocument,"script"|"scriptDraft"|"scriptBrief"|"settings">): number | null {
  const { targetDurationSeconds: seconds, targetDurationSourceScript: source } = document.settings;
  if (seconds != null && (typeof seconds !== "number" || !Number.isFinite(seconds) || seconds < 1 || seconds > 3600))
    throw Error("全片目标时长需为1至3600秒");
  if (source !== undefined && (typeof source !== "string" || source.length > 50000)) throw Error("全片目标时长的剧本来源无效");
  if (seconds != null && (source === undefined || source === document.script)) return seconds;
  if (document.script.trim() && document.scriptDraft?.trim() === document.script.trim()) {
    try { return validatedScriptCreationBrief(document.scriptBrief).durationSeconds; } catch { /* Older imported scripts may have no creation brief. */ }
  }
  return null;
}

export function assertStudioDurationTotal(shots: Pick<CreationShot,"durationSeconds">[], expected: number, label = "全片目标时长"): void {
  if (!Number.isFinite(expected) || expected <= 0) throw Error(`${label}无效，原剧本与已有视频保留`);
  const actual = shots.reduce((sum,shot) => sum + shot.durationSeconds, 0);
  if (!Number.isFinite(actual) || Math.abs(Math.round(actual * 1000) - Math.round(expected * 1000)) > 100)
    throw Error(`${label}为 ${expected} 秒，当前分镜合计 ${Number.isFinite(actual) ? Number(actual.toFixed(3)) : "无效"} 秒，请调整分镜或重新编排；原剧本与已有视频保留`);
}

/** Read-only checks preserve old results; only new generation/composition is blocked. */
export function assertStudioTargetDuration(document: StudioDocument, shots = document.shots): void {
  const target = studioTargetDurationSeconds(document);
  if (target !== null) assertStudioDurationTotal(shots,target);
}
