import assert from "node:assert/strict";
import { createServer, type Server } from "node:http";
import type { AddressInfo } from "node:net";
import { after, before, test } from "node:test";
import { inspectStream, StreamGuard } from "../stream-guard.js";

const chunk = (delta: object, finish: string | null = null) =>
  `data: ${JSON.stringify({ choices: [{ index: 0, delta, finish_reason: finish }] })}\n\n`;

test("Chat Completions 有 finish_reason 视为正常终止", () => {
  assert.equal(inspectStream(chunk({ content: "hi" }) + chunk({}, "stop") + "data: [DONE]\n\n"), "ok");
});

test("Chat Completions 没有 finish_reason 视为断流（502）", () => {
  const verdict = inspectStream(chunk({ tool_calls: [{ index: 0, function: { arguments: "{\"a\"" } }] }));
  assert.notEqual(verdict, "ok");
  assert.equal(verdict !== "ok" && verdict.status, 502);
});

test("Responses 以 completed 终止；流内 error／failed 视为过载（503）", () => {
  assert.equal(inspectStream(`event: response.completed\ndata: ${JSON.stringify({ type: "response.completed", response: {} })}\n\n`), "ok");
  const failed = inspectStream(`data: ${JSON.stringify({ type: "error", error: { message: "Our servers are currently overloaded." } })}\n\n`);
  assert.equal(failed !== "ok" && failed.status, 503);
  assert.match(failed !== "ok" ? failed.reason : "", /overloaded/);
});

let upstream: Server;
let host: Server;
let guard: StreamGuard;
let mode: "complete" | "cut" | "error" = "complete";
const seen: { auth?: string; apiKey?: string; path?: string } = {};
const logs: string[] = [];

before(async () => {
  upstream = createServer((req, res) => {
    seen.auth = req.headers.authorization;
    seen.apiKey = typeof req.headers["x-api-key"] === "string" ? req.headers["x-api-key"] : undefined;
    seen.path = req.url;
    res.writeHead(200, { "Content-Type": "text/event-stream" });
    if (mode === "error") { res.end(`data: ${JSON.stringify({ type: 'error', error: { message: `bad credential ${seen.auth}` } })}\n\n`); return; }
    res.write(chunk({ content: "部分" }));
    if (mode === "complete") res.write(chunk({}, "stop") + "data: [DONE]\n\n");
    res.end();
  });
  await new Promise<void>((resolve) => upstream.listen(0, "127.0.0.1", resolve));
  host = createServer((req, res) => void guard.handle(req, res));
  await new Promise<void>((resolve) => host.listen(0, "127.0.0.1", resolve));
  guard = new StreamGuard((host.address() as AddressInfo).port, message => logs.push(message));
});

after(() => {
  upstream.close();
  host.close();
});

async function call(baseUrl: string): Promise<Response> {
  return fetch(baseUrl + "/chat/completions", {
    method: "POST", headers: { Authorization: "Bearer k", "Content-Type": "application/json" }, body: "{}",
  });
}

test("完整的流原样转交，并带上鉴权头与路径", async () => {
  mode = "complete";
  const { baseUrl, release } = guard.register(`http://127.0.0.1:${(upstream.address() as AddressInfo).port}/v1/`);
  const response = await call(baseUrl);
  assert.equal(response.status, 200);
  assert.match(await response.text(), /"finish_reason":"stop"/);
  assert.equal(seen.auth, "Bearer k");
  assert.equal(seen.path, "/v1/chat/completions");
  release();
});

test("断流时返回 502，未登记或已注销的令牌返回 404", async () => {
  mode = "cut";
  const { baseUrl, release } = guard.register(`http://127.0.0.1:${(upstream.address() as AddressInfo).port}/v1`);
  assert.equal((await call(baseUrl)).status, 502);
  release();
  assert.equal((await call(baseUrl)).status, 404);
});

test("服务连接凭据覆盖 SDK 鉴权，不修改全局环境变量", async () => {
  mode = "complete";
  const first = guard.register(`http://127.0.0.1:${(upstream.address() as AddressInfo).port}/v1`, "connection-secret-a");
  const second = guard.register(`http://127.0.0.1:${(upstream.address() as AddressInfo).port}/v1`, "connection-secret-b");
  try {
    await (await call(first.baseUrl)).text();
    assert.equal(seen.auth, "Bearer connection-secret-a");
    await (await call(second.baseUrl)).text();
    assert.equal(seen.auth, "Bearer connection-secret-b");
    await (await call(first.baseUrl)).text();
    assert.equal(seen.auth, "Bearer connection-secret-a");
  } finally { first.release(); second.release(); }
});

test("Anthropic 使用连接的 x-api-key 且 v1 前缀只保留一次", async () => {
  mode = "complete";
  const route = guard.register(`http://127.0.0.1:${(upstream.address() as AddressInfo).port}/v1`, "anthropic-test-key", "anthropic-messages");
  try {
    const response = await fetch(route.baseUrl + "/v1/messages", { method: "POST", headers: { Authorization: "Bearer old", "Content-Type": "application/json" }, body: "{}" });
    await response.text();
    assert.equal(seen.path, "/v1/messages");
    assert.equal(seen.apiKey, "anthropic-test-key");
    assert.equal(seen.auth, undefined);
  } finally { route.release(); }
});

test("上游错误回显连接凭据时，响应和宿主日志均脱敏", async () => {
  mode = "error";
  const route = guard.register(`http://127.0.0.1:${(upstream.address() as AddressInfo).port}/v1`, "connection-private-value");
  try {
    const response = await call(route.baseUrl);
    assert.equal(response.status, 503);
    assertFalse((await response.text()).includes("connection-private-value"));
    assertFalse(logs.join("\n").includes("connection-private-value"));
  } finally { route.release(); }
});

function assertFalse(value: boolean): void { assert.equal(value, false); }
