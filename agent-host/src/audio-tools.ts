import type { ToolSpec } from "./tool-spec.js";

const time = { type: "integer", minimum: 0, maximum: 86_400_000 };
const source = {
  assetId: { type: "integer", minimum: 1 }, candidateId: { type: "integer", minimum: 1 },
  kind: { type: "string", enum: ["VOICE", "MUSIC", "SFX"] },
};
export const AUDIO_TOOL_SPECS: readonly ToolSpec[] = [
  {
    name: "vimix_audio_get", description: "读取本项目真实音轨、版本、源区间、项目播放区间、音量和淡入淡出。",
    parameters: { type: "object", properties: {}, additionalProperties: false }, risk: "read",
  },
  {
    name: "vimix_audio_analyze", description: "分析一个已授权音频源的真实时长、能量与节拍估算，并返回建议音轨。VOICE可转写；MUSIC/SFX不作为讲话转写。建议不会自动保存，需结合用户请求确认安排。",
    parameters: { type: "object", properties: source, required: ["kind"], additionalProperties: false }, risk: "read",
  },
  {
    name: "vimix_audio_save", description: "按audio_get的最新revision保存本项目完整音轨列表；保留用户其他轨道，使用最新方案镜头累计时间定位，如高潮放第二镜。不能直接提交收费配音。",
    parameters: {
      type: "object", properties: {
        revision: { type: "integer", minimum: 0 }, originalVolume: { type: "number", minimum: 0, maximum: 2 },
        tracks: {
          type: "array", maxItems: 30, items: {
            type: "object", properties: {
              ...source, id: { type: "string", format: "uuid" }, label: { type: "string", maxLength: 120 },
              sourceStartMs: time, sourceEndMs: time, projectStartMs: time, projectEndMs: time,
              volume: { type: "number", minimum: 0, maximum: 2 }, loop: { type: "boolean" }, fadeInMs: time, fadeOutMs: time,
              muted: { type: "boolean" }, subtitles: { type: "boolean" },
            },
            required: ["id", "kind", "label", "sourceStartMs", "sourceEndMs", "projectStartMs", "projectEndMs", "volume", "loop", "fadeInMs", "fadeOutMs", "muted", "subtitles"], additionalProperties: false,
          },
        },
      }, required: ["revision", "originalVolume", "tracks"], additionalProperties: false,
    }, risk: "write",
  },
];
