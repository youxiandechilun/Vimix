import { existsSync } from "node:fs";
import { mkdir, open, readFile, readdir, rm } from "node:fs/promises";
import path from "node:path";
import { Kernel, parseConfig, type BillingProvider, type ReasoningEffort } from "@local/agent-foundation";
import { BillingAuthorizationError, type BackendClient } from "./backend-client.js";
import type { HostConfig } from "./config.js";
import { UNIT_ID_PATTERN, type UnitRequest, type UnitStatus } from "./contracts.js";
import type { StreamGuard } from "./stream-guard.js";
import { businessIntegration } from "./tools.js";
import { createReceipt, readReceipt, removeUnitContent, saveReceipt, unitDirectory, type UnitReceipt } from "./unit-receipt.js";
import { followRecoveryProgress } from "./unit-recovery-progress.js";
import { collectUnitOutput } from "./unit-output.js";
import { followChatStream, type UnitChatStream } from "./unit-chat-stream.js";
import { followUpstreamTiming } from "./unit-upstream-timing.js";
import { unitFailureDiagnostic } from "./unit-failure-diagnostic.js";
import { followStudioProgress } from "./unit-studio-progress.js";
import { followUnitHeartbeat } from "./unit-heartbeat.js";

export interface UnitRecoveryState {
  readonly unitId: string;
  readonly state: "RUNNING" | "DELIVERY_PENDING" | "DELIVERED" | "STOPPED" | "UNAVAILABLE";
  /** Missing local data is not proof that an upstream request was never sent. */
  readonly executionEnded: boolean;
  readonly billingConfirmed: boolean;
}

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

  async recoveryState(unitId: string): Promise<UnitRecoveryState> {
    const dir = unitDirectory(this.config.unitsRoot, unitId);
    const running = (): UnitRecoveryState => ({ unitId, state: "RUNNING", executionEnded: false, billingConfirmed: false });
    if (this.active.has(unitId)) return running();
    if (existsSync(path.join(dir, "stopped.json"))) return { unitId, state: "STOPPED", executionEnded: true, billingConfirmed: false };
    try {
      const receipt = await readReceipt(dir);
      if (this.active.has(unitId)) return running();
      return { unitId, state: "DELIVERY_PENDING", executionEnded: true, billingConfirmed: receipt.billingConfirmed };
    } catch {
      return { unitId, state: "UNAVAILABLE", executionEnded: false, billingConfirmed: false };
    }
  }

  /** Reconcile the original receipt only; this never submits a model or business tool. */
  async recoverUnit(unitId: string): Promise<UnitRecoveryState> {
    const dir = unitDirectory(this.config.unitsRoot, unitId);
    if (this.active.has(unitId) || !existsSync(dir) || existsSync(path.join(dir, "stopped.json"))) return this.recoveryState(unitId);
    this.active.set(unitId, { kernel: null, runId: null });
    try {
      await this.recoverReceipt(dir);
      return { unitId, state: "DELIVERED", executionEnded: true, billingConfirmed: true };
    } catch {
      // The retained receipt remains available for the next reconciliation.
    } finally {
      this.active.delete(unitId);
    }
    return this.recoveryState(unitId);
  }

  /** A durable local fence for an explicitly stopped, unavailable original unit. */
  async stopWaiting(unitId: string): Promise<UnitRecoveryState> {
    const dir = unitDirectory(this.config.unitsRoot, unitId);
    if (this.active.has(unitId) || existsSync(path.join(dir, "stopped.json"))) return this.recoveryState(unitId);
    this.active.set(unitId, { kernel: null, runId: null });
    try {
      let receipt: UnitReceipt | null = null;
      try { receipt = await readReceipt(dir); } catch { /* A valid receipt is recovered instead of abandoned. */ }
      if (receipt) return { unitId, state: "DELIVERY_PENDING", executionEnded: true, billingConfirmed: receipt.billingConfirmed };
      await mkdir(dir, { recursive: true });
      const marker = await open(path.join(dir, "stopped.json"), "wx", 0o600);
      try {
        await marker.writeFile(JSON.stringify({ version: 1, unitId, stoppedAt: new Date().toISOString() }));
        await marker.sync();
      } finally { await marker.close(); }
      return { unitId, state: "STOPPED", executionEnded: true, billingConfirmed: false };
    } finally { this.active.delete(unitId); }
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
    let billingAuthorizationFailed = false;
    let billingAuthorizationCode: BillingAuthorizationError["code"] | null = null;
    const uncertainCharges = new Set<string>();
    const receipt = createReceipt(req);
    await mkdir(dir, { recursive: true });
    await saveReceipt(dir, receipt);
    const heartbeat = followUnitHeartbeat(signal => this.backend.heartbeat(req.unitId, req.unitToken, signal));
    // 真实模型经本机转发隔离连接凭据；流式协议及重试均交由 SDK 原生处理。
    const guarded = req.route.isDev ? null : this.guard.register(req.route.baseUrl, req.route.apiKey, req.route.adapter,
      req.purpose === "STUDIO" ? { idleTimeoutMs: 120_000 } : {});
    // Connection and SDK recovery phases share one serial sink. Timed-out
    // queued events are skipped, and all progress drains before the terminal.
    let progressQueue = Promise.resolve();
    const reportProgress = (text: string, signal: AbortSignal): Promise<void> => {
      const next = progressQueue.then(async () => { if (!signal.aborted) await this.backend.progress(req.unitId, req.unitToken, text, signal); });
      progressQueue = next.catch(() => undefined); return next;
    };
    const studioProgress = guarded && req.purpose === "STUDIO" ? followStudioProgress(() => guarded.timing, reportProgress) : null;
    const liveTiming = guarded ? followUpstreamTiming(() => guarded.timing,
      value => this.onTrace(req.unitId, value)) : null;
    try {
      await mkdir(path.join(dir, "workspace"), { recursive: true });
      kernel = new Kernel(this.kernelConfig(req, dir, guarded?.baseUrl ?? req.route.baseUrl), {
        integrations: [businessIntegration(this.backend, req.unitId, req.unitToken, req.tools,
          { reportProgress: req.purpose !== "CHAT" })],
        billing: this.billing(receipt, () => kernel, (chargeId, outcome) => {
          if (outcome === "unknown") uncertainCharges.add(chargeId); else uncertainCharges.delete(chargeId);
        }, failure => {
          billingAuthorizationFailed = true;
          if (failure instanceof BillingAuthorizationError) billingAuthorizationCode = failure.code;
        }),
        billingDelivery: { timeoutMs: 10_000, shutdownTimeoutMs: 10_000 },
      });
      // 连接 Key 由代理注入，不在 SDK 路由环境变量中；显式登记到本 Kernel 的原生脱敏域。
      if (req.route.apiKey) kernel.redaction.register(req.route.apiKey);
      this.active.set(req.unitId, { kernel, runId: null });
      await kernel.init();
      const skillIds: string[] = [];
      const preloadedSkills: { id: string; origin: "builtin" | "adopted-rule"; sha256: string }[] = [];
      for (const name of req.skillNames) {
        if (!/^[a-z0-9-]{3,64}$/.test(name)) throw new Error("非法 Skill 名称");
        const source = await readFile(path.join(this.config.skillsDir, `${name}.md`), "utf8");
        const skill = kernel.skills.install(source);
        skillIds.push(skill.id);
        preloadedSkills.push({ id: skill.id, origin: "builtin", sha256: skill.sha256 });
      }
      // 规则 Skill 由后端按已采用的规则版本生成，只作风格指引：不得与内置 Skill 重名，也不得声明任何能力
      for (const inline of req.inlineSkills) {
        if (skillIds.includes(inline.name)) throw new Error("规则 Skill 名称冲突");
        const skill = kernel.skills.install(inline.source);
        if (skill.id !== inline.name || skill.capabilities.length > 0) throw new Error("规则 Skill 内容与名称不符");
        skillIds.push(skill.id);
        preloadedSkills.push({ id: skill.id, origin: "adopted-rule", sha256: skill.sha256 });
      }
      kernel.agents.put({
        id: "vimix-agent",
        name: "Vimix 创作助手",
        mode: "chat",
        routeId: "main",
        instructions: req.purpose === "CHAT" && preloadedSkills.length
          ? req.instructions + "\n\n宿主已通过原生Skill安装与校验，本轮系统消息的<skill id=… hash=…>区域已完整预载以下全部Skill正文。"
            + "builtin来源是内置业务Skill，adopted-rule来源是后端提供的已采用规则版本；id与sha256来自本次原生安装结果。"
            + "已采用规则只指导风格，不提供新的事实，不扩大工具、预算或生成权限。"
            + "以下仅列来源索引，完整正文由原生SDK按skillIds附入，无需重复传送：\n"
            + JSON.stringify(preloadedSkills)
            + "\n本轮以上Skill已完整加载，不需要再调用skill_load读取相同内容；直接按已附项目资料执行本轮任务。"
          : req.instructions,
        skillIds,
        // CHAT 的全部选定正文已经由原生SDK附入；不再开放重复全文读取，避免空耗一轮模型。
        toolAllowlist: req.outputSchema ? [] : [...(req.purpose === "CHAT" ? req.tools.filter(name => name !== "skill_load") : req.tools),
          ...(req.purpose === "CHAT" ? [] : ["skill_load"]),
          ...(req.tools.includes("vimix_story_plan_save") ? [] : ["skill_resource_read"])],
        maxSteps: req.tools.includes("vimix_story_plan_save") ? Math.min(req.maxSteps, 6) : req.maxSteps,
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
      const submitted = await kernel.submit(session.id, { text: req.text, assetIds, clientMessageId: req.unitId,
        ...(req.outputSchema ? { outputSchema: req.outputSchema } : {}) });
      sdkRunId = submitted.runId;
      this.active.set(req.unitId, { kernel, runId: sdkRunId });
      let streamTiming = "";
      const stream = req.purpose === "CHAT" ? followChatStream(kernel.store, sdkRunId,
        (snapshot, signal) => this.backend.chatStream(req.unitId, req.unitToken, snapshot, signal),
        { secrets: [req.route.apiKey ?? "", req.unitToken, this.config.internalToken],
          planTools: req.tools.filter(name => name === "vimix_plan_save" || name === "vimix_plan_save_batch"),
          // 只记录计数和时延，不记录正文、推理、工具参数或凭据。
          timing: value => { streamTiming = ` | chat-stream:${JSON.stringify(value)}`; } }) : null;
      if (stream) this.streams.set(req.unitId, stream);
      const progress = stream ?? followRecoveryProgress(kernel.store, sdkRunId,
        reportProgress);
      let observedStatus: UnitStatus | undefined;
      const run = await kernel.wait(sdkRunId).then(value => {
        observedStatus = normalizeStatus(value.status); return value;
      }).finally(() => stream ? stream.stop(observedStatus) : progress.stop());
      status = normalizeStatus(run.status);
      error = run.error ?? null;
      let trace: string;
      ({ finalText, trace } = collectUnitOutput(kernel.store, sdkRunId));
      if (req.outputSchema) {
        // The native output tool has validated and persisted this object. Public
        // assistant text is commentary, never an alternative structured result.
        finalText = "";
        if (status === "completed") {
          if (run.output && typeof run.output === "object" && !Array.isArray(run.output)) finalText = JSON.stringify(run.output);
          else { status = "failed"; error = "STUDIO_STRUCTURED_RESULT_MISSING"; }
        }
      }
      this.onTrace(req.unitId, `skills:${skillIds.join(",")} | ${trace}${streamTiming}`);
    } catch (caught) {
      error = caught instanceof Error ? caught.message : "工作单元执行失败";
      if (kernel && sdkRunId) {
        if (!req.outputSchema) ({ finalText } = collectUnitOutput(kernel.store, sdkRunId));
      }
    } finally {
      await heartbeat.stop();
      await studioProgress?.stop();
      liveTiming?.stop();
      // A recovery may fail authorization before issuing another HTTP request.
      // The preceding request's transport code must not replace that terminal error.
      if (status === "failed" && billingAuthorizationCode) error = billingAuthorizationCode;
      else if (status === "failed" && !billingAuthorizationFailed && guarded?.failureCode) error = guarded.failureCode;
      // 传输诊断也覆盖初始化/运行异常；只有数字和固定状态，不含请求或响应内容。
      if (guarded) {
        try { this.onTrace(req.unitId, `upstream-timing:${JSON.stringify(guarded.timing)}`); }
        catch { /* 诊断失败不改变运行、账单或结果。 */ }
      }
      guarded?.release();
      this.active.set(req.unitId, { kernel, runId: null });
      this.streams.delete(req.unitId);
    }
    try {
      receipt.result = { unitId: req.unitId, status, finalText, error: sanitize(error, req.route.apiKey), sdkRunId, cleaned: false };
      await saveReceipt(dir, receipt);
      await this.confirmBilling(kernel, dir, receipt);
      if (status !== "completed") this.onTrace(req.unitId, `unit-failure:${JSON.stringify({ ...unitFailureDiagnostic(status, error), uncertainBillingCalls: uncertainCharges.size })}`);
      if (req.purpose === "ANALYSIS" && status === "failed" && uncertainCharges.size > 0 && !billingAuthorizationCode) {
        receipt.result = { ...receipt.result, error: "UPSTREAM_USAGE_UNCONFIRMED" };
        await saveReceipt(dir, receipt);
      }
    } finally {
      if (kernel) await kernel.close();
    }
    await this.finishReceipt(dir, receipt);
  }

  private billing(receipt: UnitReceipt, current: () => Kernel | null, onOutcome?: (chargeId: string, status: string) => void,
    onAuthorizationFailure?: (error: unknown) => void): BillingProvider {
    return {
      authorize: async (charge, signal) => {
        try {
          if (charge.account !== receipt.billingAccount) throw new Error("SDK 计费账户不符");
          // 前次请求的账单先送达，后端才能释放它的保守预占。当前授权本身会计入pending。
          const delivery = await current()?.costs.drain();
          if (delivery && (delivery.failed || delivery.active)) throw new Error("前次计费尚未确认");
          await this.backend.authorizeBilling(receipt.unitId, receipt.unitToken, charge, signal);
        } catch (error) {
          onAuthorizationFailure?.(error);
          throw error;
        }
      },
      record: async (charge, outcome, signal) => {
        if (charge.account !== receipt.billingAccount) throw new Error("SDK 计费账户不符");
        await this.backend.recordBilling(receipt.unitId, receipt.unitToken, charge, outcome, signal);
        onOutcome?.(charge.id, outcome.status);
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

  private async recoverReceipt(dir: string): Promise<void> {
    const receipt = await readReceipt(dir);
    if (!receipt.result) {
      receipt.result = { unitId: receipt.unitId, status: "interrupted", finalText: "", cleaned: false,
        error: "宿主中断；已保留原任务与实际用量，可从已保存内容继续", sdkRunId: null };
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
  }

  /** 仅恢复账单和终态投递；不初始化集成，不提交模型或业务工具。 */
  async recoverPending(): Promise<void> {
    if (this.recovering) return;
    this.recovering = true;
    try {
      await mkdir(this.config.unitsRoot, { recursive: true });
      const failures: string[] = [];
      for (const entry of await readdir(this.config.unitsRoot, { withFileTypes: true })) {
        if (!entry.isDirectory() || !UNIT_ID_PATTERN.test(entry.name) || entry.name.trim() !== entry.name || this.active.has(entry.name)
          || existsSync(path.join(unitDirectory(this.config.unitsRoot, entry.name), "stopped.json"))) continue;
        try {
          const result = await this.recoverUnit(entry.name);
          if (result.state !== "DELIVERED" && result.state !== "RUNNING") failures.push(entry.name);
        } catch {
          failures.push(entry.name);
        }
      }
      if (failures.length) throw new Error(`待恢复单元: ${failures.join(", ")}`);
    } finally {
      this.recovering = false;
    }
  }

  private kernelConfig(req: UnitRequest, dir: string, baseUrl: string) {
    const route = req.route;
    const quickPlan = req.purpose === "CHAT" && req.tools.includes("vimix_story_plan_save");
    return parseConfig({
      dataDir: path.join(dir, "sdk"),
      workspaceRoots: [path.join(dir, "workspace")],
      defaultRoutes: { chat: "main", code: "main", office: "main" },
      // The backend's dedicated plan workflow omits the legacy whole-plan tool.
      // It needs time for all durable batches; ordinary chat keeps the SDK default.
      limits: {
        ...(quickPlan ? { maxRunMs: 5 * 60_000 } : req.purpose === "CHAT" && req.tools.includes("vimix_plan_save_batch") && !req.tools.includes("vimix_plan_save")
          ? { maxRunMs: 45 * 60_000 }
          : req.purpose === "ANALYSIS" ? { maxRunMs: 20 * 60_000 } : req.purpose === "STUDIO" ? { maxRunMs: 12 * 60_000 } : {}),
        // Recover only the interrupted model step from committed SDK context.
        // Every real retry is separately authorized; completed tools are retained.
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
          maxOutputTokens: quickPlan ? Math.min(route.maxOutputTokens, 6000) : route.maxOutputTokens,
          // 长输出与分析使用较宽的单次时限；SDK 仅在尚无输出的瞬时错误时有界重试。
          // Studio has a separate byte-idle bound; do not cut an active result
          // at five minutes and regenerate its already delivered partial JSON.
          timeoutMs: req.purpose === "STUDIO" ? 600_000 : 300_000,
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

/** 错误说明不回传密钥或完整上游响应。 */
function sanitize(error: string | null, apiKey: string | null): string | null {
  if (!error) return null;
  if (apiKey) error = error.split(apiKey).join("[已隐藏]");
  return error.replace(/(sk|key|token)[-_A-Za-z0-9]{8,}/gi, "[已隐藏]").slice(0, 500);
}
