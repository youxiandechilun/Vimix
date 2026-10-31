import assert from "node:assert/strict";
import { mkdir, mkdtemp, readdir, rm } from "node:fs/promises";
import { createServer, type IncomingMessage, type Server, type ServerResponse } from "node:http";
import { tmpdir } from "node:os";
import path from "node:path";
import type { TestContext } from "node:test";
import { BackendClient } from "../backend-client.js";
import type { HostConfig } from "../config.js";
import { StreamGuard } from "../stream-guard.js";
import { UnitRunner } from "../unit-runner.js";

export type JsonObject = Record<string, unknown>;
type ModelHandler = (body: JsonObject, request: IncomingMessage, response: ServerResponse) => void;

function isObject(value: unknown): value is JsonObject {
  return typeof value === "object" && value !== null && !Array.isArray(value);
}

export function object(value: unknown): JsonObject {
  assert.ok(isObject(value));
  return value;
}

async function readObject(request: IncomingMessage): Promise<JsonObject> {
  let body = "";
  for await (const chunk of request) body += String(chunk);
  const parsed: unknown = JSON.parse(body);
  return object(parsed);
}

async function listen(server: Server): Promise<number> {
  await new Promise<void>(resolve => server.listen(0, "127.0.0.1", resolve));
  const address = server.address();
  assert.ok(address !== null && typeof address !== "string");
  return address.port;
}

interface BackendFaults {
  denyAuthorization: boolean;
  authorizationCode: string | null;
  failRecords: boolean;
  failResults: boolean;
  failStreams: boolean;
}

async function filesUnder(directory: string): Promise<string[]> {
  const entries = await readdir(directory, { withFileTypes: true });
  const nested = await Promise.all(entries.map(entry => entry.isDirectory()
    ? filesUnder(path.join(directory, entry.name)) : [path.join(directory, entry.name)]));
  return nested.flat();
}

export async function harness(context: TestContext, modelHandler: ModelHandler) {
  const root = await mkdtemp(path.join(tmpdir(), "vimix-sdk-upgrade-test-"));
  const unitsRoot = path.join(root, "units");
  const servers: Server[] = [];
  const errors: unknown[] = [];
  context.after(async () => {
    await Promise.all(servers.map(server => new Promise<void>((resolve, reject) => {
      server.close(error => error ? reject(error) : resolve());
      server.closeAllConnections();
    })));
    assert.equal(path.dirname(root), path.resolve(tmpdir()));
    assert.ok(path.basename(root).startsWith("vimix-sdk-upgrade-test-"));
    await rm(root, { recursive: true, force: true });
  });
  await mkdir(unitsRoot);
  function server(handler: (request: IncomingMessage, response: ServerResponse) => Promise<void>): Server {
    const value = createServer((request, response) => {
      void handler(request, response).catch(error => {
        errors.push(error);
        response.writeHead(400, { "Content-Type": "application/json" });
        response.end(JSON.stringify({ error: { message: "本机测试协议断言失败" } }));
      });
    });
    servers.push(value);
    return value;
  }
  const upstreamPort = await listen(server(async (request, response) => {
    assert.equal(request.method, "POST");
    modelHandler(await readObject(request), request, response);
  }));
  const callbacks: { pathname: string; body: JsonObject }[] = [];
  const results: { body: JsonObject; remainingFiles: string[] }[] = [];
  const faults: BackendFaults = { denyAuthorization: false, authorizationCode: null, failRecords: false, failResults: false, failStreams: false };
  let beforeResultReply: (() => Promise<void>) | undefined;
  let beforeToolReply: (() => Promise<void>) | undefined;
  let runner: UnitRunner | undefined;
  const backendPort = await listen(server(async (request, response) => {
    assert.equal(request.method, "POST");
    assert.equal(request.headers["x-internal-token"], "sdk-test-internal");
    assert.equal(request.headers["x-unit-token"], "sdk-test-unit");
    const pathname = request.url ?? "";
    const body = await readObject(request);
    callbacks.push({ pathname, body });
    let data: unknown = null;
    if (pathname.endsWith("/billing/authorize")) {
      assert.equal(body.account, "user:42");
      assert.equal(body.kind, "text");
      assert.equal(typeof body.id, "string");
      data = { allowed: !faults.denyAuthorization, ...(faults.denyAuthorization ? {
        reason: "测试账户额度不足", ...(faults.authorizationCode !== null ? { code: faults.authorizationCode } : {}),
      } : {}) };
    } else if (pathname.endsWith("/billing/record")) {
      assert.equal(object(body.charge).account, "user:42");
      const outcome = object(body.outcome);
      assert.equal(typeof outcome.revision, "number");
      assert.ok(Number.isSafeInteger(outcome.revision) && Number(outcome.revision) >= 1);
      if (faults.failRecords) {
        response.writeHead(503, { "Content-Type": "application/json" });
        response.end(JSON.stringify({ message: "测试计费回调暂不可用" }));
        return;
      }
    } else if (pathname.endsWith("/tools/vimix_project_get")) {
      assert.deepEqual(body, {});
      await beforeToolReply?.();
      data = { content: [{ type: "text", text: "本机夹具项目：青瓷杯" }], isError: false };
    } else if (pathname.endsWith("/tools/vimix_story_plan_save")) {
      assert.ok(Array.isArray(body.segments) && body.segments.length > 0 && body.segments.length <= 20);
      await beforeToolReply?.();
      data = { content: [{ type: "text", text: JSON.stringify({ outlineSaved: true, outlineId: 71,
        segmentCount: body.segments.length }) }], isError: false };
    } else if (pathname.endsWith("/tools/vimix_plan_save_batch")) {
      assert.ok(Array.isArray(body.shots));
      await beforeToolReply?.();
      const savedShots = Number(body.startShot) - 1 + body.shots.length;
      const durationSec = body.shots.reduce((sum: number, shot: unknown) => sum + Number(object(shot).durationSec), 0);
      data = { content: [{ type: "text", text: JSON.stringify({ draftSaved: true, savedShots, durationSec,
        targetDurationSec: body.targetDurationSec ?? null, nextStartShot: savedShots + 1, complete: body.finalBatch === true }) }], isError: false };
    } else if (pathname.endsWith("/chat-stream")) {
      assert.deepEqual(Object.keys(body).sort(), ["messages", "process", "progressText", "sequence"]);
      assert.ok(typeof body.sequence === "number" && Number.isSafeInteger(body.sequence) && body.sequence > 0);
      assert.ok(Array.isArray(body.messages) && body.messages.length <= 64);
      let total = 0;
      for (const value of body.messages) {
        const message = object(value);
        assert.deepEqual(Object.keys(message).sort(), ["sdkMessageId", "text"]);
        assert.equal(typeof message.sdkMessageId, "string");
        assert.equal(typeof message.text, "string");
        assert.ok(String(message.text).length <= 65_536);
        total += String(message.text).length;
      }
      assert.ok(total <= 262_144);
      assert.ok(body.progressText === null || typeof body.progressText === "string");
      const process = object(body.process);
      assert.ok(Array.isArray(process.activities) && process.activities.length <= 64);
      assert.ok(JSON.stringify(process).length <= 131_072);
      assert.ok(process.draft === null || isObject(process.draft));
      if (faults.failStreams) {
        response.writeHead(503, { "Content-Type": "application/json" });
        response.end(JSON.stringify({ message: "本机测试草稿传输失败" }));
        return;
      }
    } else if (pathname.endsWith("/result")) {
      results.push({ body, remainingFiles: await filesUnder(unitsRoot) });
      await beforeResultReply?.();
      if (faults.failResults) {
        response.writeHead(503, { "Content-Type": "application/json" });
        response.end(JSON.stringify({ message: "测试结果回调暂不可用" }));
        return;
      }
    } else {
      assert.ok(pathname.endsWith("/events"), pathname);
      assert.equal(body.type, "progress");
      assert.deepEqual(Object.keys(body).sort(), ["text", "type"]);
      assert.equal(typeof body.text, "string");
      assert.match(String(body.text), /^(正在执行：vimix_project_get|正在连接模型|模型已连接，等待返回创作结果|正在接收模型响应，等待完整创作结果|模型响应中断，正在核实原请求|模型连接暂时中断，正在自动重连（第 [1-3]\/3 次）|模型连接已恢复，继续执行（已自动重连 [1-3] 次）)$/);
    }
    response.writeHead(200, { "Content-Type": "application/json" });
    response.end(JSON.stringify({ data }));
  }));
  const guardPaths: string[] = [];
  let guard: StreamGuard | undefined;
  const port = await listen(server(async (request, response) => {
    assert.ok(guard);
    guardPaths.push(request.url ?? "");
    await guard.handle(request, response);
  }));
  guard = new StreamGuard(port);
  const config: HostConfig = {
    port, internalToken: "sdk-test-internal", backendUrl: `http://127.0.0.1:${backendPort}`,
    unitsRoot, environment: "local", skillsDir: root,
  };
  const traces: string[] = [];
  const newRunner = () => {
    assert.ok(guard);
    return new UnitRunner(config, new BackendClient(config), guard, (_unitId, trace) => traces.push(trace));
  };
  runner = newRunner();
  return {
    runner, guard, callbacks, traces, results, faults, unitsRoot, baseUrl: `http://127.0.0.1:${upstreamPort}/v1`,
    beforeResultReply(handler: () => Promise<void>) {
      beforeResultReply = handler;
    },
    beforeToolReply(handler: () => Promise<void>) {
      beforeToolReply = handler;
    },
    async recover() {
      runner = newRunner();
      await runner.recoverPending();
    },
    async savedFiles() {
      return filesUnder(unitsRoot);
    },
    async assertClean() {
      assert.deepEqual(errors, []);
      assert.equal(runner?.activeCount(), 0);
      assert.deepEqual(await readdir(unitsRoot), []);
      for (const result of results) {
        assert.ok(result.remainingFiles.every(file => !file.split(path.sep).includes("sdk")
          && !file.split(path.sep).includes("workspace")), "回传结果前应已删除 SDK 与工作区正文，结果回执可继续保留");
      }
      const usedPaths = [...new Set(guardPaths)];
      for (const pathname of usedPaths) {
        const response = await fetch(`http://127.0.0.1:${port}${pathname}`, { method: "POST", body: "{}" });
        assert.equal(response.status, 404, "完成后应注销模型转发地址");
        await response.text();
      }
    },
  };
}

export function assertResult(result: JsonObject | undefined, unitId: string, finalText: string): void {
  assert.ok(result);
  assert.equal(typeof result.sdkRunId, "string");
  assert.ok(result.sdkRunId);
  assert.deepEqual(result, {
    unitId, status: "completed", finalText, error: null, sdkRunId: result.sdkRunId, cleaned: true,
  });
}

export function billingCallbacks(callbacks: readonly { pathname: string; body: JsonObject }[]) {
  const authorized = callbacks.filter(callback => callback.pathname.endsWith("/billing/authorize")).map(callback => callback.body);
  const recorded = callbacks.filter(callback => callback.pathname.endsWith("/billing/record"))
    .map(callback => ({ charge: object(callback.body.charge), outcome: object(callback.body.outcome) }));
  return { authorized, recorded };
}

export function event(type: string, fields: JsonObject = {}): string {
  return `event: ${type}\ndata: ${JSON.stringify({ type, ...fields })}\n\n`;
}
