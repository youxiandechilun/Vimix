import assert from "node:assert/strict";
import { test } from "node:test";
import { setTimeout as delay } from "node:timers/promises";
import { parseUnitRequest } from "../contracts.js";
import { assertResult, billingCallbacks, harness } from "./sdk-test-harness.js";
import { handleDevSimulator } from "../dev-simulator.js";

const studioOutputSchema = { type: "object", properties: {
  assets: { type: "array", items: { type: "object", properties: { name: { type: "string" } }, required: ["name"], additionalProperties: false } },
  warnings: { type: "array", items: { type: "string" } },
}, required: ["assets", "warnings"], additionalProperties: false };
const structuredRequest = (unitId: string) => ({ unitId, unitToken: "sdk-test-unit", billingAccount: "user:42", purpose: "STUDIO",
  instructions: "使用 submit_result 提交结构化结果，不调用其他工具。", text: "编排分镜", maxSteps: 1, tools: [], outputSchema: studioOutputSchema,
});
const fixtureRoute = (baseUrl: string) => ({ adapter: "openai-completions", model: "studio-fixture", baseUrl, apiKey: "sdk-fixture-key", contextWindow: 32000, maxOutputTokens: 4096 });
function outputFrame(model: unknown, delta: object, finish: string | null): string {
  return `data: ${JSON.stringify({ id: "studio-structured-fixture", object: "chat.completion.chunk", model,
    choices: [{ index: 0, delta, finish_reason: finish }] })}\n\n`;
}
function outputEnd(): string {
  return `data: ${JSON.stringify({ choices: [], usage: { prompt_tokens: 20, completion_tokens: 30, total_tokens: 50 } })}\n\ndata: [DONE]\n\n`;
}

test("工坊结构化结果由原生submit_result校验，公开附言不污染最终JSON或泄漏工具参数", { timeout: 30_000 }, async context => {
  const result = { assets: [{ name: "角色" }], warnings: [] }; let calls = 0;
  const fixture = await harness(context, (body, _request, response) => {
    calls++;
    const tools = body.tools as { function: { name: string; parameters: unknown } }[];
    assert.deepEqual(tools.map(tool => tool.function.name), ["submit_result"]);
    assert.deepEqual(tools[0]?.function.parameters, studioOutputSchema);
    response.writeHead(200, { "Content-Type": "text/event-stream" });
    response.end(outputFrame(body.model, { role: "assistant", content: "已完成，另附说明不属于结构化结果。", tool_calls: [{ index: 0, id: "output-1", type: "function",
      function: { name: "submit_result", arguments: JSON.stringify(result) } }] }, null) + outputFrame(body.model, {}, "tool_calls") + outputEnd());
  });
  await fixture.runner.run(parseUnitRequest({ ...structuredRequest("u_studio_output"), route: fixtureRoute(fixture.baseUrl) }));
  assert.equal(calls, 1); assertResult(fixture.results[0]?.body, "u_studio_output", JSON.stringify(result));
  assert.equal(billingCallbacks(fixture.callbacks).authorized.length, 1);
  assert.equal(fixture.callbacks.some(callback => callback.pathname.includes("/tools/") || callback.pathname.endsWith("/chat-stream")), false);
  assert.ok(fixture.callbacks.filter(callback => callback.pathname.endsWith("/events")).every(callback => !JSON.stringify(callback.body).includes("角色")));
  await fixture.assertClean();
});

for (const kind of ["missing", "invalid"] as const) test(`工坊${kind}结构化提交不能以公开文字降级成功`, { timeout: 30_000 }, async context => {
  let calls = 0;
  const fixture = await harness(context, (body, _request, response) => {
    calls++; response.writeHead(200, { "Content-Type": "text/event-stream" });
    const delta = kind === "missing" ? { role: "assistant", content: '{"assets":[],"warnings":[]} 完成' }
      : { role: "assistant", tool_calls: [{ index: 0, id: "bad-output", type: "function", function: { name: "submit_result", arguments: '{"assets":"not-an-array","warnings":[]}' } }] };
    response.end(outputFrame(body.model, delta, null) + outputFrame(body.model, {}, kind === "missing" ? "stop" : "tool_calls") + outputEnd());
  });
  await fixture.runner.run(parseUnitRequest({ ...structuredRequest(`u_studio_output_${kind}`), route: fixtureRoute(fixture.baseUrl) }));
  assert.equal(calls, 1); assert.equal(fixture.results[0]?.body.status, "failed"); assert.equal(fixture.results[0]?.body.finalText, "");
  await fixture.assertClean();
});

test("非法输出Schema在模型调用前由原生SDK拒绝", { timeout: 30_000 }, async context => {
  let calls = 0;
  const fixture = await harness(context, () => { calls++; assert.fail("Invalid Schema must not reach a model"); });
  await fixture.runner.run(parseUnitRequest({ ...structuredRequest("u_studio_invalid_schema"), outputSchema: { type: "object", properties: { field: { type: "not-a-json-type" } } }, route: fixtureRoute(fixture.baseUrl) }));
  assert.equal(calls, 0); assert.equal(fixture.results[0]?.body.status, "failed"); assert.equal(fixture.results[0]?.body.finalText, "");
  assert.equal(billingCallbacks(fixture.callbacks).authorized.length, 0); await fixture.assertClean();
});

test("结构化参数流中断后原生恢复当前步骤，只交付完整对象", { timeout: 20_000 }, async context => {
  let calls = 0;
  const result = { assets: [{ name: "角色" }], warnings: [] };
  const fixture = await harness(context, (body, _request, response) => {
    calls++; response.writeHead(200, { "Content-Type": "text/event-stream" });
    if (calls === 1) {
      response.write(outputFrame(body.model, { role: "assistant", tool_calls: [{ index: 0, id: "partial-output", type: "function", function: { name: "submit_result", arguments: '{"assets":[' } }] }, null));
      setTimeout(() => response.destroy(), 40);
    } else response.end(outputFrame(body.model, { role: "assistant", tool_calls: [{ index: 0, id: "complete-output", type: "function",
      function: { name: "submit_result", arguments: JSON.stringify(result) } }] }, null) + outputFrame(body.model, {}, "tool_calls") + outputEnd());
  });
  await fixture.runner.run(parseUnitRequest({ ...structuredRequest("u_studio_partial_output"), route: fixtureRoute(fixture.baseUrl) }));
  assert.equal(calls, 2); assertResult(fixture.results[0]?.body, "u_studio_partial_output", JSON.stringify(result));
  assert.equal(billingCallbacks(fixture.callbacks).authorized.length, 2);
  assert.deepEqual(billingCallbacks(fixture.callbacks).recorded.map(value => value.outcome.status), ["unknown", "settled"]);
  assert.equal(fixture.traces.some(trace => trace.includes("model.recovery.scheduled")), true); await fixture.assertClean();
});

test("开发模拟工坊也通过原生结构化工具提交对象而不返回格式兜底", { timeout: 30_000 }, async context => {
  let calls = 0;
  const schema = { type: "object", properties: { assets: { type: "array" }, warnings: { type: "array" } }, required: ["assets", "warnings"], additionalProperties: false };
  const fixture = await harness(context, (body, _request, response) => { calls++; void handleDevSimulator(response, body); });
  await fixture.runner.run(parseUnitRequest({ ...structuredRequest("u_studio_development_output"), outputSchema: schema,
    instructions: "单元用途：STUDIO\n使用submit_result提交。", text: JSON.stringify({ operation: "ASSETS", script: "林夏：你好。", assets: [] }),
    route: { ...fixtureRoute(fixture.baseUrl), isDev: true } }));
  assert.equal(calls, 1); assert.equal(fixture.results[0]?.body.status, "completed");
  const result = JSON.parse(String(fixture.results[0]?.body.finalText)); assert.ok(Array.isArray(result.assets)); assert.ok(result.assets.some((asset: {name: string}) => asset.name === "林夏"));
  await fixture.assertClean();
});

test("创作工坊 STUDIO 单元使用真实 SDK 计量回调并交付完整 JSON，不开放业务写工具", { timeout: 30000 }, async context => {
  const result = JSON.stringify({ assets: [{ kind: "character", name: "林夏", description: "原文未说明外观", sourceText: "林夏" }], warnings: [] });
  let calls = 0;
  const fixture = await harness(context, (body, _request, response) => {
    calls++;
    assert.ok(Array.isArray(body.messages));
    const tools = Array.isArray(body.tools) ? body.tools : [];
    assert.ok(!JSON.stringify(tools).includes("vimix_plan_save"));
    const frame = (delta: object, finish: string | null) => `data: ${JSON.stringify({ id: "studio-fixture", object: "chat.completion.chunk", model: body.model, choices: [{ index: 0, delta, finish_reason: finish }] })}\n\n`;
    response.writeHead(200, { "Content-Type": "text/event-stream" });
    response.end(frame({ role: "assistant", content: result }, null) + frame({}, "stop")
      + `data: ${JSON.stringify({ id: "studio-fixture", object: "chat.completion.chunk", model: body.model, choices: [], usage: { prompt_tokens: 30, completion_tokens: 50, total_tokens: 80, prompt_tokens_details: { cached_tokens: 0 } } })}\n\ndata: [DONE]\n\n`);
  });
  await fixture.runner.run(parseUnitRequest({ unitId: "u_studio_fixture", unitToken: "sdk-test-unit", billingAccount: "user:42", purpose: "STUDIO",
    instructions: "只返回结构化JSON，不调用工具。", text: JSON.stringify({ operation: "ASSETS", script: "林夏拿起信。" }), maxSteps: 4, tools: [],
    route: { adapter: "openai-completions", model: "studio-fixture", baseUrl: fixture.baseUrl, apiKey: "sdk-fixture-key", contextWindow: 32000, maxOutputTokens: 4096 } }));
  await fixture.assertClean();
  assert.equal(calls, 1);
  assertResult(fixture.results[0]?.body, "u_studio_fixture", result);
  const billing = billingCallbacks(fixture.callbacks);
  assert.equal(billing.authorized.length, 1);
  assert.equal(billing.recorded.length, 1);
  assert.equal(fixture.callbacks.some(callback => callback.pathname.includes("/tools/")), false);
  assert.equal(fixture.callbacks.some(callback => callback.pathname.endsWith("/chat-stream")), false);
});

test("工坊持续输出超过原五分钟响应界限仍交付一次完整结果", { timeout: 15_000 }, async context => {
  const original = AbortSignal.timeout.bind(AbortSignal), deadlines: number[] = [];
  context.mock.method(AbortSignal, "timeout", (ms: number) => {
    if (ms === 300_000 || ms === 600_000) { deadlines.push(ms); return original(ms === 300_000 ? 150 : 1500); }
    return original(ms);
  });
  let calls = 0;
  const fixture = await harness(context, (body, _request, response) => {
    calls++;
    const frame = (delta: object, finish: string | null) => `data: ${JSON.stringify({ id: "slow-studio", object: "chat.completion.chunk", model: body.model,
      choices: [{ index: 0, delta, finish_reason: finish }] })}\n\n`;
    response.writeHead(200, { "Content-Type": "text/event-stream" });
    response.write(frame({ role: "assistant", content: '{"assets":[],' }, null));
    void (async () => {
      await delay(120); response.write(frame({ content: '"warnings":' }, null));
      await delay(120); response.end(frame({ content: '[]}' }, null) + frame({}, "stop")
        + `data: ${JSON.stringify({ choices: [], usage: { prompt_tokens: 20, completion_tokens: 20, total_tokens: 40 } })}\n\ndata: [DONE]\n\n`);
    })();
  });
  await fixture.runner.run(parseUnitRequest({ unitId: "u_studio_slow_active", unitToken: "sdk-test-unit", billingAccount: "user:42", purpose: "STUDIO",
    instructions: "返回完整JSON。", text: "编排分镜", maxSteps: 2, tools: [],
    route: { adapter: "openai-completions", model: "slow-studio", baseUrl: fixture.baseUrl, apiKey: "sdk-fixture-key", contextWindow: 32000, maxOutputTokens: 4096 } }));
  assert.equal(calls, 1); assert.ok(deadlines.includes(600_000)); assert.equal(deadlines.includes(300_000), false);
  assert.equal(fixture.results[0]?.body.status, "completed"); assert.equal(fixture.results[0]?.body.finalText, '{"assets":[],"warnings":[]}');
  await fixture.assertClean();
});

test("工坊部分JSON中断后有界恢复，重试仍使用独立真实计量", { timeout: 20_000 }, async context => {
  let calls = 0;
  const fixture = await harness(context, (body, _request, response) => {
    calls++; response.writeHead(200, { "Content-Type": "text/event-stream" });
    if (calls === 1) {
      response.write(outputFrame(body.model, { role: "assistant", content: '{"shots":[' }, null));
      setTimeout(() => response.destroy(), 40);
    } else response.end(outputFrame(body.model, { role: "assistant", content: '{"shots":[]}' }, null)
      + outputFrame(body.model, {}, "stop") + outputEnd());
  });
  await fixture.runner.run(parseUnitRequest({ unitId: "u_studio_partial_no_replay", unitToken: "sdk-test-unit", billingAccount: "user:42", purpose: "STUDIO",
    instructions: "返回完整JSON。", text: "编排分镜", maxSteps: 2, tools: [],
    route: { adapter: "openai-completions", model: "partial-studio", baseUrl: fixture.baseUrl, apiKey: "sdk-fixture-key", contextWindow: 32000, maxOutputTokens: 4096 } }));
  assert.equal(calls, 2); assertResult(fixture.results[0]?.body, "u_studio_partial_no_replay", '{"shots":[]}');
  assert.equal(billingCallbacks(fixture.callbacks).authorized.length, 2);
  assert.equal(fixture.traces.some(trace => trace.includes("model.recovery.scheduled")), true);
  await fixture.assertClean();
});
