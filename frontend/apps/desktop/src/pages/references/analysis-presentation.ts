import type { AnalysisReport } from "@/types/content";

export type AnalysisShot = NonNullable<AnalysisReport["shots"]>[number];

const text = (value: string | null | undefined): string => value?.trim() ?? "";
const usable = (value: string | null | undefined): boolean => Boolean(text(value))
  && !/^(?:[—–-]+|未分析|未描述|未知|无|不详)$/.test(text(value));
const seconds = (value: unknown): value is number => typeof value === "number" && Number.isFinite(value) && value >= 0;

/** 描述是否存在与是否取得证据分开统计，旧版占位时间轴不能算成逐镜分析。 */
export function hasShotDescription(shot: AnalysisShot): boolean {
  return [shot.framing, shot.subject, shot.action, shot.scene].some(usable);
}

export function shotEvidenceTime(report: AnalysisReport | null, index: number): number | null {
  const frame = report?.visualCoverage?.frames?.find(item => item.shotIndex === index + 1 && seconds(item.atSec));
  return frame?.atSec ?? null;
}

/** 浏览预览可以重新取帧，但不能把新预览冒充模型分析时取得的证据。 */
export function shotPreviewTime(report: AnalysisReport | null, shot: AnalysisShot, index: number): number | null {
  const evidence = shotEvidenceTime(report, index);
  if (evidence !== null) return evidence;
  if (!seconds(shot.startSec)) return null;
  return seconds(shot.endSec) && shot.endSec > shot.startSec ? (shot.startSec + shot.endSec) / 2 : shot.startSec;
}

/** frame-12 在旧报告中是抽样顺序，绝不据此定位成第12个镜头。 */
export function findingEvidenceTime(report: AnalysisReport | null, evidence: string | null | undefined): number | null {
  if (!evidence) return null;
  const labels = evidence.match(/\bframe-\d+\b/gi) ?? [];
  for (const label of labels) {
    const frame = report?.visualCoverage?.frames?.find(item => item.label.toLowerCase() === label.toLowerCase() && seconds(item.atSec));
    if (frame) return frame.atSec;
  }
  const time = /(?:^|[^\d])(?:(\d{1,2}):)?(\d{1,2}):(\d{2})(?:\.(\d+))?(?!\d)/.exec(evidence);
  if (!time || Number(time[3]) >= 60 || (time[1] && Number(time[2]) >= 60)) return null;
  return Number(time[1] ?? 0) * 3600 + Number(time[2]) * 60 + Number(time[3]) + Number(`0.${time[4] ?? "0"}`);
}

/** 只把有真实时间交集的口播放进镜头；无时间戳转写保留在全文，不能猜配镜头。 */
export function shotTranscript(report: AnalysisReport | null, shot: AnalysisShot): string {
  if (!seconds(shot.startSec) || !seconds(shot.endSec) || shot.endSec <= shot.startSec) return "";
  return (report?.transcript ?? []).filter(segment => {
    if (!seconds(segment.startSec) || !text(segment.text)) return false;
    const end = seconds(segment.endSec) ? segment.endSec : segment.startSec;
    return end > segment.startSec ? segment.startSec < shot.endSec! && end > shot.startSec!
      : segment.startSec >= shot.startSec! && segment.startSec < shot.endSec!;
  }).map(segment => text(segment.text)).join(" ");
}

export function analysisShotRows(report: AnalysisReport | null) {
  return (report?.shots ?? []).map((shot, index) => ({
    shot, index, described: hasShotDescription(shot), evidenceAt: shotEvidenceTime(report, index),
    previewAt: shotPreviewTime(report, shot, index), transcript: shotTranscript(report, shot),
    fields: [
      ["景别 / 机位", shot.framing], ["主体", shot.subject], ["动作", shot.action], ["场景", shot.scene], ["转场", shot.transition],
    ].filter((entry): entry is [string, string] => usable(entry[1])),
  }));
}
