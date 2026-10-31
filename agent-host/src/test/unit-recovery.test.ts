import assert from "node:assert/strict";
import { mkdir, readFile } from "node:fs/promises";
import { test } from "node:test";
import { parseUnitRequest } from "../contracts.js";
import { createReceipt, saveReceipt, unitDirectory } from "../unit-receipt.js";
import { billingCallbacks, harness } from "./sdk-test-harness.js";

function complete(response: import("node:http").ServerResponse): void {
  response.writeHead(200, { "Content-Type": "text/event-stream" });
  response.end(`data: ${JSON.stringify({ choices: [{ index: 0, delta: { role: "assistant", content: "完成" }, finish_reason: null }] })}\n\n`
    + `data: ${JSON.stringify({ choices: [{ index: 0, delta: {}, finish_reason: "stop" }] })}\n\n`
    + `data: ${JSON.stringify({ choices: [], usage: { prompt_tokens: 10, completion_tokens: 2, total_tokens: 12 } })}\n\ndata: [DONE]\n\n`);
}

function request(unitId: string, baseUrl: string) {
  return parseUnitRequest({ unitId, unitToken: "sdk-test-unit", billingAccount: "user:42", purpose: "CHAT",
    instructions: "回复", text: "测试", maxSteps: 1, tools: [],
    route: { adapter: "openai-completions", model: "fixture", baseUrl, apiKey: "sdk-fixture-key", contextWindow: 32000, maxOutputTokens: 4096 } });
}

test("核实运行中的单元不会重复启动模型或重放工具", { timeout: 15_000 }, async context => {
  let calls = 0, release = () => {};
  let started!: () => void;
  const ready = new Promise<void>(resolve => { started = resolve; });
  const fixture = await harness(context, (_body, _request, response) => {
    calls++; release = () => complete(response); started();
  });
  const pending = fixture.runner.run(request("u_recovery_active", fixture.baseUrl));
  await ready;
  try {
    for (const state of [await fixture.runner.recoveryState("u_recovery_active"), await fixture.runner.recoverUnit("u_recovery_active")]) {
      assert.equal(state.state, "RUNNING"); assert.equal(state.executionEnded, false);
    }
    assert.equal((await fixture.runner.stopWaiting("u_recovery_active")).state, "RUNNING");
    assert.equal(calls, 1);
  } finally { release(); await pending; }
  await fixture.assertClean();
});

test("结果投递断线可按原单元立即核实重投，不增加模型调用或费用", { timeout: 15_000 }, async context => {
  let calls = 0;
  const fixture = await harness(context, (_body, _request, response) => { calls++; complete(response); });
  fixture.faults.failResults = true;
  const unitId = "u_recovery_receipt";
  await assert.rejects(fixture.runner.run(request(unitId, fixture.baseUrl)));
  assert.deepEqual(await fixture.runner.recoveryState(unitId), { unitId, state: "DELIVERY_PENDING", executionEnded: true, billingConfirmed: true });
  assert.equal((await fixture.runner.stopWaiting(unitId)).state, "DELIVERY_PENDING");
  fixture.faults.failResults = false;
  assert.deepEqual(await fixture.runner.recoverUnit(unitId), { unitId, state: "DELIVERED", executionEnded: true, billingConfirmed: true });
  assert.equal(calls, 1);
  assert.equal(billingCallbacks(fixture.callbacks).authorized.length, 1);
  assert.equal(fixture.results.length, 2);
  await fixture.assertClean();
});

test("宿主中断后的收据仅恢复账单和中断终态，不重建模型请求", { timeout: 15_000 }, async context => {
  const fixture = await harness(context, () => assert.fail("receipt recovery must not call a model"));
  const unitId = "u_recovery_restart", dir = unitDirectory(fixture.unitsRoot, unitId);
  await mkdir(dir);
  await saveReceipt(dir, createReceipt(request(unitId, fixture.baseUrl)));
  assert.equal((await fixture.runner.recoverUnit(unitId)).state, "DELIVERED");
  assert.equal(fixture.results[0]?.body.status, "interrupted");
  assert.equal(billingCallbacks(fixture.callbacks).authorized.length, 0);
  await fixture.assertClean();
});

test("缺失本机回执只表示无法确认，不证明请求未发送", async context => {
  const fixture = await harness(context, () => assert.fail("status lookup must not call a model"));
  const unitId = "u_recovery_missing";
  assert.deepEqual(await fixture.runner.recoveryState(unitId), { unitId, state: "UNAVAILABLE", executionEnded: false, billingConfirmed: false });
  assert.equal((await fixture.runner.recoverUnit(unitId)).state, "UNAVAILABLE");
  await fixture.assertClean();
});

test("显式结束失联单元留下持久屏障，重启后也不接收迟到原请求", async context => {
  const fixture = await harness(context, () => assert.fail("stopped unit must never call a model"));
  const unitId = "u_recovery_stop_waiting";
  const stopped = { unitId, state: "STOPPED", executionEnded: true, billingConfirmed: false };
  assert.deepEqual(await fixture.runner.stopWaiting(unitId), stopped);
  assert.deepEqual(await fixture.runner.stopWaiting(unitId), stopped);
  const marker = await readFile(unitDirectory(fixture.unitsRoot, unitId) + "/stopped.json", "utf8");
  assert.deepEqual(Object.keys(JSON.parse(marker)).sort(), ["stoppedAt", "unitId", "version"]);
  await fixture.recover();
  assert.deepEqual(await fixture.runner.recoveryState(unitId), stopped);
  assert.deepEqual(await fixture.runner.recoverUnit(unitId), stopped);
  await assert.rejects(fixture.runner.run(request(unitId, fixture.baseUrl)), /正在运行或等待回执/);
  assert.equal(fixture.results.length, 0);
  assert.equal(billingCallbacks(fixture.callbacks).authorized.length, 0);
});
