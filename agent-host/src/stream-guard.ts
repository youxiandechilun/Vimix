import { randomBytes } from "node:crypto";
import type { IncomingMessage, ServerResponse } from "node:http";
import { modelFetch } from "./direct-fetch.js";

/** 只描述传输失败；成功响应的协议、终态与 usage 全部由 SDK 原生解析。 */
export type UpstreamFailureCode = "UPSTREAM_RESPONSE_INTERRUPTED" | "UPSTREAM_UNAVAILABLE"
  | "UPSTREAM_RATE_LIMITED" | "UPSTREAM_AUTH_FAILED";

interface Upstream {
  readonly baseUrl: string;
  readonly apiKey: string | null;
  readonly adapter: string;
  sequence: number;
  failureCode: UpstreamFailureCode | null;
}

export interface RegisteredUpstream {
  readonly baseUrl: string;
  /** 仅最后一次请求的受控诊断，后续请求开始或成功后不沿用旧错误。 */
  readonly failureCode: UpstreamFailureCode | null;
  release(): void;
}

const MAX_BODY = 32 * 1024 * 1024;
const PASS_HEADERS = ["authorization", "content-type", "accept", "x-api-key", "anthropic-version", "anthropic-beta"];

/** 单元凭据隔离与流式透传：不缓存、检查或改写成功响应，也不替 SDK 重试。 */
export class StreamGuard {
  private readonly upstreams = new Map<string, Upstream>();

  constructor(private readonly port: number, private readonly log: (message: string) => void = () => undefined) {}

  register(upstreamBaseUrl: string, apiKey: string | null = null, adapter = "openai-completions"): RegisteredUpstream {
    const token = randomBytes(18).toString("base64url");
    const upstream: Upstream = { baseUrl: upstreamBaseUrl.replace(/\/+$/, ""), apiKey, adapter, sequence: 0, failureCode: null };
    this.upstreams.set(token, upstream);
    return {
      baseUrl: `http://127.0.0.1:${this.port}/guard/${token}`,
      get failureCode() { return upstream.failureCode; },
      release: () => { this.upstreams.delete(token); },
    };
  }

  matches(pathname: string): boolean {
    return pathname.startsWith("/guard/");
  }

  async handle(req: IncomingMessage, res: ServerResponse): Promise<void> {
    const match = /^\/guard\/([A-Za-z0-9_-]+)(\/.*)$/.exec(new URL(req.url ?? "/", "http://127.0.0.1").pathname);
    const upstream = match ? this.upstreams.get(match[1] ?? "") : undefined;
    if (!match || !upstream || req.method !== "POST") return reply(res, 404, "未登记的上游");
    const sequence = ++upstream.sequence;
    upstream.failureCode = null;
    const recordFailure = (code: UpstreamFailureCode): void => {
      if (sequence === upstream.sequence) upstream.failureCode = code;
      this.log(`stream-guard ${code}`);
    };
    const abort = new AbortController();
    const cancelUpstream = (): void => { if (!res.writableEnded) abort.abort(); };
    res.once("close", cancelUpstream);
    res.once("error", cancelUpstream);
    req.once("aborted", cancelUpstream);
    try {
      let body: Buffer;
      try {
        body = await readBody(req);
      } catch {
        if (!abort.signal.aborted) reply(res, 413, "请求体不可用或超过大小限制");
        return;
      }
      const headers: Record<string, string> = {};
      for (const name of PASS_HEADERS) {
        const value = req.headers[name];
        if (typeof value === "string") headers[name] = value;
      }
      if (upstream.apiKey) {
        delete headers.authorization;
        delete headers["x-api-key"];
        if (upstream.adapter === "anthropic-messages") headers["x-api-key"] = upstream.apiKey;
        else headers.authorization = `Bearer ${upstream.apiKey}`;
      }
      const requestPath = match[2] ?? "/";
      const suffix = upstream.baseUrl.endsWith("/v1") && requestPath.startsWith("/v1/") ? requestPath.slice(3) : requestPath;
      let response: Response;
      try {
        response = await modelFetch(upstream.baseUrl + suffix, {
          method: "POST", headers, body: new Uint8Array(body), signal: abort.signal, redirect: "error",
        });
      } catch (error) {
        if (!abort.signal.aborted) {
          if (error instanceof Error && /^直连传输未完成 curl=[\w-]+ requestBytes=\d+ receivedBytes=\d+$/.test(error.message)) this.log(error.message);
          recordFailure("UPSTREAM_UNAVAILABLE");
          reply(res, 502, "UPSTREAM_UNAVAILABLE");
        }
        return;
      }
      const out: Record<string, string> = {};
      for (const name of ["retry-after", "retry-after-ms"]) {
        const value = response.headers.get(name);
        if (value) out[name] = value;
      }
      if (!response.ok) {
        const code = statusFailure(response.status);
        if (code) recordFailure(code);
        // 仅非成功响应做有界脱敏；原生 SDK 继续识别错误结构，不在宿主重写供应商协议。
        const text = await readErrorBody(response);
        if (!abort.signal.aborted) {
          if (text === undefined) reply(res, response.status, code ?? "UPSTREAM_REQUEST_FAILED", out);
          else {
            res.writeHead(response.status, { ...out, "Content-Type": response.headers.get("content-type") ?? "application/json" });
            res.end(redact(text, [upstream.apiKey, headers.authorization, headers["x-api-key"]]));
          }
        }
        return;
      }
      res.writeHead(response.status, { ...out, "Content-Type": response.headers.get("content-type") ?? "application/json" });
      res.flushHeaders();
      const reader = response.body?.getReader();
      if (!reader) { res.end(); return; }
      try {
        let size = 0;
        while (true) {
          const { value, done } = await reader.read();
          if (done) break;
          size += value.length;
          if (size > MAX_BODY) throw new Error("响应超过大小限制");
          if (!res.write(value)) await drain(res, abort.signal);
        }
        if (!abort.signal.aborted) res.end();
      } catch {
        if (!abort.signal.aborted && !res.destroyed) {
          recordFailure("UPSTREAM_RESPONSE_INTERRUPTED");
          // 已交给 SDK 的部分内容不能变回 HTTP 502；断开原响应，保留 SDK 的 started 与计费状态。
          res.destroy();
        }
      } finally {
        await reader.cancel().catch(() => undefined);
      }
    } finally {
      res.off("close", cancelUpstream);
      res.off("error", cancelUpstream);
      req.off("aborted", cancelUpstream);
    }
  }
}

function statusFailure(status: number): UpstreamFailureCode | null {
  if (status === 401 || status === 403) return "UPSTREAM_AUTH_FAILED";
  if (status === 429) return "UPSTREAM_RATE_LIMITED";
  return status === 408 || status >= 500 ? "UPSTREAM_UNAVAILABLE" : null;
}

/** 上游错误仅在 SDK 内部传递；超限或读取失败时返回固定错误，不保存原始正文。 */
async function readErrorBody(response: Response): Promise<string | undefined> {
  const reader = response.body?.getReader();
  if (!reader) return;
  const chunks: Uint8Array[] = [];
  let size = 0;
  try {
    while (true) {
      const item = await reader.read();
      if (item.done) break;
      size += item.value.length;
      if (size > 8 * 1024) return;
      chunks.push(item.value);
    }
    return Buffer.concat(chunks).toString("utf8");
  } catch {
    // 错误体中断不提供推测性的协议诊断；HTTP 状态仍由 SDK 处理。
  } finally {
    await reader.cancel().catch(() => undefined);
  }
}

function redact(text: string, values: readonly (string | null | undefined)[]): string {
  for (const value of values) {
    if (!value) continue;
    for (const secret of [value, value.replace(/^(Bearer|Basic)\s+/i, "")]) {
      text = text.split(JSON.stringify(secret).slice(1, -1)).join("[已隐藏]");
      text = text.split(secret).join("[已隐藏]");
    }
  }
  return text.replace(/\b(?:sk|key|token)[-_][A-Za-z0-9_-]{8,}\b/gi, "[已隐藏]");
}

async function readBody(req: IncomingMessage): Promise<Buffer> {
  const chunks: Buffer[] = [];
  let size = 0;
  for await (const chunk of req) {
    const buffer = chunk as Buffer;
    size += buffer.length;
    if (size > MAX_BODY) throw new Error("请求体过大");
    chunks.push(buffer);
  }
  return Buffer.concat(chunks);
}

/** 写缓冲满时暂停读取上游；关闭或取消时释放等待，避免悬挂连接。 */
function drain(res: ServerResponse, signal: AbortSignal): Promise<void> {
  return new Promise((resolve, reject) => {
    const cleanup = (): void => {
      res.off("drain", ready); res.off("close", closed); res.off("error", closed);
      signal.removeEventListener("abort", closed);
    };
    const ready = (): void => { cleanup(); resolve(); };
    const closed = (): void => { cleanup(); reject(new Error("下游已关闭")); };
    res.once("drain", ready); res.once("close", closed); res.once("error", closed);
    signal.addEventListener("abort", closed, { once: true });
    if (res.destroyed || signal.aborted) closed();
  });
}

function reply(res: ServerResponse, status: number, message: string, headers: Record<string, string> = {}): void {
  if (res.headersSent || res.destroyed) return;
  res.writeHead(status, { ...headers, "Content-Type": "application/json; charset=utf-8" });
  res.end(JSON.stringify({ error: { message, type: "upstream_transport" } }));
}
