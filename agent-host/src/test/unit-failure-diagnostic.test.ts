import assert from "node:assert/strict";
import { test } from "node:test";
import { unitFailureDiagnostic } from "../unit-failure-diagnostic.js";
import { parseUnitRequest } from "../contracts.js";
import { harness } from "./sdk-test-harness.js";

test("失败诊断区分已知协议、上游、预算和时限，永不复制错误原文", () => {
  const cases = [
    ["Provider stream ended without a terminal status", "MISSING_TERMINAL_RESPONSE"],
    ["No conclusive terminal usage received", "MISSING_TERMINAL_RESPONSE"],
    ["Unexpected token at JSON position 12", "INVALID_TOOL_OR_RESPONSE_JSON"],
    ["Tool arguments must be a JSON object", "INVALID_TOOL_OR_RESPONSE_JSON"],
    ["Provider HTTP 503: private upstream body", "UPSTREAM_UNAVAILABLE"],
    ["Provider HTTP 429: private upstream body", "UPSTREAM_RATE_LIMITED"],
    ["Run time limit reached", "TIME_LIMIT"],
    ["billing authorization denied", "BILLING_OR_BUDGET"],
    ["opaque private reasoning https://private.invalid/?token=secret", "UNCLASSIFIED"],
  ];
  for (const [error, category] of cases) {
    const result = unitFailureDiagnostic("failed", error);
    assert.equal(result.category, category);
    assert.equal(result.errorCharacters, error!.length);
    assert.equal(JSON.stringify(result).includes("private"), false);
    assert.deepEqual(Object.keys(result).sort(), ["category", "errorCharacters", "status"]);
  }
});

test("未知状态和任意错误对象不能通过诊断字段带出凭据或正文", () => {
  assert.deepEqual(unitFailureDiagnostic("private-user-output", { message: "private-secret" }),
    { status: "unknown", category: "UNCLASSIFIED", errorCharacters: 0 });
  const error = new Error("private-secret");
  assert.deepEqual(unitFailureDiagnostic("interrupted", error),
    { status: "interrupted", category: "UNCLASSIFIED", errorCharacters: error.message.length });
});

test("真实SDK流中语义失败且usage未知时保留原账单，只回传固定待核说明而不重发", async context => {
  let calls = 0;
  const fixture = await harness(context, (_body, _request, response) => {
    calls++;
    response.writeHead(200, { "Content-Type": "text/event-stream" });
    response.end('data: {"id":"failure-test","choices":[{"index":0,"delta":{"content":"测试公开回复"},"finish_reason":null}]}\n\n'
      + 'data: {"error":{"code":"invalid_request_error","message":"private-protocol-secret https://private.invalid"}}\n\n');
  });
  await fixture.runner.run(parseUnitRequest({ unitId: "u_analysis_failure_diagnostic", unitToken: "sdk-test-unit", billingAccount: "user:42",
    purpose: "ANALYSIS", instructions: "测试失败诊断", text: "仅测试", maxSteps: 2,
    route: { adapter: "openai-completions", model: "test-model", baseUrl: fixture.baseUrl, apiKey: "private-upstream-key",
      acceptsImages: false, contextWindow: 32000, maxOutputTokens: 1024, reasoningEffort: null, supportedReasoningEfforts: [] } }));
  assert.equal(calls, 1);
  assert.equal(fixture.results[0]?.body.error, "UPSTREAM_USAGE_UNCONFIRMED");
  assert.equal(fixture.results[0]?.body.status, "failed");
  const records = fixture.callbacks.filter(call => call.pathname.endsWith("/billing/record"));
  assert.equal(records.length, 1);
  assert.equal((records[0]?.body.outcome as Record<string, unknown>).status, "unknown");
  const diagnostic = fixture.traces.find(trace => trace.startsWith("unit-failure:"));
  assert.ok(diagnostic);
  assert.equal(JSON.parse(diagnostic.slice("unit-failure:".length)).uncertainBillingCalls, 1);
  assert.equal(fixture.traces.join(" ").includes("private-protocol-secret"), false);
  assert.equal(fixture.traces.join(" ").includes("https://private.invalid"), false);
  await fixture.assertClean();
});
