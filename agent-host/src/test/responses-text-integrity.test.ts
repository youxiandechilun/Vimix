import assert from "node:assert/strict";
import { test } from "node:test";
import { parseUnitRequest } from "../contracts.js";
import { assertResult, billingCallbacks, event, harness } from "./sdk-test-harness.js";

function request(unitId: string, baseUrl: string) {
  return parseUnitRequest({
    unitId, unitToken: "sdk-test-unit", billingAccount: "user:42", purpose: "CHAT",
    instructions: "直接回复", text: "本机分段响应检查", maxSteps: 2,
    route: { adapter: "openai-responses", model: "sdk-fixture-responses", baseUrl,
      apiKey: "sdk-fixture-key", contextWindow: 32000, maxOutputTokens: 4096 },
  });
}

function message(index: number, text: string) {
  return { id: `message-${index}`, type: "message", role: "assistant", status: "completed",
    content: [{ type: "output_text", text, annotations: [] }] };
}

function delta(index: number, text: string): string {
  return event("response.output_text.delta", {
    item_id: `message-${index}`, output_index: index, content_index: 0, delta: text,
  });
}

function completed(output: ReturnType<typeof message>[]): string {
  return event("response.completed", { response: {
    id: "response-text-integrity", status: "completed", output,
    usage: { input_tokens: 100, output_tokens: 7, input_tokens_details: { cached_tokens: 20 } },
  } });
}

test("固定 SDK 按输出归属合并交错文本，宿主只执行和结算一次", { timeout: 30000 }, async context => {
  let modelCalls = 0;
  const fixture = await harness(context, (_body, _request, response) => {
    modelCalls++;
    response.writeHead(200, { "Content-Type": "text/event-stream" });
    response.end(delta(0, "A") + delta(1, "B") + delta(0, "C")
      + event("response.output_text.done", { item_id: "message-0", output_index: 0, content_index: 0, text: "AC" })
      + event("response.output_item.done", { output_index: 0, item: message(0, "AC") })
      + event("response.output_item.done", { output_index: 1, item: message(1, "B") })
      + completed([message(0, "AC"), message(1, "B")]));
  });
  const unitId = "u_responses_interleaved";
  await fixture.runner.run(request(unitId, fixture.baseUrl));
  await fixture.assertClean();
  assert.equal(modelCalls, 1);
  assert.equal(fixture.results.length, 1);
  assertResult(fixture.results[0]?.body, unitId, "ACB");
  const billing = billingCallbacks(fixture.callbacks);
  assert.equal(billing.authorized.length, 1);
  assert.equal(billing.recorded.length, 1);
  assert.equal(billing.recorded[0]?.outcome.status, "settled");
  assert.deepEqual(billing.recorded[0]?.outcome.tokens, { input: 80, output: 7, cacheRead: 20, cacheWrite: 0 });
});

test("固定 SDK 拒绝文本归属矛盾，不把错误结果发布为成功或重发模型", { timeout: 30000 }, async context => {
  let modelCalls = 0;
  const fixture = await harness(context, (_body, _request, response) => {
    modelCalls++;
    response.writeHead(200, { "Content-Type": "text/event-stream" });
    response.end(delta(1, "A") + delta(0, "B") + completed([message(0, "A"), message(1, "B")]));
  });
  await fixture.runner.run(request("u_responses_conflicting", fixture.baseUrl));
  await fixture.assertClean();
  assert.equal(modelCalls, 1);
  assert.equal(fixture.results.length, 1);
  assert.equal(fixture.results[0]?.body.status, "failed");
  assert.equal(fixture.results[0]?.body.cleaned, true);
  const billing = billingCallbacks(fixture.callbacks);
  assert.equal(billing.authorized.length, 1);
  assert.equal(billing.recorded.length, 1);
  assert.equal(billing.recorded[0]?.outcome.status, "unknown");
});
