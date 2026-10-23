import assert from "node:assert/strict";
import { readFile, writeFile } from "node:fs/promises";
import path from "node:path";
import { test } from "node:test";
import { parseUnitRequest } from "../contracts.js";
import { assertResult, billingCallbacks, event, harness, object } from "./sdk-test-harness.js";

const apiKey = "sdk-private-recovery-key-must-not-persist";
const finalText = "已完成需要可靠计费的本机测试。";

function request(unitId: string, baseUrl: string) {
  return parseUnitRequest({
    unitId, unitToken: "sdk-test-unit", billingAccount: "user:42", purpose: "CHAT",
    instructions: "直接回复", text: "执行本机测试", maxSteps: 2,
    route: { adapter: "openai-responses", model: "sdk-fixture-responses", baseUrl,
      apiKey, contextWindow: 32000, maxOutputTokens: 4096 },
  });
}

function completedResponse(): string {
  return event("response.completed", { response: {
    id: "response-native-billing", status: "completed",
    output: [{ type: "message", role: "assistant", content: [{ type: "output_text", text: finalText }] }],
    usage: { input_tokens: 100, output_tokens: 7, input_tokens_details: { cached_tokens: 20 } },
  } });
}

test("后端拒绝额度授权时不调用供应商，并确认 void 后清理", { timeout: 30000 }, async context => {
  let modelCalls = 0;
  const fixture = await harness(context, (_body, _request, response) => {
    modelCalls++;
    response.writeHead(200, { "Content-Type": "text/event-stream" });
    response.end(completedResponse());
  });
  fixture.faults.denyAuthorization = true;
  await fixture.runner.run(request("u_native_denied", fixture.baseUrl));
  assert.equal(modelCalls, 0, "额度授权必须先于任何供应商请求");
  const billing = billingCallbacks(fixture.callbacks);
  assert.equal(billing.authorized.length, 1);
  assert.equal(billing.recorded.length, 1);
  assert.equal(billing.recorded[0]?.charge.id, billing.authorized[0]?.id);
  assert.equal(billing.recorded[0]?.outcome.status, "void");
  assert.equal(billing.recorded[0]?.outcome.revision, 1);
  assert.equal(fixture.results[0]?.body.status, "failed");
  assert.equal(fixture.results[0]?.body.cleaned, true);
  assert.equal(fixture.results[0]?.body.usages, undefined);
  await fixture.assertClean();
});

test("计费投递失败保留账本，重建宿主仅重投同一 charge/revision，不重跑模型且不落盘 API Key", { timeout: 45000 }, async context => {
  let modelCalls = 0;
  const fixture = await harness(context, (_body, upstreamRequest, response) => {
    modelCalls++;
    assert.equal(upstreamRequest.headers.authorization, `Bearer ${apiKey}`);
    response.writeHead(200, { "Content-Type": "text/event-stream" });
    response.end(completedResponse());
  });
  const unitId = "u_native_record_retry";
  fixture.faults.failRecords = true;
  await assert.rejects(fixture.runner.run(request(unitId, fixture.baseUrl)));
  assert.equal(modelCalls, 1);
  assert.equal(fixture.results.length, 0, "未确认计费前不得发送完成回执");
  assert.equal(fixture.runner.activeCount(), 0);
  await assert.rejects(fixture.runner.run(request(unitId, fixture.baseUrl)), /正在运行或等待回执/);
  assert.equal(modelCalls, 1, "已有待确认账单的单元不得再次执行");
  const saved = await fixture.savedFiles();
  assert.ok(saved.some(file => file.split(path.sep).includes("sdk")), "未确认账单的 SQLite 必须保留");
  for (const file of saved) {
    assert.equal((await readFile(file)).includes(Buffer.from(apiKey)), false, `恢复数据包含模型凭据：${file}`);
  }
  const failedBilling = billingCallbacks(fixture.callbacks);
  assert.equal(failedBilling.authorized.length, 1);
  assert.ok(failedBilling.recorded.length > 0);
  const original = failedBilling.recorded[0];
  assert.ok(original);
  assert.equal(original.outcome.status, "settled");
  assert.deepEqual(original.outcome.tokens, { input: 80, output: 7, cacheRead: 20, cacheWrite: 0 },
    "SDK 的 OpenAI 原生 tokens 已减缓存，宿主应按原值传递");
  fixture.faults.failRecords = false;
  await fixture.recover();
  const restoredBilling = billingCallbacks(fixture.callbacks);
  assert.equal(modelCalls, 1, "恢复账单不得重跑模型");
  assert.equal(restoredBilling.authorized.length, 1, "恢复投递不得再次预占");
  assert.ok(restoredBilling.recorded.length > failedBilling.recorded.length);
  assert.deepEqual(restoredBilling.recorded.at(-1), original, "重投沿用幂等键、revision 与原始结果");
  assert.equal(fixture.results.length, 1);
  assertResult(fixture.results[0]?.body, unitId, finalText);
  await fixture.assertClean();
});

test("结果回传失败只保留轻量回执，重启后重投结果而不重复计费", { timeout: 45000 }, async context => {
  let modelCalls = 0;
  const fixture = await harness(context, (_body, _request, response) => {
    modelCalls++;
    response.writeHead(200, { "Content-Type": "text/event-stream" });
    response.end(completedResponse());
  });
  const unitId = "u_native_result_retry";
  fixture.faults.failResults = true;
  await assert.rejects(fixture.runner.run(request(unitId, fixture.baseUrl)));
  const saved = await fixture.savedFiles();
  assert.deepEqual(saved.map(file => path.relative(fixture.unitsRoot, file)), [path.join(unitId, "receipt.json")]);
  assert.equal((await readFile(saved[0]!, "utf8")).includes(apiKey), false);
  const billingBefore = billingCallbacks(fixture.callbacks);
  assert.equal(billingBefore.authorized.length, 1);
  assert.equal(billingBefore.recorded.length, 1);
  const attemptsBefore = fixture.results.length;
  assert.ok(attemptsBefore > 0);
  assertResult(fixture.results[0]?.body, unitId, finalText);
  fixture.faults.failResults = false;
  await fixture.recover();
  assert.equal(modelCalls, 1);
  assert.deepEqual(billingCallbacks(fixture.callbacks), billingBefore, "仅恢复结果回执时不得再次投递计费");
  assert.equal(fixture.results.length, attemptsBefore + 1);
  assert.deepEqual(fixture.results.at(-1)?.body, fixture.results[0]?.body);
  const callbacksAfterRecovery = fixture.callbacks.length;
  await fixture.recover();
  assert.equal(fixture.callbacks.length, callbacksAfterRecovery, "完成清理后再次恢复不应重投");
  await fixture.assertClean();
});

test("供应商重试的每次 attempt 均有独立 charge，失败结果与成功结果分别投递", { timeout: 30000 }, async context => {
  let modelCalls = 0;
  const fixture = await harness(context, (_body, _request, response) => {
    modelCalls++;
    if (modelCalls === 1) {
      response.writeHead(503, { "Content-Type": "application/json", "retry-after-ms": "1" });
      response.end(JSON.stringify({ error: { message: "测试供应商暂时过载" } }));
      return;
    }
    response.writeHead(200, { "Content-Type": "text/event-stream" });
    response.end(completedResponse());
  });
  const unitId = "u_native_provider_retry";
  await fixture.runner.run(request(unitId, fixture.baseUrl));
  const billing = billingCallbacks(fixture.callbacks);
  assert.equal(modelCalls, 2);
  assert.equal(billing.authorized.length, 2);
  assert.equal(billing.recorded.length, 2);
  assert.notEqual(billing.authorized[0]?.id, billing.authorized[1]?.id);
  assert.deepEqual(billing.recorded.map(value => value.charge.id), billing.authorized.map(value => value.id));
  assert.deepEqual(billing.recorded.map(value => value.outcome.status), ["unknown", "settled"]);
  assertResult(fixture.results[0]?.body, unitId, finalText);
  await fixture.assertClean();
});

test("模型结束后等待结果回执期间取消返回 false，不访问已关闭的 SDK", { timeout: 30000 }, async context => {
  const fixture = await harness(context, (_body, _request, response) => {
    response.writeHead(200, { "Content-Type": "text/event-stream" });
    response.end(completedResponse());
  });
  const unitId = "u_native_cancel_receipt";
  let notifyResult: () => void = () => undefined;
  let releaseReply: () => void = () => undefined;
  const resultReceived = new Promise<void>(resolve => { notifyResult = resolve; });
  const replyReleased = new Promise<void>(resolve => { releaseReply = resolve; });
  fixture.beforeResultReply(async () => {
    notifyResult();
    await replyReleased;
  });
  const running = fixture.runner.run(request(unitId, fixture.baseUrl));
  try {
    await Promise.race([resultReceived, running.then(() => { throw new Error("未等待结果回执便结束运行"); })]);
    assert.equal(fixture.runner.activeCount(), 1, "结果回执未确认前仍需占用活动单元");
    assert.doesNotThrow(() => {
      assert.equal(fixture.runner.cancel(unitId), false, "模型已完成，不能对已关闭的 SDK 执行取消");
    });
  } finally {
    releaseReply();
    await running;
  }
  assertResult(fixture.results[0]?.body, unitId, finalText);
  await fixture.assertClean();
});

test("中断时未保存终态结果，重建宿主仅恢复账单并回传 interrupted", { timeout: 30000 }, async context => {
  let modelCalls = 0;
  const fixture = await harness(context, (_body, _request, response) => {
    modelCalls++;
    response.writeHead(200, { "Content-Type": "text/event-stream" });
    response.end(completedResponse());
  });
  const unitId = "u_native_interrupted";
  fixture.faults.failRecords = true;
  await assert.rejects(fixture.runner.run(request(unitId, fixture.baseUrl)));
  assert.equal(fixture.results.length, 0);
  const billingBefore = billingCallbacks(fixture.callbacks);
  const receiptPath = path.join(fixture.unitsRoot, unitId, "receipt.json");
  const raw: unknown = JSON.parse(await readFile(receiptPath, "utf8"));
  const receipt = object(raw);
  assert.equal(receipt.billingConfirmed, false);
  await writeFile(receiptPath, JSON.stringify({ ...receipt, result: null }), "utf8");
  fixture.faults.failRecords = false;
  await fixture.recover();
  assert.equal(modelCalls, 1, "缺失终态结果也不得重新执行供应商请求");
  const billingAfter = billingCallbacks(fixture.callbacks);
  assert.deepEqual(billingAfter.authorized, billingBefore.authorized, "恢复时不得再次授权");
  assert.deepEqual(billingAfter.recorded.at(-1), billingBefore.recorded[0]);
  assert.equal(fixture.results.length, 1);
  const result = fixture.results[0]?.body;
  assert.ok(result);
  assert.equal(result.unitId, unitId);
  assert.equal(result.status, "interrupted");
  assert.equal(result.finalText, "");
  assert.equal(result.sdkRunId, null);
  assert.equal(result.cleaned, true);
  assert.equal(typeof result.error, "string");
  assert.equal(result.usages, undefined);
  await fixture.assertClean();
});
