import assert from "node:assert/strict";
import { readFile, writeFile } from "node:fs/promises";
import path from "node:path";
import { test } from "node:test";
import { parseUnitRequest } from "../contracts.js";
import { harness, object } from "./sdk-test-harness.js";

test("快速总体方案以小工具保存粗段落，保留高思考且不暴露媒体与逐镜工具", { timeout: 15000 }, async context => {
  let requests = 0;
  const fixture = await harness(context, (body, _request, response) => {
    requests++;
    assert.equal(body.reasoning_effort, "high");
    assert.equal(body.max_completion_tokens ?? body.max_tokens, 6000);
    assert.ok(Array.isArray(body.tools));
    assert.deepEqual(body.tools.map(value => object(object(value).function).name), ["vimix_story_plan_save"]);
    assert.ok(!JSON.stringify(body.messages).includes("data:image/"));
    const replied = (body.messages as unknown[]).some(value => object(value).role === "tool");
    const delta = replied ? { role: "assistant", content: "总体方案已保存，共2个段落。" }
      : { role: "assistant", tool_calls: [{ index: 0, id: "call-outline", type: "function", function: {
        name: "vimix_story_plan_save", arguments: JSON.stringify({ title: "两段故事", summary: "先相遇，再共同解决事件。",
          targetDurationSec: 378.58, aspectRatio: "9:16", segments: [
            { title: "相遇", content: "按既定剧本建立人物关系。", startSec: 0, endSec: 180 },
            { title: "事件与收束", content: "保留完整事件和已确认结局。", startSec: 180, endSec: 378.58 },
          ] }),
      } }] };
    const frame = (value: object, finish: string | null) => `data: ${JSON.stringify({ id: "quick-plan-fixture",
      object: "chat.completion.chunk", model: body.model, choices: [{ index: 0, delta: value, finish_reason: finish }] })}\n\n`;
    response.writeHead(200, { "Content-Type": "text/event-stream" });
    response.end(frame(delta, null) + frame({}, replied ? "stop" : "tool_calls") + "data: [DONE]\n\n");
  });
  await writeFile(path.join(path.dirname(fixture.unitsRoot), "vimix-quick-plan.md"),
    await readFile(new URL("../../skills/vimix-quick-plan.md", import.meta.url), "utf8"));
  await fixture.runner.run(parseUnitRequest({ unitId: "u_quick_plan", unitToken: "sdk-test-unit", billingAccount: "user:42",
    purpose: "CHAT", instructions: "直接使用本轮完整sourceScript保存总体方案。", text: "按确认的替换方案规划完整378.58秒故事。",
    tools: ["vimix_story_plan_save"], maxSteps: 20, skillNames: ["vimix-quick-plan"],
    route: { adapter: "openai-completions", model: "quick-plan-fixture", baseUrl: fixture.baseUrl,
      apiKey: "sdk-fixture-key", contextWindow: 32000, maxOutputTokens: 32000,
      reasoningEffort: "high", supportedReasoningEfforts: ["high"] },
  }));
  await fixture.assertClean();
  assert.equal(requests, 2);
  const saved = fixture.callbacks.filter(callback => callback.pathname.endsWith("/tools/vimix_story_plan_save"));
  assert.equal(saved.length, 1);
  assert.equal(saved[0]?.body.script, undefined, "原文由服务端冻结继承，不重抄全片");
  assert.equal(saved[0]?.body.shots, undefined, "总体方案阶段不输出详细镜头JSON");
  assert.equal(fixture.results[0]?.body.status, "completed");
});
