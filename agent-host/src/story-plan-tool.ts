import type { ToolSpec } from "./tool-spec.js";

/** A small story outline; executable shots and media prompts belong to the next stage. */
export const STORY_PLAN_TOOL: ToolSpec = {
  name: "vimix_story_plan_save",
  description: "保存总体文字方案：故事、完整剧本来源、粗段落、总时长及替换策略；尚不细化逐镜首帧、机位、声音时码或验收。不开始图片或视频生成。",
  parameters: {
    type: "object",
    properties: {
      title: { type: "string", minLength: 1, maxLength: 100 },
      summary: { type: "string", minLength: 1, maxLength: 4000 },
      script: { type: "string", maxLength: 100000, description: "sourceScript完整且未改写时省略，由服务端原样继承；本轮提供完整新剧本或明确改写时填写完整原句，不用段落摘要代替剧本。" },
      targetDurationSec: { type: "number", minimum: 1, maximum: 7200 },
      aspectRatio: { type: "string", enum: ["9:16", "16:9"] },
      segments: {
        type: "array", minItems: 1, maxItems: 20,
        items: {
          type: "object",
          properties: {
            title: { type: "string", minLength: 1, maxLength: 100 },
            content: { type: "string", minLength: 1, maxLength: 4000 },
            startSec: { type: "number", minimum: 0 },
            endSec: { type: "number", minimum: 0 },
          },
          required: ["title", "content", "startSec", "endSec"], additionalProperties: false,
        },
      },
      keepNotes: { type: "string", maxLength: 4000 },
      changeNotes: { type: "string", maxLength: 4000 },
    },
    required: ["title", "summary", "targetDurationSec", "aspectRatio", "segments"], additionalProperties: false,
  },
  risk: "write",
};
