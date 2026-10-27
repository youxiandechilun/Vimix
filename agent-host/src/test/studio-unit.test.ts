import assert from "node:assert/strict";
import { test } from "node:test";
import { parseUnitRequest } from "../contracts.js";
import { assertResult, billingCallbacks, harness } from "./sdk-test-harness.js";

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
