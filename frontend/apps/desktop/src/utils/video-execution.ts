import type { VideoExecution } from "@/types/content";

export function readVideoExecution(value: string | null | undefined): VideoExecution | null {
  if (!value) return null;
  try { return JSON.parse(value) as VideoExecution; } catch { return null; }
}
export function newVideoExecution(): VideoExecution {
  return { transition: "REBUILD", scene: "", camera: "", firstFramePrompt: "", startState: "", endState: "",
    motionRequired: true, speech: [], effects: [], acceptance: [] };
}
export const speechTime = (ms: number): string => `${(ms / 1000).toFixed(2).replace(/\.?0+$/, "")} 秒`;
