import { mkdir, readFile, rm } from "node:fs/promises";
import path from "node:path";
import { Kernel, parseConfig, type ReasoningEffort } from "@local/agent-foundation";
import type { BackendClient } from "./backend-client.js";
import type { HostConfig } from "./config.js";
import type { StepUsage, UnitRequest, UnitResult, UnitStatus } from "./contracts.js";
import type { StreamGuard } from "./stream-guard.js";
import { businessIntegration } from "./tools.js";

/**
 * 一次有界 Agent 交互对应一个独立 SDK 实例与临时 dataDir。
 * 终态顺序：读取公开事件得到 usage 与最终回复 → close → 整体回收目录 → 回传结果（后端此后才发布）。
 */
export class UnitRunner {
  private readonly active = new Map<string, { kernel: Kernel; runId: string | null }>();

  constructor(
    private readonly config: HostConfig,
    private readonly backend: BackendClient,
    private readonly guard: StreamGuard,
    private readonly onTrace: (unitId: string, trace: string) => void = () => undefined,
  ) {}

  isActive(unitId: string): boolean {
    return this.active.has(unitId);
  }

  activeCount(): number {
    return this.active.size;
  }

  cancel(unitId: string): boolean {
    const entry = this.active.get(unitId);
    if (!entry?.runId) return false;
    entry.kernel.cancel(entry.runId);
    return true;
  }

  async run(req: UnitRequest): Promise<void> {
    if (!/^[A-Za-z0-9_-]{8,64}$/.test(req.unitId)) throw new Error("非法单元标识");
    const dir = path.join(this.config.unitsRoot, req.unitId);
    let status: UnitStatus = "failed";
    let finalText = "";
    let usages: StepUsage[] = [];
    let error: string | null = null;
    let sdkRunId: string | null = null;
    let kernel: Kernel | null = null;
    // 真实模型经本机转发收齐整段流；开发模拟模型本就在宿主内，不需要
    const guarded = req.route.isDev ? null : this.guard.register(req.route.baseUrl, req.route.apiKey, req.route.adapter);
    try {
      await mkdir(path.join(dir, "workspace"), { recursive: true });
      kernel = new Kernel(this.kernelConfig(req, dir, guarded?.baseUrl ?? req.route.baseUrl), {
        integrations: [businessIntegration(this.backend, req.unitId, req.unitToken, req.tools)],
      });
      this.active.set(req.unitId, { kernel, runId: null });
      await kernel.init();
      const skillIds: string[] = [];
      for (const name of req.skillNames) {
        if (!/^[a-z0-9-]{3,64}$/.test(name)) throw new Error("非法 Skill 名称");
        const source = await readFile(path.join(this.config.skillsDir, `${name}.md`), "utf8");
        skillIds.push(kernel.skills.install(source).id);
      }
      // 规则 Skill 由后端按已采用的规则版本生成，只作风格指引：不得与内置 Skill 重名，也不得声明任何能力
      for (const inline of req.inlineSkills) {
        if (skillIds.includes(inline.name)) throw new Error("规则 Skill 名称冲突");
        const skill = kernel.skills.install(inline.source);
        if (skill.id !== inline.name || skill.capabilities.length > 0) throw new Error("规则 Skill 内容与名称不符");
        skillIds.push(skill.id);
      }
      kernel.agents.put({
        id: "vimix-agent",
        name: "Vimix 创作助手",
        mode: "chat",
        routeId: "main",
        instructions: req.instructions,
        skillIds,
        toolAllowlist: [...req.tools, "skill_load", "skill_resource_read"],
        maxSteps: req.maxSteps,
        memoryNamespace: "vimix-unit",
        ...(isEffort(req.route.reasoningEffort) ? { reasoningEffort: req.route.reasoningEffort } : {}),
      });
      const project = await kernel.createProject("Vimix 有界工作单元");
      const assetIds: string[] = [];
      for (const image of req.images) {
        const asset = await kernel.assets.create(project.id, image.name, Buffer.from(image.base64, "base64"), "upload", image.mimeType);
        assetIds.push(asset.id);
      }
      const session = kernel.createSession(project.id, "chat", "创作", undefined, "vimix-agent");
      kernel.updateSession(session.id, { subagentsEnabled: false });
      const submitted = await kernel.submit(session.id, { text: req.text, assetIds, clientMessageId: req.unitId });
      sdkRunId = submitted.runId;
      this.active.set(req.unitId, { kernel, runId: sdkRunId });
      const run = await kernel.wait(sdkRunId);
      status = normalizeStatus(run.status);
      error = run.error ?? null;
      let trace: string;
      ({ finalText, usages, trace } = collect(kernel, req.unitId, sdkRunId));
      this.onTrace(req.unitId, `skills:${skillIds.join(",")} | ${trace}`);
    } catch (caught) {
      error = caught instanceof Error ? caught.message : "工作单元执行失败";
      if (kernel && sdkRunId) {
        ({ finalText, usages } = collect(kernel, req.unitId, sdkRunId));
      }
    } finally {
      guarded?.release();
      this.active.delete(req.unitId);
      if (kernel) await kernel.close().catch(() => undefined);
    }
    const cleaned = await rm(dir, { recursive: true, force: true, maxRetries: 5, retryDelay: 300 }).then(() => true, () => false);
    const result: UnitResult = { unitId: req.unitId, status, finalText, usages, error: sanitize(error, req.route.apiKey), sdkRunId, cleaned };
    await this.backend.result(result, req.unitToken);
  }

  private kernelConfig(req: UnitRequest, dir: string, baseUrl: string) {
    const route = req.route;
    return parseConfig({
      dataDir: path.join(dir, "sdk"),
      workspaceRoots: [path.join(dir, "workspace")],
      defaultRoutes: { chat: "main", code: "main", office: "main" },
      routes: {
        main: {
          kind: "text",
          adapter: route.adapter,
          model: route.model,
          baseUrl,
          ...(!route.apiKey && route.apiKeyEnv ? { apiKeyEnv: route.apiKeyEnv } : {}),
          acceptsImages: route.acceptsImages,
          reasoning: isEffort(route.reasoningEffort),
          ...(isEffort(route.reasoningEffort) ? { reasoningEffort: route.reasoningEffort } : {}),
          ...(route.supportedReasoningEfforts.length
            ? { supportedReasoningEfforts: route.supportedReasoningEfforts.filter(isEffort) } : {}),
          contextWindow: route.contextWindow,
          maxOutputTokens: route.maxOutputTokens,
          // 整段缓冲后才返回，长输出需要更宽的单次时限；被拦截的断流／过载按 SDK 同路由重试
          timeoutMs: 300_000,
          retry: { maxRetries: 3, initialDelayMs: 2_000, maxDelayMs: 20_000 },
        },
      },
      memory: { enabled: false, autoExtract: false },
      permissions: {
        "memory.write": "deny", exec: "deny", browser: "deny", computer: "deny", mcp: "deny",
        plugin: "deny", node: "deny", media: "deny",
        // 只有本单元注册的业务工具声明 network（回调后端）；Agent 工具白名单限制可用工具
        network: "allow",
      },
    });
  }
}

const EFFORTS: readonly ReasoningEffort[] = ["none", "minimal", "low", "medium", "high", "xhigh", "max"];

function isEffort(value: string | null): value is ReasoningEffort {
  return value !== null && (EFFORTS as readonly string[]).includes(value);
}

function normalizeStatus(status: string): UnitStatus {
  return status === "completed" || status === "cancelled" || status === "interrupted" ? status : "failed";
}

/** 只读取公开事件：每次模型请求的 usage 与最后一条已提交回复。 */
function collect(kernel: Kernel, unitId: string, runId: string): { finalText: string; usages: StepUsage[]; trace: string } {
  const usages: StepUsage[] = [];
  let finalText = "";
  const trace: string[] = [];
  for (const event of kernel.store.replay(runId)) {
    const data = event.data as Record<string, unknown>;
    if (event.type.startsWith("tool.") || event.type.startsWith("approval.") || event.type === "run.status") {
      let name = typeof data.name === "string" ? data.name : typeof data.tool === "string" ? data.tool : "";
      // skill_load 记录加载的是哪个 Skill，便于核对规则 Skill 确实被读取
      const args = data.args as { skillId?: unknown } | undefined;
      if (event.type === "tool.requested" && name === "skill_load" && typeof args?.skillId === "string") {
        name += `(${args.skillId.slice(0, 64)})`;
      }
      const status = typeof data.status === "string" ? data.status : typeof data.reason === "string" ? data.reason : "";
      let detail = "";
      if (event.type === "tool.settled" && data.isError === true) {
        const result = data.result as { content?: { type: string; text?: string }[] } | undefined;
        detail = (result?.content?.find((p) => p.type === "text")?.text ?? "").slice(0, 240);
      }
      trace.push(`${event.type}:${name}:${status}${detail ? ":" + detail : ""}`.slice(0, 300));
    }
    if (event.type === "model-step.completed") {
      const usage = data.usage as Record<string, unknown> | undefined;
      usages.push({
        requestId: `${unitId}:${runId}:step${String(data.step)}`,
        reported: usage?.reported === true,
        input: numberOrNull(usage?.input),
        output: numberOrNull(usage?.output),
        cacheRead: numberOrNull(usage?.cacheRead),
        cacheWrite: numberOrNull(usage?.cacheWrite),
      });
    }
    if (event.type === "assistant.message.committed") {
      const message = data.message as { content?: { type: string; text?: string }[] } | undefined;
      const text = (message?.content ?? []).filter((p) => p.type === "text").map((p) => p.text ?? "").join("");
      if (text.trim()) finalText = text;
    }
  }
  return { finalText, usages, trace: trace.join(" | ") };
}

function numberOrNull(value: unknown): number | null {
  return typeof value === "number" && Number.isFinite(value) ? value : null;
}

/** 错误说明不回传密钥或完整上游响应。 */
function sanitize(error: string | null, apiKey: string | null): string | null {
  if (!error) return null;
  if (apiKey) error = error.split(apiKey).join("[已隐藏]");
  return error.replace(/(sk|key|token)[-_A-Za-z0-9]{8,}/gi, "[已隐藏]").slice(0, 500);
}
