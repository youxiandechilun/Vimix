import type { Shot, VideoAspectRatio } from "@/types/content";

export const generationMethods: [Shot["generationMethod"], string][] = [
  ["IMAGE_TO_VIDEO", "图生视频"], ["TEXT_TO_VIDEO", "文生视频"], ["VIDEO_TO_VIDEO", "视频生视频"], ["REFERENCE_TO_VIDEO", "参考图生视频"],
  ["TEXT_TO_IMAGE", "文生图"], ["IMAGE_EDIT", "图像编辑"],
];
export const generationMethodLabel = (value: Shot["generationMethod"]): string => generationMethods.find(([key]) => key === value)?.[1] ?? value;
export const videoAspectLabel = (value?: VideoAspectRatio | "1:1" | "2:1"): string => value === "2:1" ? "角色设定 2:1" : value === "1:1" ? "方形 1:1" : value === "16:9" ? "横屏 16:9" : "竖屏 9:16";

/** 时间轴始终由当前版本各段时长累加，不保存另一份可漂移的开始／结束时间。 */
export function planTimeline<T extends Pick<Shot, "durationMs">>(shots: readonly T[]): { shot: T; startMs: number; endMs: number }[] {
  let offset = 0;
  return shots.map(shot => {
    const startMs = offset;
    offset += Math.max(0, Number.isFinite(shot.durationMs) ? shot.durationMs : 0);
    return { shot, startMs, endMs: offset };
  });
}

export function planTime(ms: number): string {
  const safe = Math.max(0, Number.isFinite(ms) ? ms : 0);
  const minutes = Math.floor(safe / 60_000);
  const seconds = Number(((safe % 60_000) / 1000).toFixed(3));
  return `${String(minutes).padStart(2, "0")}:${String(seconds).padStart(seconds < 10 ? String(seconds).length + 1 : 2, "0")}`;
}
