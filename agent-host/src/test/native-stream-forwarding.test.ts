import assert from "node:assert/strict";
import { once } from "node:events";
import { readFile } from "node:fs/promises";
import { test } from "node:test";
import { parseConfig, RouteRouter } from "@local/agent-foundation";
import { parseUnitRequest, type TextAdapter } from "../contracts.js";
import { assertResult, billingCallbacks, event, harness } from "./sdk-test-harness.js";

const adapters: readonly TextAdapter[] = ["openai-completions", "openai-responses", "anthropic-messages"];

function partial(adapter: TextAdapter, kind: "text" | "tool"): string {
  if (adapter === "openai-completions") {
    const delta = kind === "text" ? { content: "partial" }
      : { tool_calls: [{ index: 0, id: "call-local", type: "function", function: { name: "vimix_project_get", arguments: "{" } }] };
    return `data: ${JSON.stringify({ id: "mock", choices: [{ index: 0, delta, finish_reason: null }] })}\n\n`;
  }
  if (adapter === "openai-responses") return kind === "text"
    ? event("response.output_text.delta", { output_index: 0, content_index: 0, item_id: "message-local", delta: "partial" })
    : event("response.output_item.added", { output_index: 0,
      item: { type: "function_call", id: "item-local", call_id: "call-local", name: "vimix_project_get", arguments: "" } })
      + event("response.function_call_arguments.delta", { output_index: 0, delta: "{" });
  return kind === "text" ? event("content_block_start", { index: 0, content_block: { type: "text", text: "partial" } })
    : event("content_block_start", { index: 0, content_block: { type: "tool_use", id: "call-local", name: "vimix_project_get", input: {} } })
      + event("content_block_delta", { index: 0, delta: { type: "input_json_delta", partial_json: "{" } });
}

function request(unitId: string, baseUrl: string, adapter: TextAdapter = "openai-responses") {
  return parseUnitRequest({
    unitId, unitToken: "sdk-test-unit", billingAccount: "user:42", purpose: "CHAT",
    instructions: "直接回复", text: "本机原生流测试", maxSteps: 2,
    route: { adapter, model: "offline-stream-fixture", baseUrl,
      apiKey: "offline-private-key", contextWindow: 32000, maxOutputTokens: 4096 },
  });
}

for (const adapter of adapters) {
  for (const kind of ["text", "tool"] as const) {
    test(`${adapter} 已接收${kind}后断流，SDK 不重试、不切备用，代理不伪造502`, { timeout: 15000 }, async context => {
      let calls = 0;
      let disconnect: (() => void) | undefined;
      const fixture = await harness(context, (_body, _req, res) => {
        calls++;
        res.writeHead(200, { "Content-Type": "text/event-stream" });
        res.write(partial(adapter, kind));
        disconnect = () => res.destroy();
      });
      const route = fixture.guard.register(fixture.baseUrl, "offline-private-key", adapter);
      const declaration = { kind: "text", adapter, model: "offline-stream-fixture", baseUrl: route.baseUrl,
        retry: { maxRetries: 3, initialDelayMs: 1, maxDelayMs: 1 } };
      const router = new RouteRouter(parseConfig({
        defaultRoutes: { chat: "main", code: "main", office: "main" },
        routes: { main: { ...declaration, fallbackRouteIds: ["fallback"] }, fallback: declaration },
      }));
      try {
        await assert.rejects(router.complete({ routeId: "main", messages: [], tools: [] }, delta => {
          if (delta.type === "text" || delta.type === "tool-arguments") {
            assert.ok(disconnect); disconnect();
          }
        }), (error: unknown) => {
          assert.ok(error instanceof Error && "started" in error);
          assert.equal(error.started, true);
          return true;
        });
        assert.equal(calls, 1, "已输出请求不能自动重放或切备用供应商");
        assert.equal(route.failureCode, "UPSTREAM_RESPONSE_INTERRUPTED");
      } finally { route.release(); }
      await fixture.assertClean();
    });
  }

  test(`${adapter} 缺终态最多恢复3次，仍不得发布成功，每次独立记录未知计量`, { timeout: 15000 }, async context => {
    const actualTimeout = globalThis.setTimeout;
    context.mock.method(globalThis, "setTimeout", (callback: (...args: unknown[]) => void, ms?: number, ...args: unknown[]) =>
      actualTimeout(callback, ms === 2_000 || ms === 4_000 || ms === 8_000 ? 5 : ms, ...args));
    let calls = 0;
    const fixture = await harness(context, (_body, _req, res) => {
      calls++; res.writeHead(200, { "Content-Type": "text/event-stream" }); res.end(partial(adapter, "text"));
    });
    await fixture.runner.run(request(`u_native_eof_${adapter.replaceAll("-", "_")}`, fixture.baseUrl, adapter));
    assert.equal(calls, 4);
    assert.equal(fixture.results[0]?.body.status, "failed");
    assert.match(String(fixture.results[0]?.body.error), /without a terminal status/);
    const billing = billingCallbacks(fixture.callbacks);
    assert.equal(billing.authorized.length, 4);
    assert.equal(billing.recorded.length, 4);
    assert.ok(billing.recorded.every(item => item.outcome.status === "unknown"));
    assert.equal(new Set(billing.authorized.map(charge => charge.id)).size, 4);
    await fixture.assertClean();
  });
}

test("无输出的瞬时失败由原生 SDK 有界重试，成功清旧诊断且 usage 原值结算", { timeout: 15000 }, async context => {
  let calls = 0;
  const fixture = await harness(context, (_body, _req, res) => {
    calls++;
    if (calls === 1) {
      res.writeHead(503, { "Content-Type": "application/json", "retry-after-ms": "1" });
      res.end(JSON.stringify({ error: { message: "offline-private-key should never escape" } }));
      return;
    }
    res.writeHead(200, { "Content-Type": "text/event-stream" });
    res.end(event("response.completed", { response: {
      id: "native-stream-completed", status: "completed",
      output: [{ type: "message", role: "assistant", content: [{ type: "output_text", text: "完成" }] }],
      usage: { input_tokens: 100, output_tokens: 7, input_tokens_details: { cached_tokens: 20 } },
    } }));
  });
  const unitId = "u_native_stream_retry";
  await fixture.runner.run(request(unitId, fixture.baseUrl));
  assert.equal(calls, 2);
  assertResult(fixture.results[0]?.body, unitId, "完成");
  const billing = billingCallbacks(fixture.callbacks);
  assert.deepEqual(billing.recorded.map(item => item.outcome.status), ["unknown", "settled"]);
  assert.deepEqual(billing.recorded.at(-1)?.outcome.tokens, { input: 80, output: 7, cacheRead: 20, cacheWrite: 0 });
  await fixture.assertClean();
});

test("持续限流由SDK最多重试3次，UnitRunner 仅输出白名单失败码", { timeout: 15000 }, async context => {
  let calls = 0;
  const fixture = await harness(context, (_body, _req, res) => {
    calls++; res.writeHead(429, { "Content-Type": "application/json", "retry-after-ms": "1" });
    res.end(JSON.stringify({ error: { message: "offline-private-key" } }));
  });
  await fixture.runner.run(request("u_native_stream_rate_limit", fixture.baseUrl));
  assert.equal(calls, 4);
  assert.equal(fixture.results[0]?.body.error, "UPSTREAM_RATE_LIMITED");
  assert.equal(fixture.results[0]?.body.status, "failed");
  assert.equal(billingCallbacks(fixture.callbacks).authorized.length, 4);
  await fixture.assertClean();
});

test("脱敏后的非2xx原结构仍由SDK识别上下文错误并修整", { timeout: 15000 }, async context => {
  let calls = 0;
  let repairs = 0;
  const fixture = await harness(context, (_body, _req, res) => {
    calls++;
    if (calls === 1) {
      res.writeHead(400, { "Content-Type": "application/json" });
      res.end(JSON.stringify({ error: { code: "context_length_exceeded", message: "offline-private-key vendor details" } }));
      return;
    }
    res.writeHead(200, { "Content-Type": "text/event-stream" });
    res.end(event("response.completed", { response: {
      id: "context-repaired", status: "completed", output: [], usage: { input_tokens: 3, output_tokens: 0 },
    } }));
  });
  const route = fixture.guard.register(fixture.baseUrl, "offline-private-key", "openai-responses");
  const router = RouteRouter.create(parseConfig({
    defaultRoutes: { chat: "main", code: "main", office: "main" },
    routes: { main: { kind: "text", adapter: "openai-responses", model: "offline", baseUrl: route.baseUrl,
      retry: { maxRetries: 0 } } },
  }), { repairContext: async request => { repairs++; return request; } });
  try {
    const response = await router.complete({ routeId: "main", messages: [], tools: [] });
    assert.equal(response.stopReason, "stop");
    assert.equal(calls, 2);
    assert.equal(repairs, 1);
    assert.equal(route.failureCode, null);
  } finally { route.release(); }
  await fixture.assertClean();
});

test("成功HTTP流内的错误由SDK处理，连接密钥进入原生脱敏域且不留在恢复文件", { timeout: 30000 }, async context => {
  let calls = 0;
  const fixture = await harness(context, (_body, _req, res) => {
    calls++; res.writeHead(200, { "Content-Type": "text/event-stream" });
    res.end(event("response.failed", { response: {
      id: "in-band-failure", status: "failed", output: [],
      error: { code: "server_error", message: "vendor reflected offline-private-key" },
      usage: { input_tokens: 3, output_tokens: 0 },
    } }));
  });
  fixture.faults.failRecords = true;
  await assert.rejects(fixture.runner.run(request("u_native_stream_secret", fixture.baseUrl)));
  assert.equal(calls, 1);
  for (const file of await fixture.savedFiles()) {
    assert.equal((await readFile(file)).includes(Buffer.from("offline-private-key")), false, "恢复文件不得保留连接 Key");
  }
  fixture.faults.failRecords = false;
  await fixture.recover();
  assert.equal(calls, 1);
  assert.equal(fixture.results[0]?.body.status, "failed");
  assert.equal(JSON.stringify(fixture.results).includes("offline-private-key"), false);
  await fixture.assertClean();
});

test("取消原生流时中断上游，保留 cancelled，不改成供应商失败", { timeout: 15000 }, async context => {
  let announce: (() => void) | undefined;
  const started = new Promise<void>(resolve => { announce = resolve; });
  let closed: Promise<unknown[]> | undefined;
  let calls = 0;
  const fixture = await harness(context, (_body, _req, res) => {
    calls++; closed = once(res, "close");
    res.writeHead(200, { "Content-Type": "text/event-stream" }); res.write(partial("openai-responses", "text"));
    announce?.();
  });
  const unitId = "u_native_stream_cancel";
  const running = fixture.runner.run(request(unitId, fixture.baseUrl));
  await started;
  assert.equal(fixture.runner.cancel(unitId), true);
  await running;
  assert.ok(closed); await closed;
  assert.equal(calls, 1);
  assert.equal(fixture.results[0]?.body.status, "cancelled");
  assert.notEqual(fixture.results[0]?.body.error, "UPSTREAM_RESPONSE_INTERRUPTED");
  await fixture.assertClean();
});
