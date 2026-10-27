import { normalizeSegmentSettings, type LaomaSegmentSettings } from "./laoma-kernel.js";

/** main.js r0/uA/dA/mA/Ki/n0, desktop 0.1.219; see the parity ledger. */
export const LAOMA_DIRECTOR_TEMPLATES = ["智能导演分镜", "短剧15秒分镜专用", "短剧专用15秒分镜", "短剧专用30秒分镜",
  "老马AI短剧", "短剧专用", "首尾帧（弯弓重排）", "标准分镜", "自由创作"] as const;
export type LaomaDirectorTemplate = typeof LAOMA_DIRECTOR_TEMPLATES[number];
export interface LaomaInferenceSettings {
  template: LaomaDirectorTemplate;
  preferredDuration: 10 | 15 | 30;
  stateReviewMode: "fast" | "same";
  timingMode?: "fixed" | "intelligent";
  density?: "compact" | "relaxed";
  modelId?: string;
  speechRate?: "fast";
  promptTemplateRevision?: 2 | 3 | 4;
}
export interface LaomaSettingsStorage { getItem(key: string): string | null; setItem(key: string, value: string): void }
export interface LaomaInferenceRecovery {
  savedSettings?: LaomaSegmentSettings;
  hasStoryboards?: boolean;
  existingTemplate?: LaomaDirectorTemplate;
  preserveLegacyRecovery?: boolean;
}
const legacyTemplate = "短剧15秒分镜专用";
const intelligentTemplate = "智能导演分镜";
const special15 = "短剧专用15秒分镜", special30 = "短剧专用30秒分镜";
const templates: readonly string[] = LAOMA_DIRECTOR_TEMPLATES;
export function specialTemplateId(template: string): LaomaSegmentSettings["promptTemplate"] {
  return template === special15 ? "short-drama-15" : template === special30 ? "short-drama-30" : undefined;
}
export function specialTemplateName(template: string | undefined): LaomaDirectorTemplate | undefined {
  return template === "short-drama-15" ? special15 : template === "short-drama-30" ? special30 : undefined;
}
export const inferenceSettingsKey = (projectId: string, episodeId?: string | null) => `lm-drama-inference-settings:${projectId}:${episodeId ?? "full"}`;
/** Original chunk-5IELXOV3.js l (main import nu); model IDs are strings. */
export function isOriginalInferenceModelId(value: unknown): value is string {
  return value === "deepseek-official-v4-pro" || value === "deepseek-official-flash" || value === "kuaizi-deepseek-v4-pro" ||
    value === "kuaipao-gpt-6.1-sol" || value === "dashscope-qwen3.8-flash";
}
export function readInferenceSettings(projectId: string, episodeId?: string | null, storage?: LaomaSettingsStorage,
  fallbackTemplate: string = legacyTemplate): LaomaInferenceSettings {
  const result: LaomaInferenceSettings = { template: (templates.includes(fallbackTemplate) ? fallbackTemplate : legacyTemplate) as LaomaDirectorTemplate,
    preferredDuration: 15, stateReviewMode: "fast" };
  try {
    const saved = JSON.parse((storage ?? localStorage).getItem(inferenceSettingsKey(projectId, episodeId)) ?? "null");
    if (templates.includes(saved?.template)) result.template = saved.template;
    if ([10, 15, 30].includes(saved?.preferredDuration)) result.preferredDuration = saved.preferredDuration;
    if (saved?.stateReviewMode === "fast" || saved?.stateReviewMode === "same") result.stateReviewMode = saved.stateReviewMode;
    if (saved?.timingMode === "fixed" || saved?.timingMode === "intelligent") result.timingMode = saved.timingMode;
    if (saved?.density === "compact" || saved?.density === "relaxed") result.density = saved.density;
    if (isOriginalInferenceModelId(saved?.modelId)) result.modelId = saved.modelId;
    if (saved?.speechRate === "fast") result.speechRate = "fast";
    if ([2, 3, 4].includes(saved?.promptTemplateRevision) && specialTemplateId(result.template)) result.promptTemplateRevision = saved.promptTemplateRevision;
  } catch { /* Original corrupt/unavailable storage falls back to the defaults. */ }
  if (specialTemplateId(result.template)) {
    result.preferredDuration = result.template === special30 ? 30 : 15;
    result.timingMode = "fixed"; result.density = "relaxed"; delete result.speechRate;
  }
  return result;
}
export function recoverInferenceSettings(current: LaomaInferenceSettings, recovery: LaomaInferenceRecovery): LaomaInferenceSettings {
  const result = { ...current };
  if (recovery.savedSettings) {
    const saved = recovery.savedSettings;
    result.template = specialTemplateName(saved.promptTemplate) ?? intelligentTemplate;
    result.preferredDuration = saved.duration; result.timingMode = saved.timingMode; result.density = saved.density;
    delete result.speechRate; delete result.promptTemplateRevision;
    if (saved.speechRate === "fast") result.speechRate = "fast";
    if (saved.promptTemplateRevision !== undefined) result.promptTemplateRevision = saved.promptTemplateRevision;
    if (saved.promptTemplate && !recovery.preserveLegacyRecovery) result.promptTemplateRevision = 4;
    return result;
  }
  if (recovery.hasStoryboards) {
    if (recovery.existingTemplate && !specialTemplateId(recovery.existingTemplate) && specialTemplateId(result.template)) {
      result.template = recovery.existingTemplate; delete result.promptTemplateRevision;
    }
    return result;
  }
  if (recovery.preserveLegacyRecovery) return result;
  const duration = specialTemplateId(result.template) ? result.template === special30 ? 30 : 15 : result.preferredDuration === 30 ? 30 : 15;
  result.template = duration === 30 ? special30 : special15; result.preferredDuration = duration;
  result.timingMode = "fixed"; result.density = "relaxed"; result.promptTemplateRevision = 4; delete result.speechRate;
  return result;
}
export function readPendingInferenceSettings(projectId: string, episodeId?: string | null, storage?: LaomaSettingsStorage):
  { pending: boolean; settings?: LaomaSegmentSettings } {
  try {
    const source = storage ?? localStorage, suffix = `${projectId}:${episodeId ?? "full"}`;
    for (const prefix of ["storyboard-segments-v1:", "storyboard-verbatim-v1:", "desktop-inference-v1:"]) {
      const value = source.getItem(prefix + suffix);
      if (value !== null) {
        try {
          const journal = JSON.parse(value), settings = journal?.request?.segmentInput?.settings ?? journal?.input?.settings;
          return { pending: true, ...(settings ? { settings: normalizeSegmentSettings(settings) } : {}) };
        } catch { return { pending: true }; }
      }
    }
  } catch { /* Original storage read failure is not a pending operation. */ }
  return { pending: false };
}
export function saveInferenceSettings(projectId: string, episodeId: string | null | undefined, settings: LaomaInferenceSettings, storage?: LaomaSettingsStorage): boolean {
  try { (storage ?? localStorage).setItem(inferenceSettingsKey(projectId, episodeId), JSON.stringify(settings)); return true; }
  catch { return false; }
}
