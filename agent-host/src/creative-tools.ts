import type { ToolSpec } from "./tool-spec.js";
import { canvasElementsSchema } from "./canvas-schema.js";

const observations = (maxItems: number) => ({ type: "array", items: { type: "string", maxLength: 300 }, maxItems });
export const CREATIVE_TOOL_SPECS: readonly ToolSpec[] = [
  {
    name: "vimix_canvas_save",
    description: "将当前创作项目的多个人物、场景、商品等分别保存到元素画布，关联各自素材和实际出现的镜头；整理已有方案时不需要重新生成方案或媒体。先project_get读取最新revision，新元素省略id，修改已有元素沿用其id，未传入的已有元素保留。参考视频分析元素仍用canvas_bind调整。",
    parameters: { type: "object", properties: {
      expectedRevision: { type: "string", minLength: 64, maxLength: 64 },
      elements: canvasElementsSchema,
    }, required: ["expectedRevision", "elements"], additionalProperties: false },
    risk: "write",
  },
  {
    name: "vimix_asset_inspect",
    description: "实际读取当前项目已选图片/人物商品资料图，返回图片像素供看图模型拆解可见元素。保存含参考图的图片设计前必须调用。",
    parameters: { type: "object", properties: { assetIds: { type: "array", items: { type: "integer", minimum: 1 }, minItems: 1, maxItems: 6 } }, required: ["assetIds"], additionalProperties: false },
    risk: "read",
  },
  {
    name: "vimix_canvas_bind",
    description: "修改当前项目明确的画布元素：替换商品/人物/场景/剧情/口播/音乐或恢复/移除。先project_get读取canvas.revision，必须按最新版本写；只改设置，不生成收费媒体。",
    parameters: {
      type: "object",
      properties: {
        expectedRevision: { type: "string", minLength: 64, maxLength: 64 },
        elementId: { type: "string", minLength: 1, maxLength: 64 },
        action: { type: "string", enum: ["KEEP", "REPLACE", "REMOVE"] },
        assetId: { type: "integer", minimum: 1 }, profileId: { type: "integer", minimum: 1 }, text: { type: "string", maxLength: 2000 },
      },
      required: ["expectedRevision", "elementId", "action"], additionalProperties: false,
    },
    risk: "write",
  },
  {
    name: "vimix_image_design_save",
    description: "保存独立海报/商品宣传图的可编辑设计和看图观察，返回可确认生成的设计卡。不会启动生成，不创建视频分镜，不自动收费。含参考图片时先asset_inspect；禁止把成分、功效、认证等猜测写成事实。",
    parameters: {
      type: "object",
      properties: {
        outputKind: { type: "string", enum: ["POSTER", "PRODUCT_IMAGE"] }, title: { type: "string", minLength: 1, maxLength: 100 },
        sourceAssetIds: { type: "array", items: { type: "integer", minimum: 1 }, maxItems: 4 },
        visibleElements: observations(30), colorPalette: observations(12),
        composition: { type: "string", minLength: 1, maxLength: 1000 }, visibleText: observations(30), uncertainties: observations(20),
        headline: { type: "string", maxLength: 300 }, body: { type: "string", maxLength: 1000 }, prompt: { type: "string", minLength: 1, maxLength: 2400 },
        aspectRatio: { type: "string", enum: ["1:1", "9:16", "16:9"], description: "商品宣传图通常1:1；短视频封面可9:16；横图16:9" },
      },
      required: ["outputKind", "title", "sourceAssetIds", "visibleElements", "colorPalette", "composition", "visibleText", "uncertainties", "headline", "body", "prompt", "aspectRatio"],
      additionalProperties: false,
    },
    risk: "write",
  },
];
