import type { IncomingMessage, ServerResponse } from "node:http";

/**
 * 本机开发模拟模型（仅 local 环境）：实现 OpenAI Chat Completions 流式协议，供 SDK 原生 provider 调用。
 * 按单元用途脚本化地发起业务工具调用并返回带“开发模拟”标记的内容和可核对 usage。不冒充真实模型。
 */
type ChatMessage = { role: string; content?: unknown; tool_calls?: unknown; tool_call_id?: string };
type ToolCall = { name: string; args: Record<string, unknown> };

function textOf(content: unknown): string {
  if (typeof content === "string") return content;
  if (Array.isArray(content)) {
    return content.map((p) => (p && typeof p === "object" && "text" in p ? String((p as { text: unknown }).text) : "")).join("");
  }
  return "";
}

function marker(system: string, name: string): string | null {
  const match = new RegExp(`${name}：([^\\n]+)`).exec(system);
  return match?.[1]?.trim() ?? null;
}

function tryJson(text: string): Record<string, unknown> | null {
  const start = text.indexOf("{");
  if (start < 0) return null;
  try {
    const value: unknown = JSON.parse(text.slice(start));
    return value && typeof value === "object" && !Array.isArray(value) ? (value as Record<string, unknown>) : null;
  } catch {
    return null;
  }
}

function planFrom(userText: string, project: Record<string, unknown> | null): Record<string, unknown> {
  const subject = userText.replace(/[，。！？,.!?]/g, " ").trim().slice(0, 40) || "新作品";
  const assets = Array.isArray(project?.assets) ? (project.assets as { id?: number; name?: string }[]) : [];
  const assetIds = assets.map((a) => a.id).filter((id): id is number => typeof id === "number").slice(0, 3);
  const creator = typeof project?.creatorName === "string" ? project.creatorName : "参考博主";
  const method = assetIds.length ? "IMAGE_TO_VIDEO" : "TEXT_TO_VIDEO";
  const shots = [
    ["开场钩子：人物看向镜头抛出问题，近景，暖色自然光", "你是不是也遇到过这种情况？", 3],
    ["产品／主体特写：缓慢推近，突出质感与细节", "先看这个细节，真的很关键。", 4],
    ["使用演示：中景跟拍真实使用过程，节奏轻快", "用起来是这样的，简单两步就够了。", 5],
    ["结尾互动：人物微笑总结并引导评论", "你更喜欢哪一种？评论区告诉我。", 3],
  ] as const;
  const canvas = project?.canvas as { source?: string; revision?: string; elements?: { element?: { id?: string; type?: string; name?: string } }[] } | undefined;
  const plot = canvas?.elements?.find(view => view.element?.type === "PLOT" && view.element.id?.startsWith("CE"));
  return {
    title: `${subject.slice(0, 20)}（开发模拟方案）`,
    topic: subject,
    script: shots.map((s) => s[1]).join("\n"),
    voicePlan: "口播使用用户自录音频；未提供时保留字幕表达。（开发模拟）",
    subtitlePlan: "每镜底部白色字幕，关键词加粗。",
    keepNotes: `保留${creator}的开场提问与快节奏切换。`,
    changeNotes: "主体与卖点替换为用户素材与事实说明。",
    ...(canvas?.source === "CREATION" ? {
      expectedCanvasRevision: canvas.revision,
      elements: [{ ...(plot?.element?.id ? { id: plot.element.id } : {}), type: "PLOT", name: "开发模拟剧情",
        description: `（开发模拟，未识别真实图片）${subject}`, assetIds: [], shotNos: [1, 2, 3, 4] }],
    } : {}),
    shots: shots.map(([visual, copy, sec], i) => ({
      durationSec: sec,
      visual,
      copy,
      subtitle: copy,
      audioNote: i === 0 ? "轻快背景音乐渐入" : "保持背景音乐",
      method,
      prompt: `${visual}；主题：${subject}；竖屏 9:16`,
      assetIds,
      execution: { transition: "REBUILD", scene: "开发模拟场景", camera: "开发模拟机位", firstFramePrompt: visual,
        continuity: { type: "DIRECT", fromScene: "开发模拟场景", toScene: "开发模拟场景", cause: visual, result: visual },
        startState: "开发模拟起始状态", endState: "开发模拟结束状态", motionRequired: false,
        speech: [{speaker: "开发模拟角色",text: copy,startMs: 0,endMs: sec*1000,source: "NATIVE",kind: "DIALOGUE"}], effects: [],
        acceptance: ["开发模拟数据，不代表真实动作/身份验收"] },
    })),
  };
}

function decide(purpose: string, system: string, messages: ChatMessage[], tools: Set<string>): { text?: string; call?: ToolCall } {
  // 工具结果中的图片会被 SDK 以紧随其后的 user 消息转交（Chat Completions 的 tool 消息不能携带图片），
  // 这类消息属于同一轮工具往返，不算新的用户输入。
  const isToolFollowUp = (m: ChatMessage, i: number): boolean => m.role === "user" && i > 0
    && (messages[i - 1]?.role === "tool" || isToolFollowUp(messages[i - 1] as ChatMessage, i - 1));
  const turnIndex = messages.reduce((found, m, i) => (m.role === "user" && !isToolFollowUp(m, i) ? i : found), -1);
  const lastUser = turnIndex >= 0 ? messages[turnIndex] : undefined;
  const userText = textOf(lastUser?.content);
  const afterUser = messages.slice(turnIndex + 1);
  const toolResults = afterUser.filter((m) => m.role === "tool").map((m) => textOf(m.content));
  const done = (name: string) => afterUser.some((m) => m.role === "assistant" && JSON.stringify(m.tool_calls ?? "").includes(name));

  if (purpose === "ANALYSIS") {
    const referenceId = Number(marker(system, "参考视频ID") ?? "0");
    if (!done("vimix_media_evidence") && tools.has("vimix_media_evidence")) {
      return { call: { name: "vimix_media_evidence", args: { referenceId, maxFrames: 6 } } };
    }
    if (!done("vimix_analysis_save") && tools.has("vimix_analysis_save")) {
      const evidence = tryJson(toolResults[0] ?? "") ?? {};
      const cuts = Array.isArray(evidence.shots) ? (evidence.shots as { startSec: number; endSec: number }[]) : [];
      return {
        call: {
          name: "vimix_analysis_save",
          args: {
            referenceId,
            contentType: "口播／生活方式",
            summary: "（开发模拟）开场提问引入，中段展示细节，结尾互动收束。",
            coverage: `已分析镜头 ${cuts.length} 段；未接入转写与音频解释能力，口播与音乐判断为未分析。`,
            transcript: [],
            shots: cuts.slice(0, 20).map((c, i) => ({ startSec: c.startSec, endSec: c.endSec, framing: i === 0 ? "近景" : "中景", subject: "人物", action: "面向镜头讲述", evidenceFrame: `frame-${i + 1}` })),
            structure: { hook: "开场直接抛出问题", progression: "细节特写推进", sellingPoints: "以真实使用呈现", ending: "引导评论互动" },
            template: "【钩子提问】→【细节特写】→【使用演示】→【互动收尾】，主体与卖点可替换。",
            findings: [{ claim: "开场 3 秒内出现人物正脸", basis: "OBSERVED", evidence: "frame-1" }, { claim: "节奏偏快", basis: "INFERRED", evidence: "镜头平均时长" }],
            uncertainties: ["未分析背景音乐"],
            elements: [
              { id: "P1", type: "CHARACTER", name: "出镜博主", description: "（开发模拟）年轻女性，浅色上衣，面向镜头讲述", shots: cuts.map((_, i) => i + 1).slice(0, 3), evidence: "frame-1" },
              { id: "G1", type: "PRODUCT", name: "主推商品", description: "（开发模拟）手持展示的护肤品瓶", shots: [Math.min(2, Math.max(1, cuts.length))], evidence: "frame-2" },
              { id: "S1", type: "SCENE", name: "居家窗边", description: "（开发模拟）明亮客厅窗边，自然光", shots: cuts.map((_, i) => i + 1), evidence: "frame-1" },
              { id: "B1", type: "PLOT", name: "钩子提问", description: "（开发模拟）开场抛出痛点问题", shots: [1], startSec: 0, endSec: cuts[0]?.endSec ?? 3 },
              { id: "B2", type: "PLOT", name: "展示与收尾", description: "（开发模拟）展示细节并引导评论", shots: cuts.map((_, i) => i + 1).slice(1), startSec: cuts[0]?.endSec ?? 3, endSec: cuts.at(-1)?.endSec ?? 10 },
              { id: "M1", type: "MUSIC", name: "背景音乐", description: "（开发模拟，推断）轻快背景音乐", shots: cuts.map((_, i) => i + 1), evidence: "INFERRED" },
            ],
          },
        },
      };
    }
    return { text: "（开发模拟结果）已保存这条视频的分析版本：识别镜头边界并整理结构与可复用模板；转写与音频解释未接入，已标为未分析。" };
  }

  if (purpose === "DISTILL") {
    const creatorId = Number(marker(system, "博主ID") ?? "0");
    const series = marker(system, "系列") ?? "默认系列";
    const ids = (marker(system, "分析ID") ?? "").split(",").map((v) => Number(v)).filter((v) => v > 0);
    if (!done("vimix_analysis_get") && tools.has("vimix_analysis_get")) {
      return { call: { name: "vimix_analysis_get", args: { analysisIds: ids } } };
    }
    if (!done("vimix_profile_save") && tools.has("vimix_profile_save")) {
      return {
        call: {
          name: "vimix_profile_save",
          args: {
            creatorId, seriesName: series, analysisIds: ids, confidence: ids.length >= 3 ? "STABLE" : "PRELIMINARY",
            strategy: "（开发模拟）面向日常护理人群，以真实体验切入。", structure: "提问开场 → 细节 → 演示 → 互动",
            audiovisual: "近景为主、自然光、快切 3—5 秒一镜", variables: "主题、主体、卖点事实、场景",
            evidence: `样本分析 ${ids.length} 条`, counterExamples: "样本不足时不视为稳定习惯",
            examples: "换成早餐店探店：提问“你吃过这家吗？”→招牌菜特写→试吃→评论互动", checklist: "核对商品事实来自用户资料；保留节奏",
          },
        },
      };
    }
    return { text: "（开发模拟结果）已根据所选样本整理该系列的创作规则草案，请在规则页确认后采用。" };
  }

  const wantsPlan = /方案|分镜|脚本|视频|做一条|准备|复刻|生成|拍/.test(userText);
  if (wantsPlan && tools.has("vimix_plan_save")) {
    if (!done("vimix_project_get") && tools.has("vimix_project_get")) {
      return { call: { name: "vimix_project_get", args: {} } };
    }
    if (!done("vimix_plan_save")) {
      return { call: { name: "vimix_plan_save", args: planFrom(userText, tryJson(toolResults[0] ?? "")) } };
    }
    return { text: "（开发模拟结果）文案与分镜已准备好，共 4 个镜头。可以点“查看方案”修改，确认后再开始生成。" };
  }
  return { text: `（开发模拟结果）收到：「${userText.slice(0, 60)}」。需要我准备拍摄方案时，直接告诉我主题或卖点即可。` };
}

function sse(res: ServerResponse, payload: unknown): void {
  res.write(`data: ${JSON.stringify(payload)}\n\n`);
}

export async function handleDevSimulator(req: IncomingMessage, res: ServerResponse, body: unknown): Promise<void> {
  const request = (body ?? {}) as { model?: string; messages?: ChatMessage[]; tools?: { function?: { name?: string } }[] };
  const messages = Array.isArray(request.messages) ? request.messages : [];
  const system = messages.filter((m) => m.role === "system").map((m) => textOf(m.content)).join("\n");
  const purpose = marker(system, "单元用途") ?? "CHAT";
  const tools = new Set((request.tools ?? []).map((t) => t.function?.name ?? "").filter(Boolean));
  const decision = decide(purpose, system, messages, tools);
  const promptChars = messages.reduce((n, m) => n + textOf(m.content).length + JSON.stringify(m.tool_calls ?? "").length, 0);
  const prompt = Math.max(1, Math.ceil(promptChars / 2));
  const hasToolTurn = messages.some((m) => m.role === "tool");
  const cached = hasToolTurn ? Math.floor(prompt * 0.6) : 0;
  const id = `devsim-${Date.now()}`;
  res.writeHead(200, { "Content-Type": "text/event-stream", "Cache-Control": "no-cache", Connection: "keep-alive" });
  let completion: number;
  if (decision.call) {
    const args = JSON.stringify(decision.call.args);
    completion = Math.ceil(args.length / 2);
    sse(res, { id, object: "chat.completion.chunk", model: request.model, choices: [{ index: 0, delta: { role: "assistant", tool_calls: [{ index: 0, id: `call_${Date.now()}`, type: "function", function: { name: decision.call.name, arguments: args } }] }, finish_reason: null }] });
    sse(res, { id, object: "chat.completion.chunk", model: request.model, choices: [{ index: 0, delta: {}, finish_reason: "tool_calls" }] });
  } else {
    const text = decision.text ?? "";
    completion = Math.ceil(text.length / 2);
    for (let i = 0; i < text.length; i += 24) {
      sse(res, { id, object: "chat.completion.chunk", model: request.model, choices: [{ index: 0, delta: { content: text.slice(i, i + 24) }, finish_reason: null }] });
      await new Promise((resolve) => setTimeout(resolve, 15));
    }
    sse(res, { id, object: "chat.completion.chunk", model: request.model, choices: [{ index: 0, delta: {}, finish_reason: "stop" }] });
  }
  sse(res, { id, object: "chat.completion.chunk", model: request.model, choices: [], usage: { prompt_tokens: prompt, completion_tokens: completion, total_tokens: prompt + completion, prompt_tokens_details: { cached_tokens: cached } } });
  res.write("data: [DONE]\n\n");
  res.end();
}
