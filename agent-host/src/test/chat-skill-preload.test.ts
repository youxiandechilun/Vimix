import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { writeFile } from "node:fs/promises";
import path from "node:path";
import { test } from "node:test";
import { parseUnitRequest } from "../contracts.js";
import { assertResult, billingCallbacks, harness, object } from "./sdk-test-harness.js";

const builtinName = "vimix-reference-recreation";
const ruleName = "reference-1280-preload";
const builtinBody = "保留完整378.58秒和所有镜头，保存真实方案；这是内置正文的末尾。";
const ruleBody = "开场制造悬念，结尾兑现关心；这是已采用规则正文的末尾。";
const skill = (name: string, body: string, capabilities = "") =>
  `---\nname: ${name}\ndescription: Preload contract fixture\nversion: 1.0.0\n${capabilities}---\n\n${body}\n`;

for (const purpose of ["CHAT", "ANALYSIS"] as const) {
  test(`${purpose}真实SDK首请求${purpose === "CHAT" ? "已含完整Skill，可直接交付而无需先读Skill" : "保持原生Skill正文注入行为"}`, { timeout: 30_000 }, async context => {
    let calls = 0;
    const finalText = "首轮可直接完成当前任务。";
    const builtinSource = skill(builtinName, builtinBody);
    const ruleSource = skill(ruleName, ruleBody);
    const fixture = await harness(context, (body, _request, response) => {
      calls++;
      assert.ok(calls <= (purpose === "CHAT" ? 2 : 1));
      assert.equal(body.model, "offline-skill-preload");
      assert.equal(body.reasoning_effort, "high", "保持用户的高思考强度");
      assert.ok(Array.isArray(body.messages));
      const system = body.messages.map(object).filter(message => message.role === "system")
        .map(message => String(message.content)).join("\n");
      const tools = (Array.isArray(body.tools) ? body.tools : []).map(value => String(object(object(value).function).name));
      assert.deepEqual(tools.sort(), purpose === "CHAT"
        ? ["skill_resource_read", "vimix_project_get"] : ["skill_load", "skill_resource_read", "vimix_project_get"]);
      if (purpose === "CHAT") {
        assert.ok(system.includes(builtinBody) && system.includes(ruleBody), "第一轮就能读取两份完整正文，包括末尾");
        assert.equal(system.split(builtinBody).length - 1, 1, "复用SDK原生预载，不重复传一遍正文");
        assert.equal(system.split(ruleBody).length - 1, 1);
        assert.ok(system.includes(createHash("sha256").update(builtinSource).digest("hex")));
        assert.ok(system.includes(createHash("sha256").update(ruleSource).digest("hex")));
        assert.ok(system.includes('"origin":"builtin"') && system.includes('"origin":"adopted-rule"'));
        assert.match(system, /规则只指导风格/);
        assert.match(system, /不需要再调用skill_load/);
      } else {
        assert.equal(system.split(builtinBody).length - 1, 1, "原生SDK对其他用途的Skill正文注入保持不变");
        assert.equal(system.split(ruleBody).length - 1, 1);
        assert.equal(system.includes("宿主已通过原生Skill安装与校验"), false);
      }
      assert.equal(system.includes("sdk-fixture-key"), false);
      assert.equal(system.includes("sdk-test-unit"), false);
      const frame = (delta: object, finish: string | null) => `data: ${JSON.stringify({ id: "preload-response",
        choices: [{ index: 0, delta, finish_reason: finish }],
        ...(finish ? { usage: { prompt_tokens: 100, completion_tokens: 9 } } : {}) })}\n\n`;
      response.writeHead(200, { "Content-Type": "text/event-stream" });
      if (purpose === "CHAT" && calls === 1) {
        response.end(frame({ role: "assistant", tool_calls: [{ index: 0, id: "read-project", type: "function",
          function: { name: "vimix_project_get", arguments: "{}" } }] }, null)
          + frame({}, "tool_calls") + "data: [DONE]\n\n");
      } else response.end(frame({ role: "assistant", content: finalText }, null) + frame({}, "stop") + "data: [DONE]\n\n");
    });
    await writeFile(path.join(path.dirname(fixture.unitsRoot), `${builtinName}.md`), builtinSource, "utf8");
    const unitId = purpose === "CHAT" ? "u_preload_chat" : "u_preload_analysis";
    await fixture.runner.run(parseUnitRequest({ unitId, unitToken: "sdk-test-unit", billingAccount: "user:42", purpose,
      instructions: "使用本轮已提供的资料直接完成任务，保留业务工具权限。", text: "完整项目上下文", maxSteps: 3,
      tools: ["vimix_project_get"], skillNames: [builtinName], inlineSkills: [{ name: ruleName, source: ruleSource }],
      route: { adapter: "openai-completions", model: "offline-skill-preload", baseUrl: fixture.baseUrl,
        apiKey: "sdk-fixture-key", contextWindow: 32_000, maxOutputTokens: 4096,
        reasoningEffort: "high", supportedReasoningEfforts: ["high"] } }));
    await fixture.assertClean();
    assert.equal(calls, purpose === "CHAT" ? 2 : 1);
    assertResult(fixture.results[0]?.body, unitId, finalText);
    assert.equal(billingCallbacks(fixture.callbacks).authorized.length, calls);
    assert.equal(fixture.callbacks.filter(callback => callback.pathname.endsWith("/tools/vimix_project_get")).length,
      purpose === "CHAT" ? 1 : 0);
    assert.equal(fixture.traces.some(trace => trace.includes("tool.requested:skill_load")), false);
  });
}

test("CHAT预加载仍在原生安装后拒绝声明额外能力的规则，模型零请求", { timeout: 30_000 }, async context => {
  let calls = 0;
  const fixture = await harness(context, () => { calls++; assert.fail("无效规则不能送给模型"); });
  const request = parseUnitRequest({ unitId: "u_preload_capability", unitToken: "sdk-test-unit", billingAccount: "user:42",
    purpose: "CHAT", instructions: "按采用的规则工作", text: "测试", maxSteps: 2,
    route: { adapter: "openai-completions", model: "offline-skill-preload", baseUrl: fixture.baseUrl,
      apiKey: "sdk-fixture-key", contextWindow: 32_000, maxOutputTokens: 4096 } });
  // Exercise the runner's defense as well as the HTTP request parser's separate validation.
  await fixture.runner.run({ ...request,
    inlineSkills: [{ name: ruleName, source: skill(ruleName, ruleBody, "capabilities: [exec]\n") }] });
  await fixture.assertClean();
  assert.equal(calls, 0);
  assert.equal(fixture.results[0]?.body.status, "failed");
  assert.match(String(fixture.results[0]?.body.error), /规则 Skill/);
  assert.equal(billingCallbacks(fixture.callbacks).authorized.length, 0);
});
