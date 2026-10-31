import assert from "node:assert/strict";
import { setTimeout as delay } from "node:timers/promises";
import { test } from "node:test";
import { parseUnitRequest } from "../contracts.js";
import { assertResult, harness, object } from "./sdk-test-harness.js";

function frame(delta: object, finish: string | null = null): string {
  return `data: ${JSON.stringify({ id: "process-stream", choices: [{ index: 0, delta, finish_reason: finish }],
    ...(finish ? { usage: { prompt_tokens: 100, completion_tokens: 30 } } : {}) })}\n\n`;
}
async function until(condition: () => boolean, description: string): Promise<void> {
  for (let i = 0; i < 300; i++) { if (condition()) return; await delay(10); }
  assert.fail(description);
}

test("真实SDK+Host HTTP在参数尚未结束/尚未保存时逐镜显示WRITING，并继续完整公开回复", { timeout: 12_000 }, async context => {
  const shot = (n: number) => ({ durationSec: 6, prompt: `公开动作${n}：将杯子平稳放下。`, execution: {
    transition: "REBUILD", scene: "桌边", camera: "固定中景", firstFramePrompt: `公开首帧${n}：杯子在手中。`,
    startState: "手持杯子", endState: "杯子在桌面", motionRequired: true,
    continuity: { type: "DIRECT", fromScene: "桌边", toScene: "桌边", cause: "接上前镜", result: "放好杯子" },
    speech: [], effects: [], acceptance: ["杯子确实被放到桌面"] },
  });
  let finishArguments: (() => void) | undefined;
  let finishReply: (() => void) | undefined;
  let calls = 0;
  const fixture = await harness(context, (_body, _req, response) => {
    calls++; response.writeHead(200, { "Content-Type": "text/event-stream" });
    if (calls === 1) {
      response.write(frame({ tool_calls: [{ index: 0, id: "call-preview", type: "function", function: {
        name: "vimix_plan_save_batch", arguments: '{"startShot":1,"finalBatch":true,"title":"公开短方案","targetDurationSec":12,"shots":[' + JSON.stringify(shot(1)),
      } }] }));
      finishArguments = () => response.end(frame({ tool_calls: [{ index: 0, function: { arguments: "," + JSON.stringify(shot(2)) + "]}" } }] }, "tool_calls") + "data: [DONE]\n\n");
    } else {
      response.write(frame({ content: "公开回复第一段。" }));
      finishReply = () => response.end(frame({ content: "公开回复完整结尾。" }, "stop") + "data: [DONE]\n\n");
    }
  });
  const unitId = "u_public_process_http";
  const running = fixture.runner.run(parseUnitRequest({ unitId, unitToken: "sdk-test-unit", billingAccount: "user:42", purpose: "CHAT",
    instructions: "先分批保存，再公开说明。", text: "本机过程投影测试", maxSteps: 3, tools: ["vimix_plan_save_batch"],
    route: { adapter: "openai-completions", model: "offline-process", baseUrl: fixture.baseUrl, apiKey: "sdk-fixture-key",
      contextWindow: 32000, maxOutputTokens: 4096 } }));
  context.after(() => { fixture.runner.cancel(unitId); });
  const snapshots = () => fixture.callbacks.filter(value => value.pathname.endsWith("/chat-stream")).map(value => value.body);
  await until(() => snapshots().some(value => {
    const process = object(value.process); return process.draft !== null && object(process.draft).shots instanceof Array
      && (object(process.draft).shots as unknown[]).length === 1;
  }), "应在参数未结束时收到第一镜业务预览");
  assert.equal(fixture.callbacks.filter(value => value.pathname.includes("/tools/")).length, 0);
  assert.equal(fixture.results.length, 0);
  const preview = object(object(snapshots().at(-1)?.process).draft);
  assert.equal(preview.savedShots, 0); assert.equal(preview.complete, false);
  assert.equal(object((preview.shots as unknown[])[0]).state, "WRITING");
  assert.ok(finishArguments); finishArguments();
  await until(() => Boolean(finishReply), "保存后进入公开回复阶段");
  await until(() => snapshots().some(value => JSON.stringify(value.messages).includes("公开回复第一段。")), "回复正文仍逐块到达");
  assert.equal(fixture.results.length, 0);
  assert.ok(snapshots().some(value => {
    const draft = object(value.process).draft; return draft !== null && object(draft).savedShots === 2;
  }));
  assert.ok(finishReply); finishReply(); await running;
  assertResult(fixture.results[0]?.body, unitId, "公开回复第一段。公开回复完整结尾。");
  const final = object(snapshots().at(-1)?.process);
  assert.ok((final.activities as unknown[]).every(item => object(item).status !== "RUNNING"));
  assert.ok((final.activities as unknown[]).some(item => object(item).label === "本轮已完成"));
  assert.equal((final.activities as unknown[]).some(item => object(item).label === "本轮未完成"), false);
  assert.equal(object(final.draft).complete, true);
  assert.equal(calls, 2);
  await fixture.assertClean();
});
