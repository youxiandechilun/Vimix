import type { KernelIntegration, ToolDefinition, ToolResult } from "@local/agent-foundation";
import type { BackendClient } from "./backend-client.js";
import type { ToolSpec } from "./tool-spec.js";
import { CREATIVE_TOOL_SPECS } from "./creative-tools.js";
import { AUDIO_TOOL_SPECS } from "./audio-tools.js";
import { canvasElementsSchema } from "./canvas-schema.js";
import { videoExecutionSchema } from "./video-execution-schema.js";
import { STORY_PLAN_TOOL } from "./story-plan-tool.js";

/**
 * Vimix 业务工具：经 SDK 公开 KernelIntegration 注册，由 SDK 负责调度、Schema 校验与执行记录；
 * 执行体只把参数转给 Spring Boot，由后端按单元令牌绑定的用户、项目和授权校验。
 */
const shotSchema = {
  type: "object",
  properties: {
    durationSec: { type: "number", minimum: 1, maximum: 60, description: "本段目标秒数，不得超过 project_get.mediaWorkflow.video.maxDurationSeconds；长视频拆为多段，连续模式下一段衔接前一段末帧。" },
    visual: { type: "string", maxLength: 1000, description: "供方案阅读的画面与情节摘要；完整0秒静态画面放execution.firstFramePrompt，连续动作过程放prompt，不用摘要替代执行细节。" },
    copy: { type: "string", maxLength: 1000 },
    subtitle: { type: "string", maxLength: 500, description: "烧录进画面的字幕原文；不要字幕时留空，不要写“无字幕”之类的说明" },
    audioNote: { type: "string", maxLength: 500 },
    method: { type: "string", enum: ["TEXT_TO_IMAGE", "IMAGE_EDIT", "IMAGE_TO_VIDEO", "VIDEO_TO_VIDEO", "TEXT_TO_VIDEO"] },
    prompt: { type: "string", maxLength: 4000, description: "本段视频的完整动态指令：按先后写清谁对谁/何物做什么、方向路径、接触及完成状态，复杂动作给镜内时间阶段；写具体运镜或固定机位、全程构图与连续性、必要环境变化/动作音效。图生视频以首帧已见内容为准，简要锚定身份与空间关系后重点写变化，不重复整段静态外观。保留用户动作与停顿，不用电影感/流畅等泛词代替动作，不杜撰未确认服饰、天气或剧情；对白原句及时码放speech。" },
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
  STORY_PLAN_TOOL,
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
    name: "vimix_plan_save_batch",
    description: "分批持久保存长视频方案，每批最多12镜。超过12镜必须用本工具连续提交，不一次输出整片大JSON。首批startShot=1并填写title、targetDurationSec等全案信息；之后只传startShot、shots、finalBatch。每批成功即保存真实草稿；最后一批finalBatch=true才校验整片并发布可编辑方案。未完成的批次不是可生成方案。",
    parameters: {
      type: "object",
      properties: {
        startShot: { type: "integer", minimum: 1, maximum: 120, description: "首次为1，之后严格用上次nextStartShot；相同内容重试沿用原startShot，不重复追加。" },
        resumeFromUnitId: { type: "string", minLength: 8, maxLength: 64, description: "仅新一轮继续同一未变方案时，使用project_context.planDraftResume.unitId，startShot用其nextStartShot。服务端验证同用户/项目、原任务已结束及画布未变后复制旧批次，保留旧稿；后续批次省略。不能恢复运行或未知任务。" },
        finalBatch: { type: "boolean", description: "仅全片最后一批为true，校验总时长与首批targetDurationSec一致后发布。" },
        title: { type: "string", maxLength: 100, description: "首批必填；后续省略，不改变冻结元数据。" },
        targetDurationSec: { type: "number", minimum: 1, maximum: 7200, description: "首批必填的完整目标秒数，保留全片时长；后续省略，不能把本批时长当整片目标。" },
        aspectRatio: { type: "string", enum: ["9:16", "16:9"] },
        topic: { type: "string", maxLength: 300 },
        script: { type: "string", maxLength: 8000, description: "可省略，由所有分镜copy／speech原句按顺序组成，不必重抄全片台词。" },
        voicePlan: { type: "string", maxLength: 1000 }, subtitlePlan: { type: "string", maxLength: 1000 },
        keepNotes: { type: "string", maxLength: 1000 }, changeNotes: { type: "string", maxLength: 1000 },
        expectedCanvasRevision: { type: "string", minLength: 64, maxLength: 64 }, elements: canvasElementsSchema,
        shots: { type: "array", minItems: 1, maxItems: 12, items: {
          ...shotSchema,
          properties: {
            ...shotSchema.properties,
            visual: { ...shotSchema.properties.visual, description: "可省略，由execution.firstFramePrompt派生供方案阅读的摘要；完整首帧细节仍保存在execution.firstFramePrompt，不为缩短摘要而删去主体、空间、光线和构图。" },
            copy: { type: "string", maxLength: 1000, description: "可省略，由execution.speech的text逐字顺序拼接。无口播留空。" },
            audioNote: { type: "string", maxLength: 500, description: "可省略，由speech来源和时码生成；特殊音效明确填写。" },
            method: { ...shotSchema.properties.method, description: "可省略，默认IMAGE_TO_VIDEO。" },
          },
          required: ["durationSec", "prompt", "execution"],
        } },
      },
      required: ["startShot", "shots", "finalBatch"], additionalProperties: false,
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
    description: "按真实切镜连续分页抽取镜内多时点证据，每批最多24张真实帧：起点、中点、终点，长镜补充四分位；首批返回完整ASR与已获取评论。严格按page.nextStartShot读取下一批，不能按帧数推算镜头号。frames含稳定label、shotIndex和真实atSec；比较实际可见变化，离散帧不保证完整连续动作、转场或声音。",
    parameters: {
      type: "object",
      properties: {
        referenceId: { type: "integer" },
        maxFrames: { type: "integer", minimum: 1, maximum: 24, description: "本批连续镜头数，默认24；不是整条视频的均匀抽样数。" },
        startShot: { type: "integer", minimum: 1, description: "从1开始的真实镜头序号；首批省略或填1，后续使用page.nextStartShot。" },
      },
      required: ["referenceId"],
      additionalProperties: false,
    },
    risk: "read",
  },
  {
    name: "vimix_analysis_save",
    description: "保存有真实逐镜证据的完整分析：保留全部切镜时间，每个已查看镜头填写景别、主体、可见动作/静态状态和真实evidenceFrame；未取帧镜头不得填写视觉判断。服务端核对帧归属与时间并注入实际覆盖和转写，不能只保存时间或台词。",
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
          type: "array", maxItems: 500,
          items: {
            type: "object",
            properties: {
              startSec: { type: "number" }, endSec: { type: "number" }, framing: { type: "string" }, subject: { type: "string" },
              action: { type: "string", description: "可见动作或静态状态；不能把ASR叙述当作画面已发生的动作。" },
              scene: { type: "string" }, subtitle: { type: "string", description: "仅填写证据帧中实际可读的画面文字；ASR原话不抄作画面字幕。" },
              transition: { type: "string", description: "仅有单帧时不能判断真实转场，留空并在不确定项中说明。" },
              evidenceFrame: { type: "string", description: "本镜头实际返回的稳定帧label；不得引用别的镜头或猜测帧时刻。" },
            },
            required: ["startSec", "endSec"],
          },
        },
        structure: { type: "object", properties: {
          hook: { type: "string", description: "用具体时间和台词/帧说明前3至5秒的注意力触发、给观众的承诺及其如何兑现。" },
          progression: { type: "string", description: "按叙事功能分段写时间范围、发生的证据事件、信息增量和节奏转折，不以物理切镜代替段落。" },
          sellingPoints: { type: "string", description: "证据支持的表达机制、身份/资源优势及可迁移与不可迁移条件；观众心理须标为推断。" },
          ending: { type: "string", description: "结尾怎样回应开头、完成情绪/信息回收及互动动机；没有实际CTA则如实写无。" },
        } },
        template: { type: "string", maxLength: 6000, description: "可执行的复用步骤：固定机制、可替换变量、时间/节奏、适用条件、失败边界和自检；单视频规律标初步，不照搬原作者资源和身份。" },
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
      required: ["referenceId", "summary", "coverage", "shots", "structure", "template", "findings", "uncertainties"],
      additionalProperties: false,
    },
    risk: "write",
  },
  {
    name: "vimix_profile_save",
    description: "保存博主／系列或独立参考视频的创作规则草案，关联本次授权样本分析；独立视频不填creatorId。",
    parameters: {
      type: "object",
      properties: {
        creatorId: { type: ["integer", "null"] },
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
      required: ["seriesName", "strategy", "structure", "analysisIds"],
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
