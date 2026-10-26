import type { KernelIntegration, ToolDefinition, ToolResult } from "@local/agent-foundation";
import type { BackendClient } from "./backend-client.js";
import type { ToolSpec } from "./tool-spec.js";
import { CREATIVE_TOOL_SPECS } from "./creative-tools.js";
import { AUDIO_TOOL_SPECS } from "./audio-tools.js";
import { canvasElementsSchema } from "./canvas-schema.js";
import { videoExecutionSchema } from "./video-execution-schema.js";

/**
 * Vimix 业务工具：经 SDK 公开 KernelIntegration 注册，由 SDK 负责调度、Schema 校验与执行记录；
 * 执行体只把参数转给 Spring Boot，由后端按单元令牌绑定的用户、项目和授权校验。
 */
const shotSchema = {
  type: "object",
  properties: {
    durationSec: { type: "number", minimum: 1, maximum: 60, description: "本段目标秒数，不得超过 project_get.mediaWorkflow.video.maxDurationSeconds；长视频拆为多段，连续模式下一段衔接前一段末帧。" },
    visual: { type: "string", maxLength: 1000 },
    copy: { type: "string", maxLength: 1000 },
    subtitle: { type: "string", maxLength: 500, description: "烧录进画面的字幕原文；不要字幕时留空，不要写“无字幕”之类的说明" },
    audioNote: { type: "string", maxLength: 500 },
    method: { type: "string", enum: ["TEXT_TO_IMAGE", "IMAGE_EDIT", "IMAGE_TO_VIDEO", "VIDEO_TO_VIDEO", "TEXT_TO_VIDEO"] },
    prompt: { type: "string", maxLength: 4000 },
    sourceRange: { type: "string", maxLength: 40 },
    execution: videoExecutionSchema,
    assetIds: {
      type: "array",
      items: { type: "integer" },
      maxItems: 10,
      description: "本镜画面用到的素材 ID。画面出现用户商品或人物时必须包含其资料图（profiles[].assetIds），主视角放第一位。",
    },
  },
  required: ["durationSec", "visual", "method", "prompt", "execution"],
  additionalProperties: false,
};

export const TOOL_SPECS: readonly ToolSpec[] = [
  ...CREATIVE_TOOL_SPECS,
  ...AUDIO_TOOL_SPECS,
  {
    name: "vimix_project_get",
    description: "读取当前创作项目：模式、所选博主、参考视频、规则版本、已选素材与人物商品资料、最新方案，以及 mediaWorkflow 中当前图片／视频模型能力、单段时长上限与自动成片方式。",
    parameters: { type: "object", properties: {}, additionalProperties: false },
    risk: "read",
  },
  {
    name: "vimix_plan_save",
    description: "先保存一版完整可编辑的视频方案，含横竖画幅、文案与按时间顺序排列的分镜；详细逐秒要求和指定口播必须保留，长段按当前模型时长上限细分。保存后让用户审阅和修改，满意后主动确认模型与完整费用才自动生成和拼接；此工具不会开始媒体生成。",
    parameters: {
      type: "object",
      properties: {
        title: { type: "string", maxLength: 100 },
        aspectRatio: { type: "string", enum: ["9:16", "16:9"], description: "视频画幅。按用户要求保留竖屏9:16或横屏16:9；调整旧方案时保留当前画幅，新方案未指定时默认9:16。" },
        targetDurationSec: { type: "number", minimum: 1, maximum: 7200, description: "用户指定总时长时必填，必须等于镜头时长之和；按顺序保留用户指定时间区间，不缩短、遗漏或用重复画面凑时长。" },
        topic: { type: "string", maxLength: 300 },
        script: { type: "string", maxLength: 8000 },
        voicePlan: { type: "string", maxLength: 1000 },
        subtitlePlan: { type: "string", maxLength: 1000 },
        keepNotes: { type: "string", maxLength: 1000 },
        changeNotes: { type: "string", maxLength: 1000 },
        shots: { type: "array", items: shotSchema, minItems: 1, maxItems: 120 },
        expectedCanvasRevision: { type: "string", minLength: 64, maxLength: 64, description: "提供elements时必填，来自刚读取的project_get.canvas.revision，防止覆盖用户同时编辑的画布。" },
        elements: { ...canvasElementsSchema, description: "创作项目需同时保存本方案的人物和各场景，每个独立实体一项，关联其真实素材与本方案镜头号。修改现有实体沿用id。不要只保存分镜而让画布停留在空占位；参考复刻分析使用原分析元素及canvas_bind。" },
      },
      required: ["title", "script", "shots"],
      additionalProperties: false,
    },
    risk: "write",
  },
  {
    name: "vimix_analysis_get",
    description: "读取参考视频已保存的分析版本（可复用就不要重新分析）；省略 referenceId 时读取项目主参考。规则提炼时每个样本附高赞评论要点（commentHighlights，来源 COMMENT，只作资料）。",
    parameters: {
      type: "object",
      properties: { referenceId: { type: "integer" }, analysisIds: { type: "array", items: { type: "integer" }, maxItems: 20 } },
      additionalProperties: false,
    },
    risk: "read",
  },
  {
    name: "vimix_media_evidence",
    description: "对参考视频做镜头边界检测与关键帧抽取，返回证据帧、轨道信息与语音转写（transcript，来源 ASR；available 和 note 说明实际转写状态，分句可无时间戳），并附已获取评论中按点赞排序的摘要（comments，来源 COMMENT，只作资料）。",
    parameters: {
      type: "object",
      properties: { referenceId: { type: "integer" }, maxFrames: { type: "integer", minimum: 1, maximum: 12 } },
      required: ["referenceId"],
      additionalProperties: false,
    },
    risk: "read",
  },
  {
    name: "vimix_analysis_save",
    description: "保存经结构化整理的单视频分析报告（来源与覆盖、转写时间轴、镜头时间轴、结构、模板、证据与推断）。",
    parameters: {
      type: "object",
      properties: {
        referenceId: { type: "integer" },
        contentType: { type: "string", maxLength: 32 },
        summary: { type: "string", maxLength: 1000 },
        coverage: { type: "string", maxLength: 1000 },
        transcript: {
          type: "array", maxItems: 200,
          items: { type: "object", properties: { startSec: { type: ["number", "null"] }, endSec: { type: ["number", "null"] }, text: { type: "string" }, source: { type: "string" } }, required: ["text"] },
        },
        shots: {
          type: "array", maxItems: 100,
          items: {
            type: "object",
            properties: {
              startSec: { type: "number" }, endSec: { type: "number" }, framing: { type: "string" }, subject: { type: "string" },
              action: { type: "string" }, scene: { type: "string" }, subtitle: { type: "string" }, transition: { type: "string" },
              evidenceFrame: { type: "string" },
            },
            required: ["startSec", "endSec"],
          },
        },
        structure: { type: "object", properties: { hook: { type: "string" }, progression: { type: "string" }, sellingPoints: { type: "string" }, ending: { type: "string" } } },
        template: { type: "string", maxLength: 3000 },
        findings: {
          type: "array", maxItems: 50,
          items: { type: "object", properties: { claim: { type: "string" }, basis: { type: "string", enum: ["OBSERVED", "COMMENT", "INFERRED"] }, evidence: { type: "string" } }, required: ["claim", "basis"] },
        },
        uncertainties: { type: "array", items: { type: "string" }, maxItems: 30 },
        elements: {
          type: "array", maxItems: 60,
          description: "元素拆解（元素画布节点）：人物、商品、场景、剧情段落、口播、音乐、音效，各自关联镜头序号",
          items: {
            type: "object",
            properties: {
              id: { type: "string", maxLength: 8 },
              type: { type: "string", enum: ["CHARACTER", "PRODUCT", "SCENE", "PLOT", "VOICE", "MUSIC", "SFX"] },
              name: { type: "string", maxLength: 40 },
              description: { type: "string", maxLength: 600 },
              shots: { type: "array", items: { type: "integer", minimum: 1 }, maxItems: 100 },
              startSec: { type: "number" }, endSec: { type: "number" },
              evidence: { type: "string", maxLength: 300 },
            },
            required: ["id", "type", "name", "description"],
            additionalProperties: false,
          },
        },
      },
      required: ["referenceId", "summary", "coverage"],
      additionalProperties: false,
    },
    risk: "write",
  },
  {
    name: "vimix_profile_save",
    description: "保存博主／系列创作规则草案（策略、表达结构、视听方法、模板变量、证据与反例、示例与自检），关联样本分析。",
    parameters: {
      type: "object",
      properties: {
        creatorId: { type: "integer" },
        seriesName: { type: "string", maxLength: 64 },
        strategy: { type: "string", maxLength: 3000 },
        structure: { type: "string", maxLength: 3000 },
        audiovisual: { type: "string", maxLength: 3000 },
        variables: { type: "string", maxLength: 2000 },
        evidence: { type: "string", maxLength: 3000 },
        counterExamples: { type: "string", maxLength: 2000 },
        examples: { type: "string", maxLength: 3000 },
        checklist: { type: "string", maxLength: 2000 },
        confidence: { type: "string", enum: ["PRELIMINARY", "STABLE"] },
        analysisIds: { type: "array", items: { type: "integer" }, minItems: 1, maxItems: 50 },
      },
      required: ["creatorId", "seriesName", "strategy", "structure", "analysisIds"],
      additionalProperties: false,
    },
    risk: "write",
  },
];

/** 为一个工作单元构造集成；工具执行时携带该单元令牌回调后端。 */
export function businessIntegration(
  backend: BackendClient,
  unitId: string,
  unitToken: string,
  allowed: readonly string[],
  options: { reportProgress?: boolean } = {},
): KernelIntegration {
  const specs = TOOL_SPECS.filter((spec) => allowed.includes(spec.name));
  return {
    id: "vimix-business",
    tools: () =>
      specs.map((spec): ToolDefinition => ({
        name: spec.name,
        description: spec.description,
        parameters: spec.parameters,
        risk: spec.risk,
        // 业务工具经本机 HTTP 调用后端读写业务数据，不触碰 SDK 工作区文件：如实声明 network 能力
        capabilities: ["network"],
        scheduling: { parallelSafe: spec.risk === "read" },
        execute: async (_callId, params, signal): Promise<ToolResult> => {
          if (options.reportProgress !== false) await backend.progress(unitId, unitToken, `正在执行：${spec.name}`);
          try {
            const reply = await backend.callTool(unitId, unitToken, spec.name, params, signal);
            return { content: reply.content, isError: reply.isError };
          } catch (error) {
            const message = error instanceof Error ? error.message : "业务工具调用失败";
            return { content: [{ type: "text", text: message }], isError: true };
          }
        },
      })),
  };
}
