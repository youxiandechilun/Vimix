import assert from "node:assert/strict";
import { readFile, writeFile } from "node:fs/promises";
import path from "node:path";
import { test } from "node:test";
import { parseUnitRequest } from "../contracts.js";
import { assertResult, billingCallbacks, harness, object } from "./sdk-test-harness.js";

function frame(delta: object, finish: string | null = null): string {
  return `data: ${JSON.stringify({ id: "detailed-shot", choices: [{ index: 0, delta, finish_reason: finish }],
    ...(finish ? { usage: { prompt_tokens: 100, completion_tokens: 30 } } : {}) })}\n\n`;
}

test("详细静态首帧和独立动作提示经真实SDK分片参数与业务HTTP完整保存", { timeout: 15_000 }, async context => {
  const firstFramePrompt = "0秒静态首帧：人物甲与人物乙保持各自绑定参考的完整身份。"
    + "人物甲在画面左前方，人物乙在右后方；青瓷杯由甲持有，杯口朝上，桌面留有放杯空间。".repeat(28)
    + "首帧末尾标记：甲仍持杯，人物乙尚未接触杯子。";
  const prompt = "固定中景，保持两人视线轴与屏幕左右关系。"
    + "0至2秒甲缓慢向桌面降低杯子；2至4秒杯底接触桌面后甲逐步松手；4至6秒甲收回手，杯子稳定留在桌面。".repeat(40)
    + "动作末尾标记：杯子由甲放下，乙未接杯，不添加对白。";
  assert.ok(firstFramePrompt.length > 1000 && firstFramePrompt.length <= 2000);
  assert.ok(prompt.length > 2000 && prompt.length <= 4000);
  const shot = { durationSec: 6, visual: "甲将青瓷杯放在桌面，乙在右后方观看。", prompt, execution: {
    transition: "REBUILD", scene: "桌边", camera: "固定中景，平视，保留甲的手与桌面", firstFramePrompt,
    startState: "甲在左前方持杯，乙在右后方，杯子尚未触桌", endState: "杯子在桌面，甲已松手收回", motionRequired: true,
    continuity: { type: "DIRECT", fromScene: "桌边", toScene: "桌边", cause: "按用户要求放下杯子", result: "甲放好杯子，乙未接杯" },
    speech: [], effects: [], acceptance: ["可见杯底接触桌面后甲再松手，角色身份与前后关系保持"] } };
  const args = { startShot: 1, finalBatch: true, title: "详细提示传递回归", targetDurationSec: 6, shots: [shot] };
  const skillName = "vimix-reference-recreation";
  const source = await readFile(new URL("../../skills/vimix-reference-recreation.md", import.meta.url), "utf8");
  let calls = 0;
  const fixture = await harness(context, (body, _request, response) => {
    calls++;
    const system = (body.messages as unknown[]).map(object).filter(message => message.role === "system")
      .map(message => String(message.content)).join("\n");
    assert.ok(system.includes("0秒静态画面") && system.includes("动作先后或连续性"));
    assert.ok(system.includes("不为凑细节另造服装、道具、天气或剧情"));
    assert.ok(system.includes("重点描述相对首帧发生的变化"));
    response.writeHead(200, { "Content-Type": "text/event-stream" });
    if (calls === 1) {
      const save = (body.tools as unknown[]).map(value => object(object(value).function))
        .find(tool => tool.name === "vimix_plan_save_batch");
      assert.ok(save);
      const properties = object(object(object(object(save.parameters).properties).shots).items).properties;
      const execution = object(object(object(properties).execution).properties);
      assert.equal(object(execution.firstFramePrompt).maxLength, 2000);
      assert.equal(object(object(properties).prompt).maxLength, 4000);
      const serialized = JSON.stringify(args);
      const split = Math.floor(serialized.length / 2);
      response.end(frame({ tool_calls: [{ index: 0, id: "save-detailed", type: "function", function: {
        name: "vimix_plan_save_batch", arguments: serialized.slice(0, split) } }] })
        + frame({ tool_calls: [{ index: 0, function: { arguments: serialized.slice(split) } }] }, "tool_calls")
        + "data: [DONE]\n\n");
    } else {
      assert.equal(calls, 2);
      response.end(frame({ content: "详细方案已保存。" }, "stop") + "data: [DONE]\n\n");
    }
  });
  await writeFile(path.join(path.dirname(fixture.unitsRoot), `${skillName}.md`), source);
  const unitId = "u_detailed_shot_prompt";
  await fixture.runner.run(parseUnitRequest({ unitId, unitToken: "sdk-test-unit", billingAccount: "user:42", purpose: "CHAT",
    instructions: "根据已确认角色与动作保存完整详细方案。", text: "离线长提示词传递测试", tools: ["vimix_plan_save_batch"],
    skillNames: [skillName], maxSteps: 3, route: { adapter: "openai-completions", model: "offline-detailed-shot",
      baseUrl: fixture.baseUrl, apiKey: "sdk-fixture-key", contextWindow: 32000, maxOutputTokens: 4096 } }));
  const saves = fixture.callbacks.filter(callback => callback.pathname.endsWith("/tools/vimix_plan_save_batch"));
  assert.equal(saves.length, 1);
  assert.deepEqual(saves[0]?.body, args, "首帧与动态提示末尾及全部中段都不能被摘要或截断替代");
  assertResult(fixture.results[0]?.body, unitId, "详细方案已保存。");
  assert.equal(calls, 2);
  assert.deepEqual(billingCallbacks(fixture.callbacks).recorded.map(item => item.outcome.status), ["settled", "settled"]);
  await fixture.assertClean();
});
