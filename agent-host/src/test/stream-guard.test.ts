import assert from "node:assert/strict";
import { createServer, type Server, type ServerResponse, type IncomingMessage } from "node:http";
import { once } from "node:events";
import { test, type TestContext } from "node:test";
import { StreamGuard } from "../stream-guard.js";

async function listen(server: Server): Promise<number> {
  await new Promise<void>(resolve => server.listen(0, "127.0.0.1", resolve));
  const address = server.address();
  assert.ok(address && typeof address !== "string");
  return address.port;
}

async function fixture(context: TestContext, handler: (req: IncomingMessage, res: ServerResponse) => void) {
  const upstream = createServer(handler);
  const upstreamPort = await listen(upstream);
  const logs: string[] = [];
  let guard: StreamGuard;
  const host = createServer((req, res) => {
    void guard.handle(req, res).catch(() => { res.destroy(); });
  });
  const hostPort = await listen(host);
  guard = new StreamGuard(hostPort, message => logs.push(message));
  context.after(async () => {
    await Promise.all([upstream, host].map(server => new Promise<void>(resolve => {
      server.close(() => resolve()); server.closeAllConnections();
    })));
  });
  return { guard, logs, upstreamUrl: `http://127.0.0.1:${upstreamPort}/v1/` };
}

function call(baseUrl: string, signal?: AbortSignal): Promise<Response> {
  return fetch(baseUrl + "/chat/completions", {
    method: "POST", headers: { Authorization: "Bearer k", "Content-Type": "application/json" }, body: "{}", signal,
  });
}

test("成功响应边产生边透传，原始多行 SSE、UTF-8 与 usage 字节不变", { timeout: 10000 }, async context => {
  let finish: (() => void) | undefined;
  const prefix = "event: custom\r\ndata: {\"text\":\"中文\",\r\ndata: \"part\":1}\r\n\r\n";
  const tail = "data: {\"usage\":{\"input_tokens\":17,\"output_tokens\":9}}\n\n";
  const f = await fixture(context, (_req, res) => {
    res.writeHead(200, { "Content-Type": "text/event-stream" });
    const bytes = Buffer.from(prefix);
    const split = bytes.indexOf(Buffer.from("中")) + 1;
    res.write(bytes.subarray(0, split)); res.write(bytes.subarray(split));
    finish = () => res.end(tail);
  });
  const route = f.guard.register(f.upstreamUrl);
  const response = await call(route.baseUrl);
  assert.equal(response.status, 200);
  const reader = response.body?.getReader();
  assert.ok(reader);
  const first = await reader.read();
  assert.equal(first.done, false, "上游未结束时下游已经收到内容");
  assert.ok(first.value && first.value.length > 0);
  assert.ok(finish);
  finish();
  const chunks: Uint8Array[] = [first.value];
  while (true) { const next = await reader.read(); if (next.done) break; chunks.push(next.value); }
  assert.deepEqual(Buffer.concat(chunks), Buffer.from(prefix + tail));
  assert.equal(route.failureCode, null);
  route.release();
  assert.equal((await call(route.baseUrl)).status, 404);
});

test("三协议并发连接分别注入自己的凭据，v1 路径不重复且不污染环境", async context => {
  const seen: { auth?: string; apiKey?: string; path?: string; version?: string }[] = [];
  const f = await fixture(context, (req, res) => {
    seen.push({ auth: req.headers.authorization,
      apiKey: typeof req.headers["x-api-key"] === "string" ? req.headers["x-api-key"] : undefined,
      path: req.url, version: typeof req.headers["anthropic-version"] === "string" ? req.headers["anthropic-version"] : undefined });
    res.writeHead(200, { "Content-Type": "application/json" }); res.end("{}");
  });
  const beforeEnv = { ...process.env };
  const routes = [f.guard.register(f.upstreamUrl, "key-a"), f.guard.register(f.upstreamUrl, "key-b", "openai-responses"),
    f.guard.register(f.upstreamUrl, "key-c", "anthropic-messages")];
  await Promise.all(routes.map(async (route, index) => {
    const response = await fetch(route.baseUrl + ["/chat/completions", "/responses", "/v1/messages"][index], {
      method: "POST", body: "{}", headers: { Authorization: "Bearer old", "x-api-key": "old", "anthropic-version": "2023-06-01" },
    });
    await response.text();
  }));
  assert.deepEqual(seen.sort((a, b) => (a.path ?? "").localeCompare(b.path ?? "")), [
    { auth: "Bearer key-a", apiKey: undefined, path: "/v1/chat/completions", version: "2023-06-01" },
    { auth: undefined, apiKey: "key-c", path: "/v1/messages", version: "2023-06-01" },
    { auth: "Bearer key-b", apiKey: undefined, path: "/v1/responses", version: "2023-06-01" },
  ]);
  assert.ok([...new Set([...Object.keys(beforeEnv), ...Object.keys(process.env)])]
    .every(name => process.env[name] === beforeEnv[name]), "转发不能改动进程环境变量");
  routes.forEach(route => route.release());
});

test("非成功状态保留脱敏错误结构和重试头，成功后清除上次诊断", async context => {
  let status = 401;
  const f = await fixture(context, (_req, res) => {
    res.writeHead(status, { "Content-Type": "application/json", "retry-after-ms": "1" });
    res.end(JSON.stringify({ error: { code: "vendor-error-code", message: "private-key-value sk-obvious-secret-value" } }));
  });
  const route = f.guard.register(f.upstreamUrl, "private-key-value");
  for (const [httpStatus, expected] of [[401, "UPSTREAM_AUTH_FAILED"], [429, "UPSTREAM_RATE_LIMITED"],
    [503, "UPSTREAM_UNAVAILABLE"], [400, null]] as const) {
    status = httpStatus;
    const response = await call(route.baseUrl);
    assert.equal(response.status, status);
    assert.equal(response.headers.get("retry-after-ms"), "1");
    const body = await response.text();
    assert.equal(body.includes("private-key-value"), false);
    assert.equal(body.includes("sk-obvious-secret-value"), false);
    const parsed: unknown = JSON.parse(body);
    assert.deepEqual(parsed, { error: { code: "vendor-error-code", message: "[已隐藏] [已隐藏]" } });
    assert.equal(route.failureCode, expected);
  }
  status = 200;
  await (await call(route.baseUrl)).text();
  assert.equal(route.failureCode, null);
  assert.equal(f.logs.join("\n").includes("private-key-value"), false);
  route.release();
});

test("非成功错误体超过8KiB时改为固定错误，不回传截断的私密正文", async context => {
  const f = await fixture(context, (_req, res) => {
    res.writeHead(400, { "Content-Type": "application/json" });
    res.end(JSON.stringify({ error: { message: "private-value".repeat(1024) } }));
  });
  const route = f.guard.register(f.upstreamUrl);
  const response = await call(route.baseUrl);
  assert.equal(response.status, 400);
  const body = await response.text();
  assert.equal(body.includes("private-value"), false);
  assert.match(body, /UPSTREAM_REQUEST_FAILED/);
  route.release();
});

test("已交付部分响应后上游断开，下游仍为原200并读取失败，记录安全中断码", { timeout: 10000 }, async context => {
  let disconnect: (() => void) | undefined;
  const f = await fixture(context, (_req, res) => {
    res.writeHead(200, { "Content-Type": "text/event-stream" }); res.write("data: partial\n\n");
    disconnect = () => res.destroy();
  });
  const route = f.guard.register(f.upstreamUrl);
  const response = await call(route.baseUrl);
  assert.equal(response.status, 200);
  const reader = response.body?.getReader(); assert.ok(reader);
  const first = await reader.read(); assert.equal(Buffer.from(first.value ?? []).toString(), "data: partial\n\n");
  assert.ok(disconnect); disconnect();
  await assert.rejects(reader.read());
  assert.equal(route.failureCode, "UPSTREAM_RESPONSE_INTERRUPTED");
  route.release();
});

test("下游取消会关闭上游，不把用户取消记录为供应商故障", { timeout: 10000 }, async context => {
  let closed: Promise<unknown[]> | undefined;
  const f = await fixture(context, (_req, res) => {
    closed = once(res, "close");
    res.writeHead(200, { "Content-Type": "text/event-stream" }); res.write("data: partial\n\n");
  });
  const route = f.guard.register(f.upstreamUrl);
  const abort = new AbortController();
  const response = await call(route.baseUrl, abort.signal);
  const reader = response.body?.getReader(); assert.ok(reader);
  await reader.read();
  assert.ok(closed);
  abort.abort();
  await assert.rejects(reader.read());
  await closed;
  assert.equal(route.failureCode, null);
  route.release();
});

test("大响应在慢下游下完整透传，不保留整段响应", { timeout: 15000 }, async context => {
  const payload = Buffer.alloc(2 * 1024 * 1024, 0x61);
  const f = await fixture(context, (_req, res) => {
    res.writeHead(200, { "Content-Type": "application/octet-stream" }); res.end(payload);
  });
  const route = f.guard.register(f.upstreamUrl);
  const response = await call(route.baseUrl);
  const reader = response.body?.getReader(); assert.ok(reader);
  const chunks: Uint8Array[] = [];
  while (true) {
    const item = await reader.read(); if (item.done) break;
    chunks.push(item.value);
    await new Promise<void>(resolve => setImmediate(resolve));
  }
  assert.deepEqual(Buffer.concat(chunks), payload);
  assert.equal(route.failureCode, null);
  route.release();
});
