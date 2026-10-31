/** 生成段只包含一个连续机位；切镜/换景在段之间发生，确定时点效果交给本地后期。 */
export const videoExecutionSchema = {
  type: "object",
  properties: {
    transition: { type: "string", enum: ["REBUILD", "CONTINUE"], description: "首帧策略：同场动作或同轴实际行进可用CONTINUE；新素材或抵达后换机位用REBUILD。REBUILD不代表允许人物瞬移；叙事依据另外保存在continuity。" },
    scene: { type: "string", minLength: 1, maxLength: 160 },
    camera: { type: "string", minLength: 1, maxLength: 160, description: "本镜景别、机位高度/角度及固定或具体运镜；明确需要保持可见的主体与动作范围，与首帧构图一致。" },
    firstFramePrompt: { type: "string", minLength: 1, maxLength: 2000, description: "完整描述本镜0秒静态画面：按已确认设定/所绑定参考保持主体身份和外观，明确各人物的起始姿态、朝向/视线、左右及前后层次、道具位置、环境、已知光线方向/明暗、景别机位与画幅内构图。为后续动作留可见空间，不把结尾姿态、动作过程或多机位写成首帧。不凭未查看的参考编造服饰、颜色、布景；参考已提供的外观用身份及参考分工定位，勿重复堆词。" },
    startState: { type: "string", minLength: 1, maxLength: 600, description: "开始姿态、运动方向与速度、空间关系；CONTINUE必须接上段endState。" },
    endState: { type: "string", minLength: 1, maxLength: 600, description: "本段结束时到达的姿态/动作阶段，关键事件在镜末前至少0.2秒完成，不把碰撞放在截断端点。" },
    motionRequired: { type: "boolean" },
    continuity: { type: "object", description: "通用叙事衔接：人物换地点先拍行进与抵达，再切新地点；首帧策略不能代替移动。前镜toScene与后镜fromScene使用相同的画布场景名。", properties: {
      type: { type: "string", enum: ["DIRECT", "TRAVEL", "CUT"], description: "DIRECT同地点连续动作；TRAVEL实际行进；CUT已抵达后换机位或明确时间跳跃/蒙太奇。" },
      fromScene: { type: "string", minLength: 1, maxLength: 160 },
      toScene: { type: "string", minLength: 1, maxLength: 160 },
      route: { type: "string", maxLength: 600, description: "TRAVEL必填：出发处→可见连接路径→抵达处。首帧在出发处，视频实际走过路径，不能首帧已在终点。" },
      cause: { type: "string", maxLength: 600, description: "本镜动作起因，必须承接前镜实际发生的事。" },
      result: { type: "string", maxLength: 600, description: "画面必须交付的动作结果；胜负/受伤/交接等不能只有结果姿态而缺关键动作。" },
      cutReason: { type: "string", maxLength: 600, description: "CUT必填：已抵达后的换机位、明确时间跳跃或蒙太奇依据；正常切换场景不能作为瞬移理由。" },
    }, required: ["type", "fromScene", "toScene", "cause", "result"], additionalProperties: false },
    speech: { type: "array", maxItems: 8, description: "只填写真正需要说出的话。用户只要画面、音效或字幕时用空数组，copy留空，不把字幕当作口播。", items: { type: "object", properties: {
      speaker: { type: "string", minLength: 1, maxLength: 80 },
      voice: { type: "string", maxLength: 80, description: "独立配音音色ID；未指定可先用alloy，用户在方案中可改；同一角色保持同一音色。" },
      speed: { type: "number", minimum: 0.25, maximum: 4, description: "独立配音语速，默认1。时段短时适当加快，不能截掉原句。" },
      text: { type: "string", minLength: 1, maxLength: 1000 },
      startMs: { type: "integer", minimum: 0 }, endMs: { type: "integer", minimum: 1 },
      source: { type: "string", enum: ["SYNTHESIZED", "NATIVE"], description: "旁白NARRATION、画外人物OFFSCREEN_DIALOGUE优先SYNTHESIZED；画内人物DIALOGUE必须NATIVE，让视频同时生成声音与口型。当前未接入音频驱动口型，禁止无声张嘴再叠独立配音冒充同步对白。独立配音时视频仅生成环境声和动作音效。" },
      kind: { type: "string", enum: ["NARRATION", "DIALOGUE", "OFFSCREEN_DIALOGUE"], description: "NARRATION为解说旁白；DIALOGUE为画内人物说话；OFFSCREEN_DIALOGUE为不出镜的画外人物声音，无需画内口型。" },
    }, required: ["speaker", "text", "startMs", "endMs", "source", "kind"], additionalProperties: false } },
    effects: { type: "array", maxItems: 16, items: { type: "object", properties: {
      type: { type: "string", enum: ["MONOCHROME"] }, startMs: { type: "integer", minimum: 0 }, endMs: { type: "integer", minimum: 1 },
    }, required: ["type", "startMs", "endMs"], additionalProperties: false } },
    acceptance: { type: "array", minItems: 1, maxItems: 12, items: { type: "string", minLength: 1, maxLength: 300 }, description: "可通过实际帧验证的具体动作/身份/边界要求，不写空泛质量描述。" },
  },
  required: ["transition", "scene", "camera", "firstFramePrompt", "startState", "endState", "motionRequired", "continuity", "speech", "effects", "acceptance"],
  additionalProperties: false,
} as const;
