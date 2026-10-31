import assert from "node:assert/strict";
import { setTimeout as delay } from "node:timers/promises";
import { test } from "node:test";
import { parseUnitRequest, type TextAdapter } from "../contracts.js";
import { assertResult, billingCallbacks, event, harness, object } from "./sdk-test-harness.js";

const adapters: readonly TextAdapter[] = ["openai-completions", "openai-responses", "anthropic-messages"];

function request(unitId: string, baseUrl: string, adapter: TextAdapter = "openai-responses", tools: string[] = []) {
  return parseUnitRequest({
    unitId, unitToken: "sdk-test-unit", billingAccount: "user:42", purpose: "ANALYSIS",
    instructions: "读取已完成工具结果后直接回复。", text: "离线恢复测试", maxSteps: 2, tools,
    route: { adapter, model: "offline-model-recovery", baseUrl, apiKey: "sdk-fixture-key",
      contextWindow: 32000, maxOutputTokens: 4096 },
  });
}

function partial(adapter: TextAdapter): string {
  if (adapter === "openai-responses") return event("response.output_text.delta", {
    output_index: 0, content_index: 0, item_id: "incomplete", delta: "失败草稿不应发布",
  });
  if (adapter === "openai-completions") return `data: ${JSON.stringify({ id: "incomplete", choices: [{
    index: 0, delta: { content: "失败草稿不应发布" }, finish_reason: null,
  }] })}\n\n`;
  return event("content_block_start", { index: 0, content_block: { type: "text", text: "失败草稿不应发布" } });
}

function completed(adapter: TextAdapter): string {
  if (adapter === "openai-responses") return event("response.completed", { response: {
    id: "recovered", status: "completed", output: [{ type: "message", role: "assistant", content: [{ type: "output_text", text: "恢复完成" }] }],
    usage: { input_tokens: 100, output_tokens: 7 },
  } });
  if (adapter === "openai-completions") return `data: ${JSON.stringify({ id: "recovered", choices: [{
    index: 0, delta: { content: "恢复完成" }, finish_reason: "stop",
  }], usage: { prompt_tokens: 100, completion_tokens: 7 } })}\n\ndata: [DONE]\n\n`;
  return event("message_start", { message: { id: "recovered", type: "message", role: "assistant", content: [],
    usage: { input_tokens: 100, output_tokens: 0 } } })
    + event("content_block_start", { index: 0, content_block: { type: "text", text: "恢复完成" } })
    + event("content_block_stop", { index: 0 })
    + event("message_delta", { delta: { stop_reason: "end_turn" }, usage: { output_tokens: 7 } }) + event("message_stop");
}

for (const adapter of adapters) {
  test(`${adapter} 断流后原单元自动恢复，失败草稿不发布，独立计量且不生成新任务`, { timeout: 15_000 }, async context => {
    let calls = 0;
    const fixture = await harness(context, (_body, _req, response) => {
      calls++;
      response.writeHead(200, { "Content-Type": "text/event-stream" });
      response.end(calls === 1 ? partial(adapter) : completed(adapter));
    });
    const unitId = `u_recover_${adapter.replaceAll("-", "_")}`;
    await fixture.runner.run(request(unitId, fixture.baseUrl, adapter));
    assert.equal(calls, 2);
    assert.equal(fixture.results.length, 1);
    assertResult(fixture.results[0]?.body, unitId, "恢复完成");
    const billing = billingCallbacks(fixture.callbacks);
    assert.equal(billing.authorized.length, 2);
    assert.equal(new Set(billing.authorized.map(charge => charge.runId)).size, 1);
    assert.equal(new Set(billing.authorized.map(charge => charge.id)).size, 2);
    assert.deepEqual(billing.recorded.map(item => item.outcome.status), ["unknown", "settled"]);
    const progress = fixture.callbacks.filter(call => call.pathname.endsWith("/events")).map(call => call.body.text);
    assert.ok(progress.includes("模型连接暂时中断，正在自动重连（第 1/3 次）"));
    assert.ok(progress.includes("模型连接已恢复，继续执行（已自动重连 1 次）"));
    assert.ok(fixture.traces[0]?.includes("model.recovery.completed:模型连接已恢复"));
    await fixture.assertClean();
  });

  test(`${adapter} 最后一帧JSON在EOF截断时仍恢复完整响应`, { timeout: 15_000 }, async context => {
    let calls = 0;
    const fixture = await harness(context, (_body, _req, response) => {
      calls++; response.writeHead(200, { "Content-Type": "text/event-stream" });
      response.end(calls === 1 ? partial(adapter) + 'data: {"unfinished":"split' : completed(adapter));
    });
    const unitId = `u_eof_json_${adapter.replaceAll("-", "_")}`;
    await fixture.runner.run(request(unitId, fixture.baseUrl, adapter));
    assert.equal(calls, 2);
    assertResult(fixture.results[0]?.body, unitId, "恢复完成");
    assert.deepEqual(billingCallbacks(fixture.callbacks).recorded.map(item => item.outcome.status), ["unknown", "settled"]);
    await fixture.assertClean();
  });
}

test("断流恢复遇预算拒绝立即停止，不绕过授权或丢掉原unknown用量", { timeout: 15_000 }, async context => {
  let calls = 0;
  const fixture = await harness(context, (_body, _req, response) => {
    calls++; fixture.faults.denyAuthorization = true;
    response.writeHead(200, { "Content-Type": "text/event-stream" }); response.end(partial("openai-responses"));
  });
  await fixture.runner.run(request("u_recovery_budget_stop", fixture.baseUrl));
  assert.equal(calls, 1);
  assert.equal(fixture.results[0]?.body.status, "failed");
  const outcomes = billingCallbacks(fixture.callbacks).recorded.map(item => item.outcome.status);
  assert.ok(outcomes.includes("unknown"));
  assert.equal(outcomes.includes("settled"), false);
  await fixture.assertClean();
});

test("恢复保留原工具结果，不重跑此前已成功的业务工具", { timeout: 15_000 }, async context => {
  let calls = 0;
  let originalContext: unknown;
  const fixture = await harness(context, (body, _req, response) => {
    calls++;
    response.writeHead(200, { "Content-Type": "text/event-stream" });
    if (calls === 1) {
      response.end(event("response.completed", { response: { id: "tool", status: "completed", output: [{
        type: "function_call", id: "tool-item", call_id: "call-project", name: "vimix_project_get", arguments: "{}",
      }], usage: { input_tokens: 100, output_tokens: 7 } } }));
      return;
    }
    assert.ok(Array.isArray(body.input));
    assert.ok(body.input.map(object).some(message => message.type === "function_call_output"));
    if (calls === 2) originalContext = body.input;
    else assert.deepEqual(body.input, originalContext, "只重发未完成模型步，失败草稿不进入上下文");
    response.end(calls === 2 ? partial("openai-responses") : completed("openai-responses"));
  });
  await fixture.runner.run(request("u_recover_tool_context", fixture.baseUrl, "openai-responses", ["vimix_project_get"]));
  assert.equal(calls, 3);
  assert.equal(fixture.callbacks.filter(call => call.pathname.includes("/tools/")).length, 1);
  assert.deepEqual(billingCallbacks(fixture.callbacks).recorded.map(item => item.outcome.status), ["settled", "unknown", "settled"]);
  assert.equal(fixture.results[0]?.body.finalText, "恢复完成");
  await fixture.assertClean();
});

test("传输断流恢复后遇完整语义矛盾保留新错误，不继承旧中断码或再次恢复", { timeout: 15_000 }, async context => {
  let calls = 0;
  const fixture = await harness(context, (_body, _request, response) => {
    calls++;
    response.writeHead(200, { "Content-Type": "text/event-stream" });
    if (calls === 1) {
      response.write(partial("openai-responses"));
      const disconnect = setTimeout(() => response.destroy(), 20);
      response.once("close", () => clearTimeout(disconnect));
    } else {
      assert.equal(calls, 2, "完整语义矛盾不能当作新的可恢复断流");
      response.end(event("response.output_text.delta", {
        output_index: 0, content_index: 0, item_id: "contradictory", delta: "已流式收到的文字",
      }) + event("response.completed", { response: {
        id: "contradictory", status: "completed", output: [{ type: "message", id: "contradictory", role: "assistant",
          content: [{ type: "output_text", text: "终态却替换成另一段文字" }] }], usage: { input_tokens: 100, output_tokens: 7 },
      } }));
    }
  });
  const unit = request("u_recovery_new_protocol_failure", fixture.baseUrl);
  await fixture.runner.run({ ...unit, purpose: "CHAT" });
  assert.equal(calls, 2);
  assert.equal(fixture.results[0]?.body.status, "failed");
  assert.match(String(fixture.results[0]?.body.error), /terminal text differs from streamed text/i);
  assert.notEqual(fixture.results[0]?.body.error, "UPSTREAM_RESPONSE_INTERRUPTED");
  const diagnostic = fixture.traces.find(trace => trace.startsWith("unit-failure:"));
  assert.ok(diagnostic);
  assert.equal(object(JSON.parse(diagnostic.slice("unit-failure:".length))).category, "STREAM_RESULT_MISMATCH");
  assert.equal(billingCallbacks(fixture.callbacks).authorized.length, 2);
  await fixture.assertClean();
});

test("真实网络断流后的恢复授权被拒绝时保留预算错误，不被旧网络错误覆盖", { timeout: 15_000 }, async context => {
  let calls = 0;
  const fixture = await harness(context, (_body, _request, response) => {
    calls++;
    fixture.faults.denyAuthorization = true;
    response.writeHead(200, { "Content-Type": "text/event-stream" });
    response.write(partial("openai-responses"));
    const disconnect = setTimeout(() => response.destroy(), 20);
    response.once("close", () => clearTimeout(disconnect));
  });
  const unit = request("u_network_recovery_budget_denied", fixture.baseUrl);
  await fixture.runner.run({ ...unit, purpose: "CHAT" });
  assert.equal(calls, 1, "授权拒绝后不得发出第二次模型请求");
  assert.equal(fixture.results[0]?.body.status, "failed");
  assert.match(String(fixture.results[0]?.body.error), /billing|授权|额度|预算/i);
  const diagnostic = fixture.traces.find(trace => trace.startsWith("unit-failure:"));
  assert.ok(diagnostic);
  assert.equal(object(JSON.parse(diagnostic.slice("unit-failure:".length))).category, "BILLING_OR_BUDGET");
  const timing = fixture.traces.find(trace => trace.startsWith("upstream-timing:"));
  assert.ok(timing);
  assert.equal(object(JSON.parse(timing.slice("upstream-timing:".length))).requestCount, 1);
  assert.ok(billingCallbacks(fixture.callbacks).recorded.some(item => item.outcome.status === "unknown"));
  await fixture.assertClean();
});

for (const purpose of ["CHAT", "STUDIO", "ANALYSIS"] as const) {
  test(`${purpose} 真实HTTP结构化预算拒绝穿过SDK包装后回传固定码并保留原unknown`, { timeout: 15_000 }, async context => {
    let calls = 0;
    const fixture = await harness(context, (_body, _request, response) => {
      calls++;
      fixture.faults.denyAuthorization = true;
      fixture.faults.authorizationCode = "TEXT_BUDGET_EXHAUSTED";
      response.writeHead(200, { "Content-Type": "text/event-stream" });
      response.write(partial("openai-responses"));
      const disconnect = setTimeout(() => response.destroy(), 20);
      response.once("close", () => clearTimeout(disconnect));
    });
    const unit = request(`u_coded_budget_${purpose.toLowerCase()}`, fixture.baseUrl);
    await fixture.runner.run({ ...unit, purpose });
    assert.equal(calls, 1);
    assert.equal(fixture.results[0]?.body.status, "failed");
    assert.equal(fixture.results[0]?.body.error, "TEXT_BUDGET_EXHAUSTED");
    const billing = billingCallbacks(fixture.callbacks);
    assert.equal(billing.authorized.length, 2, "第二次只有授权，不得发送新模型请求");
    assert.ok(billing.recorded.some(item => item.outcome.status === "unknown"));
    assert.equal(new Set(billing.authorized.map(item => item.runId)).size, 1);
    await fixture.assertClean();
  });
}

test("未知授权错误码沿用原reason，不把任意后端字段提升为公开固定码", { timeout: 15_000 }, async context => {
  let calls = 0;
  const fixture = await harness(context, (_body, _request, response) => {
    calls++;
    response.end(completed("openai-responses"));
  });
  fixture.faults.denyAuthorization = true;
  fixture.faults.authorizationCode = "unknown-private-code";
  const unit = request("u_unknown_billing_code", fixture.baseUrl);
  await fixture.runner.run({ ...unit, purpose: "CHAT" });
  assert.equal(calls, 0);
  assert.equal(fixture.results[0]?.body.status, "failed");
  assert.equal(fixture.results[0]?.body.error, "Billing refused: 测试账户额度不足");
  assert.equal(fixture.traces.join(" ").includes("unknown-private-code"), false);
  await fixture.assertClean();
});

test("等待自动恢复时取消原单元会停止后续请求，保留cancelled", { timeout: 10_000 }, async context => {
  let calls = 0;
  const fixture = await harness(context, (_body, _req, response) => {
    calls++; response.writeHead(200, { "Content-Type": "text/event-stream" }); response.end(partial("openai-responses"));
  });
  const unitId = "u_recover_cancel_wait";
  const running = fixture.runner.run(request(unitId, fixture.baseUrl));
  for (let polls = 0; polls < 100 && !fixture.callbacks.some(call => String(call.body.text).includes("正在自动重连")); polls++) await delay(10);
  assert.ok(fixture.callbacks.some(call => String(call.body.text).includes("正在自动重连")), "恢复等待期间应展示受控进度");
  assert.equal(fixture.runner.cancel(unitId), true);
  await running;
  assert.equal(calls, 1);
  assert.equal(fixture.results[0]?.body.status, "cancelled");
  await fixture.assertClean();
});
