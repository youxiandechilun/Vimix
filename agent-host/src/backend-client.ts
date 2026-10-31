import type { HostConfig } from "./config.js";
import type { BillingCharge, BillingOutcome } from "@local/agent-foundation";
import type { ChatStreamSnapshot, UnitResult } from "./contracts.js";

/** 宿主回调 Spring Boot 内部接口；业务身份由单元令牌在后端解析，模型参数不能自报身份。 */
export interface ToolReply {
  readonly content: ({ type: "text"; text: string } | { type: "image"; mimeType: string; data: string })[];
  readonly isError: boolean;
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

/** Only documented backend billing codes may become public unit failure codes. */
export class BillingAuthorizationError extends Error {
  constructor(readonly code: "TEXT_BUDGET_EXHAUSTED") { super(code); }
}

export class BackendClient {
  constructor(private readonly config: HostConfig) {}

  async callTool(unitId: string, unitToken: string, tool: string, args: unknown, signal?: AbortSignal): Promise<ToolReply> {
    const response = await this.post(`/internal/agent/units/${encodeURIComponent(unitId)}/tools/${encodeURIComponent(tool)}`,
      unitToken, args ?? {}, signal);
    const data = isRecord(response) ? response.data : undefined;
    if (!isRecord(data) || !Array.isArray(data.content)) {
      return { content: [{ type: "text", text: "业务工具返回格式错误" }], isError: true };
    }
    const content: ToolReply["content"][number][] = [];
    for (const part of data.content) {
      if (!isRecord(part)) continue;
      if (part.type === "text" && typeof part.text === "string") content.push({ type: "text", text: part.text });
      if (part.type === "image" && typeof part.data === "string" && typeof part.mimeType === "string") {
        content.push({ type: "image", mimeType: part.mimeType, data: part.data });
      }
    }
    return { content, isError: data.isError === true };
  }

  async progress(unitId: string, unitToken: string, text: string, signal?: AbortSignal): Promise<void> {
    await this.post(`/internal/agent/units/${encodeURIComponent(unitId)}/events`, unitToken, { type: "progress", text },
      signal ?? AbortSignal.timeout(5_000))
      .catch(() => undefined);
  }

  async heartbeat(unitId: string, unitToken: string, signal: AbortSignal): Promise<void> {
    await this.post(`/internal/agent/units/${encodeURIComponent(unitId)}/heartbeat`, unitToken, {}, signal);
  }

  async result(result: UnitResult, unitToken: string): Promise<void> {
    await this.post(`/internal/agent/units/${encodeURIComponent(result.unitId)}/result`, unitToken, result,
      AbortSignal.timeout(10_000));
  }

  async chatStream(unitId: string, unitToken: string, snapshot: ChatStreamSnapshot, signal: AbortSignal): Promise<void> {
    await this.post(`/internal/agent/units/${encodeURIComponent(unitId)}/chat-stream`, unitToken, snapshot, signal);
  }

  async authorizeBilling(unitId: string, unitToken: string, charge: BillingCharge, signal?: AbortSignal): Promise<void> {
    const response = await this.post(`/internal/agent/units/${encodeURIComponent(unitId)}/billing/authorize`,
      unitToken, charge, billingSignal(signal));
    const data = isRecord(response) ? response.data : undefined;
    if (!isRecord(data) || typeof data.allowed !== "boolean") throw new Error("计费授权响应格式错误");
    if (!data.allowed) {
      if (data.code === "TEXT_BUDGET_EXHAUSTED") throw new BillingAuthorizationError(data.code);
      throw new Error(typeof data.reason === "string" ? data.reason : "额度不足");
    }
  }

  async recordBilling(unitId: string, unitToken: string, charge: BillingCharge, outcome: BillingOutcome, signal?: AbortSignal): Promise<void> {
    await this.post(`/internal/agent/units/${encodeURIComponent(unitId)}/billing/record`,
      unitToken, { charge, outcome }, billingSignal(signal));
  }

  private async post(pathname: string, unitToken: string, body: unknown, signal?: AbortSignal): Promise<unknown> {
    const response = await fetch(this.config.backendUrl + pathname, {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        "X-Internal-Token": this.config.internalToken,
        "X-Unit-Token": unitToken,
      },
      body: JSON.stringify(body),
      // SDK 工具信号已包含单元截止时间及用户取消；保留该预算，避免长转写被再次截成 120 秒。
      signal: signal ?? AbortSignal.timeout(120_000),
    });
    const text = await response.text();
    const parsed: unknown = text ? JSON.parse(text) : null;
    if (!response.ok) {
      const message = isRecord(parsed) && typeof parsed.message === "string" ? parsed.message : `HTTP ${response.status}`;
      throw new Error(message);
    }
    return parsed;
  }
}

function billingSignal(signal?: AbortSignal): AbortSignal {
  const timeout = AbortSignal.timeout(10_000);
  return signal ? AbortSignal.any([signal, timeout]) : timeout;
}
