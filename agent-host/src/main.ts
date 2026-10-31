import { createServer, type IncomingMessage, type ServerResponse } from "node:http";
import { appendFileSync, mkdirSync } from "node:fs";
import path from "node:path";
import { VERSION } from "@local/agent-foundation";
import { BackendClient } from "./backend-client.js";
import { loadConfig } from "./config.js";
import { ContractError, parseUnitRequest, UNIT_ID_PATTERN } from "./contracts.js";
import { handleDevSimulator } from "./dev-simulator.js";
import { StreamGuard } from "./stream-guard.js";
import { UnitRunner } from "./unit-runner.js";

const SDK_SHA256 = "08b0fa02d19888e11c8129eaed0313b2a99112c3239b015e35ffe26f3ff4507a";
const SDK_COMMIT = "edf9ad3d3eef8f7fd1e738c6a36ada07061ffa8c";

const config = loadConfig();
const backend = new BackendClient(config);
const logDir = path.resolve(config.unitsRoot, "..", "..", "..", "logs");
const guard = new StreamGuard(config.port, (message) => log(message));
const runner = new UnitRunner(config, backend, guard, (unitId, trace) => log(`unit ${unitId} trace ${trace}`));
mkdirSync(logDir, { recursive: true });

/** 宿主日志只记录单元标识、状态与耗时，不记录提示词、回复正文或密钥。 */
function log(message: string): void {
  const line = `${new Date().toISOString()} ${message}\n`;
  process.stdout.write(line);
  try {
    appendFileSync(path.join(logDir, "agent-host.log"), line);
  } catch {
    // 日志写入失败不影响服务
  }
}

async function readJson(req: IncomingMessage): Promise<unknown> {
  const chunks: Buffer[] = [];
  let size = 0;
  for await (const chunk of req) {
    const buffer = chunk as Buffer;
    size += buffer.length;
    if (size > 64 * 1024 * 1024) throw new ContractError("请求体过大");
    chunks.push(buffer);
  }
  const text = Buffer.concat(chunks).toString("utf8");
  return text ? JSON.parse(text) : {};
}

function send(res: ServerResponse, status: number, body: unknown): void {
  res.writeHead(status, { "Content-Type": "application/json; charset=utf-8" });
  res.end(JSON.stringify(body));
}

function credentialStatus(): Record<string, boolean> {
  const names = (process.env.VIMIX_MODEL_KEY_ENVS ?? "").split(",").map((s) => s.trim()).filter(Boolean);
  return Object.fromEntries(names.map((name) => [name, Boolean(process.env[name])]));
}

const server = createServer((req, res) => {
  void (async () => {
    const url = new URL(req.url ?? "/", "http://127.0.0.1");
    if (url.pathname.startsWith("/dev-sim/v1/chat/completions") && req.method === "POST") {
      if (config.environment !== "local") return send(res, 404, { error: "not found" });
      return handleDevSimulator(res, await readJson(req));
    }
    // SDK 文本请求的本机转发：路径中的单元登记令牌即授权，只转发到该单元的上游地址
    if (guard.matches(url.pathname)) {
      return guard.handle(req, res);
    }
    if (req.headers["x-internal-token"] !== config.internalToken) {
      return send(res, 401, { code: "UNAUTHENTICATED", message: "未授权" });
    }
    if (url.pathname === "/health" && req.method === "GET") {
      return send(res, 200, { status: "ok", sdkVersion: VERSION, sdkCommit: SDK_COMMIT, sdkSha256: SDK_SHA256,
        activeUnits: runner.activeCount(), credentials: credentialStatus(), devSimulator: config.environment === "local" });
    }
    if (url.pathname === "/units" && req.method === "POST") {
      const request = parseUnitRequest(await readJson(req));
      if (runner.isActive(request.unitId)) return send(res, 409, { code: "CONFLICT", message: "单元已在运行" });
      if (!request.route.apiKey && request.route.apiKeyEnv && !process.env[request.route.apiKeyEnv]) {
        return send(res, 503, { code: "MODEL_UNAVAILABLE", message: "该模型未在宿主配置凭据（未接入）" });
      }
      const started = Date.now();
      log(`unit ${request.unitId} accepted purpose=${request.purpose} dev=${request.route.isDev}`);
      runner.run(request).then(
        () => log(`unit ${request.unitId} finished in ${Date.now() - started}ms`),
        (error: unknown) => log(`unit ${request.unitId} result delivery failed: ${error instanceof Error ? error.message : "unknown"}`),
      );
      return send(res, 202, { unitId: request.unitId, accepted: true });
    }
    const recovery = /^\/units\/([A-Za-z0-9_-]+)\/(recovery|recover|stop-waiting)$/.exec(url.pathname);
    if (recovery && (req.method === "GET" && recovery[2] === "recovery" || req.method === "POST" && recovery[2] !== "recovery")) {
      const unitId = recovery[1] ?? "";
      if (!UNIT_ID_PATTERN.test(unitId)) throw new ContractError("非法单元标识");
      return send(res, 200, req.method === "GET" ? await runner.recoveryState(unitId)
        : recovery[2] === "stop-waiting" ? await runner.stopWaiting(unitId) : await runner.recoverUnit(unitId));
    }
    const cancel = /^\/units\/([A-Za-z0-9_-]+)\/cancel$/.exec(url.pathname);
    if (cancel && req.method === "POST") {
      return send(res, 200, { accepted: runner.cancel(cancel[1] ?? "") });
    }
    return send(res, 404, { code: "NOT_FOUND", message: "未知接口" });
  })().catch((error: unknown) => {
    const status = error instanceof ContractError || error instanceof SyntaxError ? 400 : 500;
    if (!res.headersSent) send(res, status, { code: status === 400 ? "BAD_REQUEST" : "INTERNAL_ERROR", message: error instanceof Error ? error.message : "错误" });
  });
});

function recoverPending(): void {
  runner.recoverPending().catch((error: unknown) => log(error instanceof Error ? error.message : "回执恢复失败"));
}

// 持久目录也参与重复单元检查；恢复与新运行在runner中互斥。
server.listen(config.port, "127.0.0.1", () => {
  log(`agent-host listening 127.0.0.1:${config.port} sdk=${VERSION}`);
  recoverPending();
});
setInterval(recoverPending, 30_000).unref();
