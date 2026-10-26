/** 创作实体与分镜一起保存；素材归属来自看图及用户说明，不按文件名猜测。 */
export const canvasElementSchema = {
  type: "object",
  properties: {
    id: { type: "string", minLength: 1, maxLength: 64, description: "更新时使用 project_get.canvas 返回的稳定元素 ID；新人物或新场景省略，不复用其他实体的 ID。" },
    type: { type: "string", enum: ["CHARACTER", "PRODUCT", "SCENE", "PLOT", "VOICE", "MUSIC", "SFX"] },
    name: { type: "string", minLength: 1, maxLength: 100 },
    description: { type: "string", maxLength: 2000, description: "区分用户提供的设定、图片中实际可见的内容和待补信息。无场景图时写文字设定，不声称已提供图片。" },
    assetIds: { type: "array", items: { type: "integer", minimum: 1 }, maxItems: 20, uniqueItems: true,
      description: "属于这个人物/场景的真实项目素材ID。同一人物的多个角度或效果图合在一个元素；不同人物、不同地点分别建元素。没有图时为空数组。" },
    shotNos: { type: "array", items: { type: "integer", minimum: 1, maximum: 120 }, maxItems: 120, uniqueItems: true,
      description: "此元素实际出现的镜头序号。plan_save内按本次新方案，canvas_save按当前方案；不要把所有素材套用到所有镜头。" },
  },
  required: ["type", "name", "description", "assetIds", "shotNos"],
  additionalProperties: false,
};

export const canvasElementsSchema = { type: "array", items: canvasElementSchema, minItems: 1, maxItems: 100 };
