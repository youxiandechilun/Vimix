import assert from "node:assert/strict";
import { test } from "node:test";
import { parseUnitRequest } from "../contracts.js";
import { assertResult, billingCallbacks, event, harness, object } from "./sdk-test-harness.js";

test("原生计费覆盖 Anthropic 预载Skill、业务工具及两次真实请求，回传前清理正文", { timeout: 30000 }, async context => {
  const skillName = "creator-sdk-regression";
  const skillText = "只根据项目资料撰写，结尾使用青瓷杯。";
  const finalText = "已读取创作规则与项目资料：青瓷杯。";
  let modelCalls = 0;
  const fixture = await harness(context, (body, request, response) => {
    modelCalls++;
    assert.equal(request.url, "/v1/messages");
    assert.equal(request.headers["x-api-key"], "sdk-fixture-key");
    assert.equal(request.headers.authorization, undefined);
    assert.equal(body.model, "sdk-fixture-anthropic");
    assert.equal(body.stream, true);
    assert.ok(Array.isArray(body.tools));
    const toolNames = body.tools.map(value => object(value).name);
    assert.deepEqual(toolNames.sort(), ["skill_resource_read", "vimix_project_get"]);
    assert.ok(JSON.stringify(body.system).includes(skillText), "已采用规则正文在首轮原生预载");
    assert.ok(Array.isArray(body.messages));
    if (modelCalls > 1) {
      const last = object(body.messages.at(-1));
      assert.equal(last.role, "user");
      assert.ok(Array.isArray(last.content));
      const toolResult = last.content.map(object).find(block => block.type === "tool_result");
      assert.ok(toolResult);
      assert.equal(toolResult.tool_use_id, "call-project");
      assert.notEqual(toolResult.is_error, true);
      assert.ok(JSON.stringify(toolResult.content).includes("本机夹具项目：青瓷杯"));
    }
    assert.ok(modelCalls <= 2, "不应为重复读取Skill增加模型请求");
    const tool = { id: "call-project", name: "vimix_project_get", input: {} };
    const isTool = modelCalls < 2;
    const content = isTool
      ? event("content_block_start", { index: 0, content_block: { type: "tool_use", ...tool, input: {} } })
        + event("content_block_delta", { index: 0, delta: { type: "input_json_delta", partial_json: JSON.stringify(tool.input) } })
      : event("content_block_start", { index: 0, content_block: { type: "text", text: "" } })
        + event("content_block_delta", { index: 0, delta: { type: "text_delta", text: finalText } });
    response.writeHead(200, { "Content-Type": "text/event-stream" });
    response.end(event("message_start", { message: {
      id: `message-${modelCalls}`, type: "message", role: "assistant", model: body.model, content: [],
      usage: { input_tokens: modelCalls * 100, output_tokens: 0, cache_read_input_tokens: modelCalls * 10, cache_creation_input_tokens: modelCalls * 3 },
    } }) + content + event("content_block_stop", { index: 0 })
      + event("message_delta", { delta: { stop_reason: isTool ? "tool_use" : "end_turn" }, usage: { output_tokens: modelCalls * 7 } })
      + event("message_stop"));
  });
  const unitId = "u_sdk_anthropic";
  await fixture.runner.run(parseUnitRequest({
    unitId, unitToken: "sdk-test-unit", billingAccount: "user:42", purpose: "CHAT", instructions: "使用已加载规则，直接读取项目并回复。", text: "介绍项目商品", maxSteps: 4,
    tools: ["vimix_project_get"], inlineSkills: [{ name: skillName,
      source: `---\nname: ${skillName}\ndescription: SDK 回归测试规则\nversion: 1.0.0\n---\n\n${skillText}\n` }],
    route: { adapter: "anthropic-messages", model: "sdk-fixture-anthropic", baseUrl: fixture.baseUrl,
      apiKey: "sdk-fixture-key", contextWindow: 32000, maxOutputTokens: 4096 },
  }));
  await fixture.assertClean();
  assert.equal(modelCalls, 2);
  assert.equal(fixture.results.length, 1);
  assertResult(fixture.results[0]?.body, unitId, finalText);
  const billing = billingCallbacks(fixture.callbacks);
  assert.equal(billing.authorized.length, 2);
  assert.equal(billing.recorded.length, 2);
  assert.equal(new Set(billing.authorized.map(charge => charge.id)).size, 2, "每次真实供应商请求必须有独立计费幂等键");
  assert.deepEqual(billing.recorded.map(({ charge }) => charge.id), billing.authorized.map(charge => charge.id));
  assert.deepEqual(billing.recorded.map(({ outcome }) => ({ status: outcome.status, revision: outcome.revision, tokens: outcome.tokens })),
    [1, 2].map(step => ({ status: "settled", revision: 1,
      tokens: { input: step * 100, output: step * 7, cacheRead: step * 10, cacheWrite: step * 3 } })));
  assert.deepEqual(fixture.callbacks.filter(callback => !callback.pathname.includes("/billing/")
    && !callback.pathname.endsWith("/chat-stream")).map(callback => callback.pathname), [
    `/internal/agent/units/${unitId}/tools/vimix_project_get`, `/internal/agent/units/${unitId}/result`,
  ]);
  assert.ok(fixture.callbacks.some(callback => callback.pathname.endsWith("/chat-stream")));
  const mainTraces = fixture.traces.filter(trace => trace.startsWith("skills:"));
  const upstreamTraces = fixture.traces.filter(trace => trace.startsWith("upstream-timing:"));
  assert.equal(mainTraces.length, 1);
  assert.equal(upstreamTraces.length, 1);
  assert.equal(fixture.traces.length, mainTraces.length + upstreamTraces.length);
  assert.ok(!mainTraces[0]?.includes("skill_load"));
  assert.ok(mainTraces[0]?.includes("vimix_project_get"));
  const timing = object(JSON.parse(upstreamTraces[0]!.slice("upstream-timing:".length)));
  assert.equal(timing.requestCount, 2);
  assert.equal(timing.omittedRequests, 0);
  assert.ok(Array.isArray(timing.requests));
  assert.equal(timing.requests.length, 2);
  for (const item of timing.requests) {
    const request = object(item);
    assert.equal(request.outcome, "completed");
    assert.equal(request.responseStatus, 200);
    assert.equal(request.failure, null);
    assert.ok(Object.entries(request).every(([key, value]) => key === "outcome" || key === "failure"
      || value === null || typeof value === "number"), "传输诊断仅保留数值、空值和固定终态");
  }
  const traces = fixture.traces.join("\n");
  for (const privateValue of [skillText, finalText, "本机夹具项目：青瓷杯", "介绍项目商品",
    "sdk-fixture-key", "sdk-test-unit", "sdk-test-internal"]) {
    assert.equal(traces.includes(privateValue), false, "诊断不能包含请求、回复、工具正文或凭据");
  }
});

test("Responses 缺失 usage 时通过原生计费投递 unknown，最终结果不再携带 usage", { timeout: 30000 }, async context => {
  let modelCalls = 0;
  const finalText = "Responses 本机协议检查完成。";
  const fixture = await harness(context, (body, request, response) => {
    modelCalls++;
    assert.equal(request.url, "/v1/responses");
    assert.equal(request.headers.authorization, "Bearer sdk-fixture-key");
    assert.equal(body.model, "sdk-fixture-responses");
    response.writeHead(200, { "Content-Type": "text/event-stream" });
    response.end(event("response.completed", { response: {
      id: "response-fixture", status: "completed",
      output: [{ type: "message", role: "assistant", content: [{ type: "output_text", text: finalText }] }],
    } }));
  });
  const unitId = "u_sdk_responses";
  await fixture.runner.run(parseUnitRequest({
    unitId, unitToken: "sdk-test-unit", billingAccount: "user:42", purpose: "CHAT", instructions: "直接回复", text: "检查连接", maxSteps: 2,
    route: { adapter: "openai-responses", model: "sdk-fixture-responses", baseUrl: fixture.baseUrl,
      apiKey: "sdk-fixture-key", contextWindow: 32000, maxOutputTokens: 4096 },
  }));
  await fixture.assertClean();
  assert.equal(modelCalls, 1);
  assert.equal(fixture.results.length, 1);
  assertResult(fixture.results[0]?.body, unitId, finalText);
  const billing = billingCallbacks(fixture.callbacks);
  assert.equal(billing.authorized.length, 1);
  assert.equal(billing.recorded.length, 1);
  assert.equal(billing.recorded[0]?.charge.id, billing.authorized[0]?.id);
  assert.equal(billing.recorded[0]?.outcome.status, "unknown");
  assert.equal(billing.recorded[0]?.outcome.revision, 1);
  assert.equal(billing.recorded[0]?.outcome.tokens, undefined);
  assert.deepEqual(fixture.callbacks.filter(callback => !callback.pathname.includes("/billing/")
    && !callback.pathname.endsWith("/chat-stream")).map(callback => callback.pathname),
    [`/internal/agent/units/${unitId}/result`]);
});
