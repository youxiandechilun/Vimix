import { existsSync } from "node:fs";
import { mkdir, readFile, readdir, rm } from "node:fs/promises";
import path from "node:path";
import { Kernel, parseConfig, type BillingProvider, type ReasoningEffort } from "@local/agent-foundation";
import type { BackendClient } from "./backend-client.js";
import type { HostConfig } from "./config.js";
import type { UnitRequest, UnitStatus } from "./contracts.js";
import type { StreamGuard } from "./stream-guard.js";
import { businessIntegration } from "./tools.js";
import { createReceipt, readReceipt, removeUnitContent, saveReceipt, unitDirectory, type UnitReceipt } from "./unit-receipt.js";
import { followRecoveryProgress, recoveryProgressText } from "./unit-recovery-progress.js";
import { followChatStream, type UnitChatStream } from "./unit-chat-stream.js";

/**
 * 一次有界交互对应独立 SDK；原生费用确认后清理正文，结果回执确认后回收目录。
 */
export class UnitRunner {
  private readonly active = new Map<string, { kernel: Kernel | null; runId: string | null }>();
  private recovering = false;
  private readonly streams = new Map<string, UnitChatStream>();

  constructor(
    private readonly config: HostConfig,
    private readonly backend: BackendClient,
    private readonly guard: StreamGuard,
    private readonly onTrace: (unitId: string, trace: string) => void = () => undefined,
  ) {}

  isActive(unitId: string): boolean {
    return this.active.has(unitId) || existsSync(unitDirectory(this.config.unitsRoot, unitId));
  }

  activeCount(): number {
    return this.active.size;
  }

  cancel(unitId: string): boolean {
    const entry = this.active.get(unitId);
    if (!entry?.runId || !entry.kernel) return false;
    this.streams.get(unitId)?.cancel();
    entry.kernel.cancel(entry.runId);
    return true;
  }

  async run(req: UnitRequest): Promise<void> {
    const dir = unitDirectory(this.config.unitsRoot, req.unitId);
    if (this.isActive(req.unitId)) throw new Error("单元正在运行或等待回执");
    this.active.set(req.unitId, { kernel: null, runId: null });
    try {
      await this.execute(req, dir);
    } finally {
      this.active.delete(req.unitId);
    }
  }

  private async execute(req: UnitRequest, dir: string): Promise<void> {
    let status: UnitStatus = "failed";
    let finalText = "";
    let error: string | null = null;
    let sdkRunId: string | null = null;
    let kernel: Kernel | null = null;
    const receipt = createReceipt(req);
    await mkdir(dir, { recursive: true });
    await saveReceipt(dir, receipt);
    // 真实模型经本机转发隔离连接凭据；流式协议及重试均交由 SDK 原生处理。
    const guarded = req.route.isDev ? null : this.guard.register(req.route.baseUrl, req.route.apiKey, req.route.adapter);
    try {
      await mkdir(path.join(dir, "workspace"), { recursive: true });
      kernel = new Kernel(this.kernelConfig(req, dir, guarded?.baseUrl ?? req.route.baseUrl), {
        integrations: [businessIntegration(this.backend, req.unitId, req.unitToken, req.tools,
          { reportProgress: req.purpose !== "CHAT" })],
        billing: this.billing(receipt, () => kernel),
        billingDelivery: { timeoutMs: 10_000, shutdownTimeoutMs: 10_000 },
      });
      // 连接 Key 由代理注入，不在 SDK 路由环境变量中；显式登记到本 Kernel 的原生脱敏域。
      if (req.route.apiKey) kernel.redaction.register(req.route.apiKey);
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
      const project = await kernel.createProject("Vimix 有界工作单元", undefined, { billingAccount: req.billingAccount });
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
      let streamTiming = "";
      const stream = req.purpose === "CHAT" ? followChatStream(kernel.store, sdkRunId,
        (snapshot, signal) => this.backend.chatStream(req.unitId, req.unitToken, snapshot, signal),
        { secrets: [req.route.apiKey ?? "", req.unitToken, this.config.internalToken],
          // 只记录计数和时延，不记录正文、推理、工具参数或凭据。
          timing: value => { streamTiming = ` | chat-stream:${JSON.stringify(value)}`; } }) : null;
      if (stream) this.streams.set(req.unitId, stream);
      const progress = stream ?? followRecoveryProgress(kernel.store, sdkRunId,
        (text, signal) => this.backend.progress(req.unitId, req.unitToken, text, signal));
      const run = await kernel.wait(sdkRunId).finally(() => progress.stop());
      status = normalizeStatus(run.status);
      error = run.error ?? null;
      let trace: string;
      ({ finalText, trace } = collect(kernel, sdkRunId));
      this.onTrace(req.unitId, `skills:${skillIds.join(",")} | ${trace}${streamTiming}`);
    } catch (caught) {
      error = caught instanceof Error ? caught.message : "工作单元执行失败";
      if (kernel && sdkRunId) {
        ({ finalText } = collect(kernel, sdkRunId));
      }
    } finally {
      if (status === "failed" && guarded?.failureCode) error = guarded.failureCode;
      guarded?.release();
      this.active.set(req.unitId, { kernel, runId: null });
      this.streams.delete(req.unitId);
    }
    try {
      receipt.result = { unitId: req.unitId, status, finalText, error: sanitize(error, req.route.apiKey), sdkRunId, cleaned: false };
      await saveReceipt(dir, receipt);
      await this.confirmBilling(kernel, dir, receipt);
    } finally {
      if (kernel) await kernel.close();
    }
    await this.finishReceipt(dir, receipt);
  }

  private billing(receipt: UnitReceipt, current: () => Kernel | null): BillingProvider {
    return {
      authorize: async (charge, signal) => {
        if (charge.account !== receipt.billingAccount) throw new Error("SDK 计费账户不符");
        // 前次请求的账单先送达，后端才能释放它的保守预占。当前授权本身会计入pending。
        const delivery = await current()?.costs.drain();
        if (delivery && (delivery.failed || delivery.active)) throw new Error("前次计费尚未确认");
        await this.backend.authorizeBilling(receipt.unitId, receipt.unitToken, charge, signal);
      },
      record: async (charge, outcome, signal) => {
        if (charge.account !== receipt.billingAccount) throw new Error("SDK 计费账户不符");
        await this.backend.recordBilling(receipt.unitId, receipt.unitToken, charge, outcome, signal);
      },
    };
  }

  private async confirmBilling(kernel: Kernel | null, dir: string, receipt: UnitReceipt): Promise<void> {
    if (kernel) {
      const delivery = await kernel.costs.drain();
      if (delivery.pending || delivery.failed || delivery.active) throw new Error("计费回执待恢复");
    } else if (existsSync(path.join(dir, "sdk"))) {
      throw new Error("SDK 初始化未完成，保留数据等待恢复");
    }
    receipt.billingConfirmed = true;
    await saveReceipt(dir, receipt);
  }

  private async finishReceipt(dir: string, receipt: UnitReceipt): Promise<void> {
    if (!receipt.billingConfirmed || !receipt.result) throw new Error("单元尚未确认计费或结果");
    await removeUnitContent(dir);
    receipt.result = { ...receipt.result, cleaned: true };
    await saveReceipt(dir, receipt);
    await this.backend.result(receipt.result, receipt.unitToken);
    await rm(dir, { recursive: true, force: true, maxRetries: 5, retryDelay: 300 });
  }

  /** 仅恢复账单和终态投递；不初始化集成，不提交模型或业务工具。 */
  async recoverPending(): Promise<void> {
    if (this.recovering) return;
    this.recovering = true;
    try {
      await mkdir(this.config.unitsRoot, { recursive: true });
      const failures: string[] = [];
      for (const entry of await readdir(this.config.unitsRoot, { withFileTypes: true })) {
        if (!entry.isDirectory() || !/^[A-Za-z0-9_-]{8,64}$/.test(entry.name) || this.active.has(entry.name)) continue;
        const dir = unitDirectory(this.config.unitsRoot, entry.name);
        this.active.set(entry.name, { kernel: null, runId: null });
        try {
          const receipt = await readReceipt(dir);
          if (!receipt.result) {
            receipt.result = { unitId: receipt.unitId, status: "interrupted", finalText: "", cleaned: false,
              error: "宿主中断；未重新执行模型或业务工具，费用按实际记录核对", sdkRunId: null };
            await saveReceipt(dir, receipt);
          }
          if (!receipt.billingConfirmed) {
            const kernel = new Kernel(parseConfig({
              dataDir: path.join(dir, "sdk"), workspaceRoots: [path.join(dir, "workspace")],
              routes: { main: { ...receipt.route, kind: "text", baseUrl: "http://127.0.0.1:1" } },
              defaultRoutes: { chat: "main", code: "main", office: "main" },
              memory: { enabled: false, autoExtract: false },
            }), { billing: this.billing(receipt, () => null), billingDelivery: { timeoutMs: 10_000, shutdownTimeoutMs: 10_000 } });
            try {
              await this.confirmBilling(kernel, dir, receipt);
            } finally {
              await kernel.close();
            }
          }
          await this.finishReceipt(dir, receipt);
        } catch {
          failures.push(entry.name);
        } finally {
          this.active.delete(entry.name);
        }
      }
      if (failures.length) throw new Error(`待恢复单元: ${failures.join(", ")}`);
    } finally {
      this.recovering = false;
    }
  }

  private kernelConfig(req: UnitRequest, dir: string, baseUrl: string) {
    const route = req.route;
    return parseConfig({
      dataDir: path.join(dir, "sdk"),
      workspaceRoots: [path.join(dir, "workspace")],
      defaultRoutes: { chat: "main", code: "main", office: "main" },
      // 分析工具包含抽取音轨与转写；SDK 的单元截止时间同时约束工具 HTTP 和模型调用。
      limits: {
        ...(req.purpose === "ANALYSIS" ? { maxRunMs: 20 * 60_000 } : {}),
        modelRecovery: { maxRetries: 3, initialDelayMs: 2_000, maxDelayMs: 20_000, maxElapsedMs: 300_000 },
      },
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
          // 长输出与分析使用较宽的单次时限；SDK 仅在尚无输出的瞬时错误时有界重试。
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

/** 事件只用于展示与诊断；计费唯一来源是 BillingProvider。 */
function collect(kernel: Kernel, runId: string): { finalText: string; trace: string } {
  let finalText = "";
  const trace: string[] = [];
  for (const event of kernel.store.replay(runId)) {
    const data = event.data as Record<string, unknown>;
    const recoveryText = recoveryProgressText(event);
    if (recoveryText) trace.push(`${event.type}:${recoveryText}`);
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
    if (event.type === "assistant.message.committed") {
      const message = data.message as { content?: { type: string; text?: string }[] } | undefined;
      const text = (message?.content ?? []).filter((p) => p.type === "text").map((p) => p.text ?? "").join("");
      if (text.trim()) finalText = text;
    }
  }
  return { finalText, trace: trace.join(" | ") };
}

/** 错误说明不回传密钥或完整上游响应。 */
function sanitize(error: string | null, apiKey: string | null): string | null {
  if (!error) return null;
  if (apiKey) error = error.split(apiKey).join("[已隐藏]");
  return error.replace(/(sk|key|token)[-_A-Za-z0-9]{8,}/gi, "[已隐藏]").slice(0, 500);
}
