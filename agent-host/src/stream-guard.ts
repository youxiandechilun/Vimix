import { randomBytes } from "node:crypto";
import type { IncomingMessage, ServerResponse } from "node:http";

/**
 * 上游流完整性保护：SDK 的文本请求经宿主本机转发，宿主收齐整段 SSE 并确认出现终止事件后再一次性交给 SDK。
 * 上游中途断流或在流内报错（如过载）时，改为返回 502／503 —— 对 SDK 而言是“尚未输出即失败”，
 * 由其原生的同路由重试接住；不改 SDK、不改写正文与 usage。宿主只在整轮结束后读取结果，缓冲不影响界面体验。
 * 只转发到当前运行单元登记的上游地址，单元结束即注销。
 */
const MAX_BODY = 32 * 1024 * 1024;
const PASS_HEADERS = ["authorization", "content-type", "accept", "x-api-key", "anthropic-version", "anthropic-beta"];

export class StreamGuard {
  private readonly upstreams = new Map<string, { baseUrl: string; apiKey: string | null; adapter: string }>();

  constructor(private readonly port: number, private readonly log: (message: string) => void = () => undefined) {}

  /** 为一个单元登记上游地址，返回交给 SDK 的本机地址。 */
  register(upstreamBaseUrl: string, apiKey: string | null = null, adapter = "openai-completions"): { baseUrl: string; release: () => void } {
    const token = randomBytes(18).toString("base64url");
    this.upstreams.set(token, { baseUrl: upstreamBaseUrl.replace(/\/+$/, ""), apiKey, adapter });
    return { baseUrl: `http://127.0.0.1:${this.port}/guard/${token}`, release: () => this.upstreams.delete(token) };
  }

  matches(pathname: string): boolean {
    return pathname.startsWith("/guard/");
  }

  async handle(req: IncomingMessage, res: ServerResponse): Promise<void> {
    const match = /^\/guard\/([A-Za-z0-9_-]+)(\/.*)$/.exec(new URL(req.url ?? "/", "http://127.0.0.1").pathname);
    const upstream = match ? this.upstreams.get(match[1] ?? "") : undefined;
    if (!match || !upstream || req.method !== "POST") {
      return reply(res, 404, "未登记的上游");
    }
    const body = await readBody(req);
    const abort = new AbortController();
    res.on("close", () => abort.abort());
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
      response = await fetch(upstream.baseUrl + suffix, { method: "POST", headers, body: new Uint8Array(body), signal: abort.signal, redirect: "error" });
    } catch (error) {
      if (abort.signal.aborted) return;
      return reply(res, 502, `上游连接失败：${error instanceof Error ? error.message : "未知错误"}`);
    }
    const contentType = response.headers.get("content-type") ?? "application/json";
    let text: string;
    try {
      text = await readLimited(response);
    } catch (error) {
      if (abort.signal.aborted) return;
      this.log(`stream-guard upstream read failed: ${error instanceof Error ? error.message : "unknown"}`);
      return reply(res, 502, "上游响应读取中断");
    }
    if (response.ok && contentType.includes("text/event-stream")) {
      const verdict = inspectStream(text);
      if (verdict !== "ok") {
        const reason = redact(verdict.reason, upstream.apiKey);
        this.log(`stream-guard intercepted ${verdict.status}: ${reason.slice(0, 160)}`);
        return reply(res, verdict.status, reason);
      }
    }
    if (!response.ok) text = redact(text, upstream.apiKey);
    const out: Record<string, string> = { "Content-Type": contentType };
    for (const name of ["retry-after", "retry-after-ms"]) {
      const value = response.headers.get(name);
      if (value) out[name] = value;
    }
    res.writeHead(response.status, out);
    res.end(text);
  }
}

function redact(text: string, key: string | null): string { return key ? text.split(key).join("[已隐藏]") : text; }

type Verdict = "ok" | { status: 502 | 503; reason: string };

/** 判断 SSE 是否正常终止：Chat Completions 有 finish_reason，Responses 有 completed／incomplete，Anthropic 有 message_stop。 */
export function inspectStream(text: string): Verdict {
  let terminal = false;
  for (const line of text.split(/\r?\n/)) {
    if (!line.startsWith("data:")) continue;
    const data = line.slice(5).trim();
    if (!data || data === "[DONE]") continue;
    let event: Record<string, unknown>;
    try {
      event = JSON.parse(data) as Record<string, unknown>;
    } catch {
      continue;
    }
    const type = typeof event.type === "string" ? event.type : "";
    if (type === "error" || type === "response.failed" || (!type && event.error)) {
      return { status: 503, reason: `上游在流中报错：${errorMessage(event)}` };
    }
    if (type === "response.completed" || type === "response.incomplete" || type === "message_stop") terminal = true;
    const choices = Array.isArray(event.choices) ? (event.choices as { finish_reason?: unknown }[]) : [];
    if (choices.some((c) => typeof c?.finish_reason === "string" && c.finish_reason)) terminal = true;
  }
  return terminal ? "ok" : { status: 502, reason: "上游流在终止前中断" };
}

function errorMessage(event: Record<string, unknown>): string {
  const response = event.response as { error?: { message?: unknown } } | undefined;
  const error = (event.error ?? response?.error) as { message?: unknown } | string | undefined;
  const message = typeof error === "string" ? error : typeof error?.message === "string" ? error.message : "";
  return message || "未知错误";
}

async function readBody(req: IncomingMessage): Promise<Buffer> {
  const chunks: Buffer[] = [];
  let size = 0;
  for await (const chunk of req) {
    size += (chunk as Buffer).length;
    if (size > MAX_BODY) throw new Error("请求体过大");
    chunks.push(chunk as Buffer);
  }
  return Buffer.concat(chunks);
}

async function readLimited(response: Response): Promise<string> {
  if (!response.body) return "";
  const chunks: Uint8Array[] = [];
  let size = 0;
  for await (const chunk of response.body) {
    size += chunk.length;
    if (size > MAX_BODY) throw new Error("上游响应过大");
    chunks.push(chunk);
  }
  return Buffer.concat(chunks).toString("utf8");
}

function reply(res: ServerResponse, status: number, message: string): void {
  if (res.headersSent) return;
  res.writeHead(status, { "Content-Type": "application/json; charset=utf-8" });
  res.end(JSON.stringify({ error: { message, type: "stream_guard" } }));
}
