import type { ServerResponse } from "node:http";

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
  let depth = 0, quoted = false, escaped = false, end = text.length;
  for (let i = start; i < text.length; i++) {
    const char = text[i];
    if (quoted) {
      if (escaped) escaped = false;
      else if (char === "\\") escaped = true;
      else if (char === '"') quoted = false;
    } else if (char === '"') quoted = true;
    else if (char === "{") depth++;
    else if (char === "}" && --depth === 0) { end = i + 1; break; }
  }
  try {
    const value: unknown = JSON.parse(text.slice(start, end));
    return value && typeof value === "object" && !Array.isArray(value) ? (value as Record<string, unknown>) : null;
  } catch {
    return null;
  }
}

type StudioRecord = Record<string, unknown>;
const studioRecord = (value: unknown): StudioRecord => value && typeof value === "object" && !Array.isArray(value) ? value as StudioRecord : {};
const studioRows = (value: unknown): StudioRecord[] => Array.isArray(value) ? value.map(studioRecord) : [];
const studioNames = (value: unknown): string[] => Array.isArray(value) ? value.filter((name): name is string => typeof name === "string") : [];
// Match the compatible result validator's spoken capacity, without changing source bytes.
function studioSpeechTicks(text: string): number {
  const count = [...text.replace(/[\s\p{P}\p{S}]/gu, "")].length;
  return Math.max(1, Math.ceil((count / 4.2 + 0.3) * 10 - 1e-8));
}

/** Deterministic development data only. Preserve exact source ranges and authoring scope;
 * unsupported input yields no partial candidate rather than claiming a successful plan. */
function studioStoryboards(input: StudioRecord, warnings: string[]): StudioRecord {
  const operation = input.operation;
  const supported = ["STORYBOARD", "STORYBOARD_SPLIT", "STORYBOARD_DETAIL", "STORYBOARD_REFINE", "STORYBOARD_REGENERATE"];
  const unavailable = (message: string): StudioRecord => ({ shots: [], warnings: [...warnings, `开发模拟未生成候选：${message}`] });
  if (typeof operation !== "string" || !supported.includes(operation)) return unavailable("当前操作尚无模拟实现。");
  const context = studioRecord(input.compatibility);
  const limits = [input.maxShotDurationSeconds, context.maxShotDurationSeconds]
    .filter((value): value is number => typeof value === "number" && Number.isFinite(value) && value > 0);
  const cap = Math.floor(Math.min(30, ...limits));
  if (cap < 1) return unavailable("模型时长上限不足一秒。");
  const beats = studioRows(input.beats);
  if (!beats.length || beats.some(beat => typeof beat.id !== "string" || typeof beat.text !== "string" || !beat.text))
    return unavailable("缺少完整的已识别原文段落。");
  const assets = studioRows(input.assets);
  const knownCharacters = new Set(assets.filter(asset => asset.kind === "character").map(asset => asset.name));
  const narrator = /^(旁白|画外音|解说|VO|V\.O\.)$/i;
  const characters = (beat: StudioRecord): string[] => [...new Set([
    ...studioNames(beat.characters), ...(typeof beat.speaker === "string" && !narrator.test(beat.speaker) ? [beat.speaker] : []),
  ])].filter(name => !narrator.test(name) && (!knownCharacters.size || knownCharacters.has(name)));
  const scene = (beat: StudioRecord): string => {
    if (typeof beat.sceneName === "string" && beat.sceneName) return beat.sceneName;
    const known = assets.find(asset => asset.kind === "scene" && typeof asset.name === "string");
    return typeof known?.name === "string" ? known.name : "未指定场景";
  };
  const splitsSurrogate = (text: string, offset: number): boolean => offset > 0 && offset < text.length
    && /[\uD800-\uDBFF]/.test(text[offset - 1] as string) && /[\uDC00-\uDFFF]/.test(text[offset] as string);
  const base = (beat: StudioRecord, index: number, text: string): StudioRecord => ({
    title: `开发模拟镜头 ${index + 1}`, scene: scene(beat),
    visual: `（开发模拟，请人工完善画面）${text.slice(0, 900)}`,
    characters: characters(beat),
    props: assets.filter(asset => asset.kind === "prop" && typeof asset.name === "string" && text.includes(asset.name)).map(asset => asset.name),
    ...(beat.characterLooks && typeof beat.characterLooks === "object" ? { characterLooks: beat.characterLooks } : {}),
    ...(context.stage === "PLAN" || operation === "STORYBOARD_SPLIT" ? {} : { shotSize: "中景", camera: "固定镜头", cameraPosition: "平视" }),
    startState: "（开发模拟）按原文建立起始状态", endState: "（开发模拟）按原文保留结束状态", transition: "rebuild",
  });
  const targets = studioRows(input.targetShots);
  if (operation === "STORYBOARD_DETAIL" || operation === "STORYBOARD_REFINE") {
    if (!targets.length || targets.length > 300) return unavailable("缺少明确的待处理镜头范围。");
    const byId = new Map(beats.map(beat => [beat.id, beat]));
    const shots: StudioRecord[] = [];
    for (const target of targets) {
      const timeline = studioRows(target.timeline);
      const duration = target.durationSeconds;
      if (typeof target.id !== "string" || !Number.isInteger(duration) || (duration as number) < 1 || (duration as number) > cap || !timeline.length)
        return unavailable("目标镜长或时间轴不能满足当前模型上限，请先重新拆镜。");
      let endTime = 0;
      const sources: StudioRecord[] = [];
      let excerpt = "";
      for (const part of timeline) {
        const beat = byId.get(part.sourceBeatId);
        const start = part.sourceStart, end = part.sourceEnd, beginTime = part.startSeconds, finishTime = part.endSeconds;
        if (!beat || typeof beat.text !== "string" || !Number.isInteger(start) || !Number.isInteger(end)
          || (start as number) < 0 || (end as number) > beat.text.length || (end as number) < (start as number)
          || splitsSurrogate(beat.text, start as number) || splitsSurrogate(beat.text, end as number)
          || typeof beginTime !== "number" || typeof finishTime !== "number" || beginTime !== endTime || finishTime <= beginTime || finishTime > (duration as number))
          return unavailable("目标原文范围或时间轴无效，未改写已有镜头。");
        const text = beat.text.slice(start as number, end as number);
        if (beat.kind === "dialogue" && studioSpeechTicks(text) > Math.round((finishTime - beginTime) * 10))
          return unavailable("目标对白超出原镜时间容量，模拟器不会压缩或删改台词。");
        if (!text && !(beat.kind === "action" && part.actionContinuation === true && end === beat.text.length))
          return unavailable("目标空原文范围不是明确的动作续镜。");
        sources.push({ beatId: beat.id, start, end, startSeconds: beginTime, endSeconds: finishTime });
        excerpt += text; endTime = finishTime;
      }
      if (endTime !== duration) return unavailable("目标时间轴未覆盖完整镜长。");
      const first = byId.get(timeline[0]?.sourceBeatId) as StudioRecord;
      const shot = base(first, shots.length, excerpt);
      // Development DETAIL/REFINE deliberately preserve existing author text and associations.
      for (const field of ["title", "visual", "shotSize", "camera", "cameraPosition", "characters", "characterLooks", "startState", "endState", "transition"])
        if (target[field] !== undefined && target[field] !== "") shot[field] = target[field];
      if (typeof target.sceneName === "string" && target.sceneName) shot.scene = target.sceneName;
      const manualIds = studioNames(target.linkedAssetIds);
      if (manualIds.length) shot.props = assets.filter(asset => asset.kind === "prop" && manualIds.includes(String(asset.id))).map(asset => asset.name);
      shots.push({ ...shot, id: target.id, durationSeconds: duration, sources });
    }
    return { shots, warnings };
  }
  const shots: StudioRecord[] = [];
  for (const beat of beats) {
    const text = beat.text as string;
    let start = 0;
    while (start < text.length) {
      let end = text.length;
      if (beat.kind === "dialogue") {
        end = start;
        // Iterate code points while reporting UTF-16 offsets, never split a surrogate pair.
        for (const point of text.slice(start)) {
          const next = end + point.length;
          if (studioSpeechTicks(text.slice(start, next)) > cap * 10) break;
          end = next;
        }
        if (end === start) return unavailable("单字对白也不能满足模型时间容量。");
      }
      const excerpt = text.slice(start, end);
      const duration = beat.kind === "dialogue" ? Math.max(1, Math.ceil(studioSpeechTicks(excerpt) / 10)) : Math.min(cap, 3);
      if (shots.length >= 300) return unavailable("按真实时长拆分后超过300镜，未返回截断稿。");
      shots.push({ ...base(beat, shots.length, excerpt), durationSeconds: duration,
        sources: [{ beatId: beat.id, start, end, startSeconds: 0, endSeconds: duration }] });
      start = end;
    }
  }
  return { shots, warnings };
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

  if (purpose === "STUDIO") {
    const input = tryJson(userText) ?? {};
    if (input.operation === "SCRIPT_CREATE" || input.operation === "SCRIPT_RECOMMEND") throw new Error("开发模拟模型不创作剧本，请选择真实文字模型；未提供固定示例或伪造创作结果。");
    const script = typeof input.script === "string" ? input.script : "";
    const warnings = ["开发模拟：仅用于验证任务、费用与结构回填，不代表真实模型的剧本理解或画面质量。"];
    if (input.operation === "ASSETS") {
      const assets: { kind: string; name: string; description: string; sourceText: string }[] = [];
      const add = (kind: string, name: string, description: string): void => {
        if (name && script.includes(name) && !assets.some(asset => asset.kind === kind && asset.name === name))
          assets.push({ kind, name, description: `（开发模拟）${description}`, sourceText: name });
      };
      for (const raw of Array.isArray(input.assets) ? input.assets : []) {
        if (!raw || typeof raw !== "object") continue;
        const asset = raw as { kind?: unknown; name?: unknown; description?: unknown };
        if (typeof asset.kind === "string" && ["character", "scene", "prop"].includes(asset.kind) && typeof asset.name === "string")
          add(asset.kind, asset.name, typeof asset.description === "string" ? asset.description : "外观未说明，请人工补全。");
      }
      for (const line of script.split(/\r?\n/)) {
        const scene = /^\s*[【\[]?场景[：:]([^】\]\n]+)[】\]]?\s*$/.exec(line);
        if (scene?.[1]) add("scene", scene[1].trim(), "场景空间与光照请按原文补充。");
        const speaker = /^\s*([^：:\n]{1,24})[：:]/.exec(line);
        if (speaker?.[1] && !scene && !/旁白|画外音|场景/.test(speaker[1])) add("character", speaker[1].trim(), "原文未说明的年龄、外观与服装不做推断。");
      }
      return { text: JSON.stringify({ assets: assets.slice(0, 100), warnings }) };
    }
    return { text: JSON.stringify(studioStoryboards(input, warnings)) };
  }

  if (purpose === "ANALYSIS") {
    const referenceId = Number(marker(system, "参考视频ID") ?? "0");
    const evidencePages = toolResults.map(tryJson).filter((item): item is Record<string, unknown> => item !== null && Array.isArray(item.shots));
    const latestPage = studioRecord(evidencePages.at(-1)?.page);
    if (!done("vimix_media_evidence") && tools.has("vimix_media_evidence")) {
      return { call: { name: "vimix_media_evidence", args: { referenceId, maxFrames: 24, startShot: 1 } } };
    }
    if (latestPage.hasMore === true && Number(latestPage.nextStartShot) > 0 && tools.has("vimix_media_evidence")) {
      return { call: { name: "vimix_media_evidence", args: { referenceId, maxFrames: 24, startShot: Number(latestPage.nextStartShot) } } };
    }
    if (!done("vimix_analysis_save") && tools.has("vimix_analysis_save")) {
      const evidence = evidencePages[0] ?? {};
      const cuts = Array.isArray(evidence.shots) ? (evidence.shots as { startSec: number; endSec: number }[]) : [];
      const sampled = new Set(evidencePages.flatMap(page => studioRows(page.frames).map(frame => Number(frame.shotIndex))));
      return {
        call: {
          name: "vimix_analysis_save",
          args: {
            referenceId,
            contentType: "口播／生活方式",
            summary: "（开发模拟）开场提问引入，中段展示细节，结尾互动收束。",
            coverage: `（开发模拟）镜头时间轴 ${cuts.length} 段，已读取 ${sampled.size} 镜证据帧；描述是模拟数据，非真实画面识别。实际转写由服务端保留。`,
            transcript: [],
            shots: cuts.map((c, i) => ({ startSec: c.startSec, endSec: c.endSec,
              framing: sampled.has(i + 1) ? "（开发模拟）中景" : null,
              subject: sampled.has(i + 1) ? "（开发模拟）人物" : null,
              action: sampled.has(i + 1) ? "（开发模拟）人物站立" : null,
              scene: sampled.has(i + 1) ? "（开发模拟）室内" : null,
              evidenceFrame: sampled.has(i + 1) ? `frame-${i + 1}` : null })),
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
    const creator = marker(system, "博主ID");
    const creatorId = creator === null ? null : Number(creator);
    const series = marker(system, "规则名称") ?? marker(system, "系列") ?? "默认系列";
    const ids = (marker(system, "分析ID") ?? "").split(",").map((v) => Number(v)).filter((v) => v > 0);
    if (!done("vimix_analysis_get") && tools.has("vimix_analysis_get")) {
      return { call: { name: "vimix_analysis_get", args: { analysisIds: ids } } };
    }
    if (!done("vimix_profile_save") && tools.has("vimix_profile_save")) {
      return {
        call: {
          name: "vimix_profile_save",
          args: {
            creatorId, seriesName: series, analysisIds: ids, confidence: creatorId !== null && ids.length >= 3 ? "STABLE" : "PRELIMINARY",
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
  if (wantsPlan && tools.has("vimix_plan_save_batch") && !tools.has("vimix_plan_save"))
    return { text: "（开发模拟）当前模拟器不支持长视频分批编排，未保存方案；请选择可用的真实文字模型。" };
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

export async function handleDevSimulator(res: ServerResponse, body: unknown): Promise<void> {
  const request = (body ?? {}) as { model?: string; messages?: ChatMessage[]; tools?: { function?: { name?: string } }[] };
  const messages = Array.isArray(request.messages) ? request.messages : [];
  const system = messages.filter((m) => m.role === "system").map((m) => textOf(m.content)).join("\n");
  const purpose = marker(system, "单元用途") ?? "CHAT";
  const tools = new Set((request.tools ?? []).map((t) => t.function?.name ?? "").filter(Boolean));
  const decision = decide(purpose, system, messages, tools);
  if (purpose === "STUDIO" && tools.has("submit_result") && decision.text) {
    // Development fixtures use the same native structured-output protocol as production.
    decision.call = { name: "submit_result", args: JSON.parse(decision.text) as Record<string, unknown> };
    delete decision.text;
  }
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
