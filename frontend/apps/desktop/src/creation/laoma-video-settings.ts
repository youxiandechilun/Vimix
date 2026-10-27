import { hasBeatBoundary, normalizeVoiceReferences, type LaomaRawShot } from "./laoma-kernel.js";

/** main.js vC/Kp/Xp, original desktop 0.1.219. first_last is recovery-only. */
export interface LaomaVideoSettings {
  resolution: "480P" | "720P" | "1080P";
  ratio: "16:9" | "9:16" | "1:1" | "4:3";
  duration: number | null;
  referenceMode: "all" | "first" | "text";
  audio: boolean; watermark: boolean; carryTail: boolean;
  sendOrder: "forward" | "reverse"; concurrency: number;
  voiceConsistency: boolean;
  voiceReferences: ReturnType<typeof normalizeVoiceReferences>;
}
export function defaultVideoSettings(): LaomaVideoSettings {
  return { resolution: "480P", ratio: "9:16", duration: null, referenceMode: "all", audio: true, watermark: false,
    carryTail: false, sendOrder: "forward", concurrency: 50, voiceConsistency: false, voiceReferences: [] };
}
export function normalizeVideoSettings(value: unknown): Partial<LaomaVideoSettings> {
  if (!value || typeof value !== "object") return {};
  const source = value as Record<string, unknown>, result: Record<string, unknown> = {};
  for (const [name, accepted] of Object.entries({ resolution: ["480P", "720P", "1080P"], ratio: ["16:9", "9:16", "1:1", "4:3"],
    referenceMode: ["all", "first", "first_last", "text"], sendOrder: ["forward", "reverse"] })) {
    if (typeof source[name] === "string" && accepted.includes(source[name])) result[name] = source[name];
  }
  for (const name of ["audio", "watermark", "carryTail", "voiceConsistency"]) if (typeof source[name] === "boolean") result[name] = source[name];
  if (Array.isArray(source.voiceReferences)) result.voiceReferences = normalizeVoiceReferences(source.voiceReferences);
  if (source.duration === null || Number.isInteger(source.duration) && Number(source.duration) >= 1 && Number(source.duration) <= 30) result.duration = source.duration;
  if (Number.isInteger(source.concurrency) && Number(source.concurrency) >= 1 && Number(source.concurrency) <= 100) result.concurrency = Math.min(50, Number(source.concurrency));
  if (result.referenceMode === "first_last") { result.referenceMode = "all"; result.carryTail = false; }
  return result as Partial<LaomaVideoSettings>;
}
export const videoSettings = (value: unknown): LaomaVideoSettings => ({ ...defaultVideoSettings(), ...normalizeVideoSettings(value) });

export function setVideoReferenceMode(settings: LaomaVideoSettings, referenceMode: LaomaVideoSettings["referenceMode"]): LaomaVideoSettings {
  return { ...settings, referenceMode, ...(referenceMode === "text" ? { carryTail: false } : {}) };
}
export function setVideoGenerationMethod(settings: LaomaVideoSettings, carryTail: boolean): LaomaVideoSettings {
  return { ...settings, carryTail, ...(carryTail ? { sendOrder: "forward", referenceMode: settings.referenceMode === "text" ? "all" : settings.referenceMode }
    : { concurrency: 50 }) };
}
const name = (v: string) => v.trim().replace(/^@/, "");
const sameSet = (a: string[], b: string[]) => JSON.stringify([...new Set(a)].sort()) === JSON.stringify([...new Set(b)].sort());
export function canUseOriginalTail(previous: (LaomaRawShot & { episodeId?: string }) | undefined, next: LaomaRawShot & { episodeId?: string }): boolean {
  if (!previous || !previous.sceneName.trim() || previous.sceneName !== next.sceneName || (previous.episodeId || "") !== (next.episodeId || "")
    || hasBeatBoundary(previous, next)) return false;
  const a = previous.structuredPrompt?.characters, b = next.structuredPrompt?.characters;
  if (Array.isArray(a) && Array.isArray(b)) {
    if (!sameSet(a.map(name), b.map(name))) return false;
    const looks = (shot: LaomaRawShot) => (shot.structuredPrompt?.characterLooks ?? []).map(look => JSON.stringify([name(look.character), name(look.assetName)]));
    if (!sameSet(looks(previous), looks(next))) return false;
  }
  const state = next.structuredPrompt?.sceneState ?? "";
  if (/次日|翌日|第二天|数日后|多年后|数小时后|回忆|闪回|转场|换装后/.test(state)) return false;
  const time = (v: string) => /深夜|夜晚|夜里|夜间|晚上|午夜/.test(v) ? "night" : /白天|日间|上午|下午|中午|清晨|早晨/.test(v) ? "day" : "";
  const before = time(previous.structuredPrompt?.sceneState ?? ""), after = time(state);
  return !(before && after && before !== after);
}
