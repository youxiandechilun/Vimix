import assert from "node:assert/strict";
import { setTimeout as delay } from "node:timers/promises";
import { test } from "node:test";
import { parseUnitRequest } from "../contracts.js";
import { harness, object } from "./sdk-test-harness.js";

test("分析单元给转写工具更长的有界时间，普通对话仍按 SDK 原截止时间取消", { timeout: 15_000 }, async context => {
  // 将 15/20 分钟截止时间缩到 0.5/4 秒测试窗口；真实 HTTP、SDK 调度和取消链路保持不变。
  const actualTimeout = globalThis.setTimeout;
  const deadlines: number[] = [];
  context.mock.method(globalThis, "setTimeout", (callback: (...args: unknown[]) => void, ms?: number, ...args: unknown[]) => {
    if (ms !== undefined && ms >= 800_000 && ms <= 1_200_000) {
      deadlines.push(ms);
      return actualTimeout(callback, ms > 1_000_000 ? 4000 : 500, ...args);
    }
    return actualTimeout(callback, ms, ...args);
  });
  const fixture = await harness(context, (body, _request, response) => {
    assert.ok(Array.isArray(body.messages));
    const hasToolResult = body.messages.map(object).some(message => message.role === "tool");
    const delta = hasToolResult ? { role: "assistant", content: "转写工具完成" }
      : { role: "assistant", tool_calls: [{ index: 0, id: "call-project", type: "function", function: { name: "vimix_project_get", arguments: "{}" } }] };
    const frame = (value: object, finish: string | null) => `data: ${JSON.stringify({
      id: "chat-timeout", object: "chat.completion.chunk", model: body.model,
      choices: [{ index: 0, delta: value, finish_reason: finish }],
    })}\n\n`;
    response.writeHead(200, { "Content-Type": "text/event-stream" });
    response.end(frame(delta, null) + frame({}, hasToolResult ? "stop" : "tool_calls") + "data: [DONE]\n\n");
  });
  let toolCalls = 0;
  fixture.beforeToolReply(async () => { toolCalls++; await delay(1000); });
  for (const purpose of ["ANALYSIS", "CHAT"] as const) {
    await fixture.runner.run(parseUnitRequest({
      unitId: `u_deadline_${purpose}`, unitToken: "sdk-test-unit", billingAccount: "user:42", purpose,
      instructions: "先读取项目，再回复。", text: "检查工具执行时限", maxSteps: 3, tools: ["vimix_project_get"],
      route: { adapter: "openai-completions", model: "deadline-fixture", baseUrl: fixture.baseUrl,
        apiKey: "sdk-fixture-key", contextWindow: 32000, maxOutputTokens: 4096 },
    }));
  }
  assert.equal(toolCalls, 2, "两个单元都已实际发起后端工具 HTTP 请求");
  assert.ok(deadlines.includes(1_200_000), "分析单元有 20 分钟截止时间");
  assert.ok(deadlines.includes(900_000), "普通对话保留 SDK 默认 15 分钟截止时间");
  assert.equal(fixture.results[0]?.body.status, "completed");
  assert.equal(fixture.results[0]?.body.finalText, "转写工具完成");
  assert.equal(fixture.results[1]?.body.status, "failed");
  assert.match(String(fixture.results[1]?.body.error), /timeout|time limit/i);
  await fixture.assertClean();
});
