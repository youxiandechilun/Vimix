import assert from "node:assert/strict";
import { setTimeout as delay } from "node:timers/promises";
import { test } from "node:test";
import { parseUnitRequest, type TextAdapter } from "../contracts.js";
import { assertResult, billingCallbacks, event, harness, object } from "./sdk-test-harness.js";

function request(unitId: string, baseUrl: string, tools: string[] = [], adapter: TextAdapter = "openai-completions") {
  return parseUnitRequest({ unitId, unitToken: "sdk-test-unit", billingAccount: "user:42", purpose: "CHAT",
    instructions: "读取项目后直接回复。", text: "本机流式测试", maxSteps: 3, tools,
    route: { adapter, model: "offline-chat-stream", baseUrl, apiKey: "sdk-fixture-key",
      contextWindow: 32000, maxOutputTokens: 4096 } });
}

function frame(delta: object, finish: string | null = null): string {
  return `data: ${JSON.stringify({ id: "chat-stream", choices: [{ index: 0, delta, finish_reason: finish }],
    ...(finish ? { usage: { prompt_tokens: 100, completion_tokens: 7 } } : {}) })}\n\n`;
}

async function waitUntil(condition: () => boolean, label: string): Promise<void> {
  for (let index = 0; index < 300; index++) { if (condition()) return; await delay(10); }
  assert.fail(label);
}

function snapshots(callbacks: readonly { pathname: string; body: Record<string, unknown> }[]) {
  return callbacks.filter(callback => callback.pathname.endsWith("/chat-stream")).map(callback => callback.body);
}

function text(snapshot: Record<string, unknown>): string {
  assert.ok(Array.isArray(snapshot.messages));
  return snapshot.messages.map(value => String(object(value).text)).join("\n\n");
}

for (const adapter of ["openai-completions", "openai-responses", "anthropic-messages"] as const) {
  test(`${adapter} 原始小delta经SDK和宿主HTTP连续到达，未收到completed前每次正文都可见`, { timeout: 12_000 }, async context => {
    let write: ((text: string) => void) | undefined;
    let finish: (() => void) | undefined;
    let completeText = "";
    let calls = 0;
    const fixture = await harness(context, (body, _request, response) => {
      calls++;
      assert.equal(body.stream, true, "必须向原始模型请求流式响应");
      response.writeHead(200, { "Content-Type": "text/event-stream" });
      response.flushHeaders();
      if (adapter === "openai-responses") {
        response.write(event("response.output_item.added", { output_index: 0, item: { id: "reasoning", type: "reasoning", summary: [] } })
          + event("response.output_item.done", { output_index: 0, item: { id: "reasoning", type: "reasoning", summary: [] } })
          + event("response.output_item.added", { output_index: 1, item: { id: "message", type: "message", role: "assistant", content: [] } }));
      } else if (adapter === "anthropic-messages") {
        response.write(event("message_start", { message: { id: "anthropic", type: "message", role: "assistant", content: [],
          model: "offline-chat-stream", usage: { input_tokens: 100, output_tokens: 0 } } })
          + event("content_block_start", { index: 0, content_block: { type: "text", text: "" } }));
      }
      write = delta => {
        completeText += delta;
        response.write(adapter === "openai-completions" ? frame({ content: delta })
          : adapter === "openai-responses" ? event("response.output_text.delta", {
            output_index: 1, content_index: 0, item_id: "message", delta,
          }) : event("content_block_delta", { index: 0, delta: { type: "text_delta", text: delta } }));
      };
      finish = () => response.end(adapter === "openai-completions" ? frame({}, "stop") + "data: [DONE]\n\n"
        : adapter === "openai-responses" ? event("response.completed", { response: {
          id: "responses", status: "completed", usage: { input_tokens: 100, output_tokens: 7 }, output: [
            { id: "reasoning", type: "reasoning", summary: [] },
            { id: "message", type: "message", role: "assistant", content: [{ type: "output_text", text: completeText }] },
          ],
        } }) : event("content_block_stop", { index: 0 })
          + event("message_delta", { delta: { stop_reason: "end_turn" }, usage: { output_tokens: 7 } })
          + event("message_stop", {}));
    });
    const unitId = `u_small_delta_${adapter.replaceAll("-", "_")}`;
    const running = fixture.runner.run(request(unitId, fixture.baseUrl, [], adapter));
    context.after(() => { fixture.runner.cancel(unitId); });
    await waitUntil(() => Boolean(write), "上游流应已打开");
    let expected = "";
    for (const delta of ["真", "实", "🙂", "逐", "块"]) {
      await delay(45);
      write?.(delta); expected += delta;
      await waitUntil(() => snapshots(fixture.callbacks).some(value => text(value) === expected), "终态前应收到当前真实小块");
      assert.equal(fixture.results.length, 0, "不能依赖完整message或终态回调展示正文");
    }
    finish?.(); await running;
    assert.equal(calls, 1);
    assertResult(fixture.results[0]?.body, unitId, expected);
    assert.ok(snapshots(fixture.callbacks).filter(value => text(value)).length >= 5);
    assert.ok(fixture.traces.some(value => value.includes(" | chat-stream:")
      && JSON.parse(value.split(" | chat-stream:")[1] ?? "{}").deltaEvents >= 5));
    await fixture.assertClean();
  });
}

test("真实本机HTTP在模型完成前收到正文，工具完成后不再停在项目读取阶段", { timeout: 10_000 }, async context => {
  let calls = 0;
  let releaseTool: (() => void) | undefined;
  let finishModel: (() => void) | undefined;
  const fixture = await harness(context, (_body, _request, response) => {
    calls++;
    response.writeHead(200, { "Content-Type": "text/event-stream" });
    if (calls === 1) {
      response.end(frame({ tool_calls: [{ index: 0, id: "call-project", type: "function",
        function: { name: "vimix_project_get", arguments: "{}" } }] }, "tool_calls") + "data: [DONE]\n\n");
    } else {
      response.write(frame({ content: "实时第一段" }));
      finishModel = () => response.end(frame({ content: "，完整结尾" }, "stop") + "data: [DONE]\n\n");
    }
  });
  fixture.beforeToolReply(() => new Promise<void>(resolve => { releaseTool = resolve; }));
  const unitId = "u_chat_realtime_tool";
  const running = fixture.runner.run(request(unitId, fixture.baseUrl, ["vimix_project_get"]));
  await waitUntil(() => snapshots(fixture.callbacks).some(value => value.progressText === "正在读取项目信息…"), "应实时显示工具读取阶段");
  assert.equal(fixture.results.length, 0);
  releaseTool?.();
  await waitUntil(() => snapshots(fixture.callbacks).some(value => text(value).includes("实时第一段")), "模型尚未完成时必须已传送首段正文");
  const draft = snapshots(fixture.callbacks).at(-1);
  assert.ok(draft);
  assert.equal(draft.progressText, "正在生成回复…");
  assert.equal(fixture.results.length, 0);
  assert.equal(calls, 2);
  assert.equal(fixture.callbacks.filter(value => value.pathname.includes("/tools/")).length, 1);
  finishModel?.();
  await running;
  assertResult(fixture.results[0]?.body, unitId, "实时第一段，完整结尾");
  assert.equal(text(snapshots(fixture.callbacks).at(-1) ?? {}), "实时第一段，完整结尾");
  assert.equal(fixture.callbacks.some(value => String(value.body.text).includes("正在执行：vimix_project_get")), false);
  assert.equal(billingCallbacks(fixture.callbacks).authorized.length, 2);
  await fixture.assertClean();
});

test("CHAT断流自动恢复时先撤销失败草稿，完整快照不拼接两次模型尝试", { timeout: 15_000 }, async context => {
  let calls = 0;
  const fixture = await harness(context, (_body, _request, response) => {
    calls++;
    response.writeHead(200, { "Content-Type": "text/event-stream" });
    if (calls === 1) response.end(frame({ content: "失败尝试的半截内容" }));
    else response.end(frame({ content: "恢复后的完整回复" }, "stop") + "data: [DONE]\n\n");
  });
  const unitId = "u_chat_recovery_discard";
  await fixture.runner.run(request(unitId, fixture.baseUrl));
  assert.equal(calls, 2);
  assertResult(fixture.results[0]?.body, unitId, "恢复后的完整回复");
  const received = snapshots(fixture.callbacks);
  assert.ok(received.some(value => Array.isArray(value.messages) && value.messages.length === 0
    && String(value.progressText).includes("正在自动重连")));
  assert.equal(text(received.at(-1) ?? {}), "恢复后的完整回复");
  assert.ok(received.every(value => !text(value).includes("失败尝试的半截内容恢复后的完整回复")));
  const billing = billingCallbacks(fixture.callbacks);
  assert.equal(new Set(billing.authorized.map(charge => charge.runId)).size, 1);
  assert.deepEqual(billing.recorded.map(value => value.outcome.status), ["unknown", "settled"]);
  await fixture.assertClean();
});

test("草稿HTTP失败不重发模型或改变计费和正式结果", { timeout: 10_000 }, async context => {
  let calls = 0;
  const fixture = await harness(context, (_body, _request, response) => {
    calls++;
    response.writeHead(200, { "Content-Type": "text/event-stream" });
    response.end(frame({ content: "正式结果仍可完成" }, "stop") + "data: [DONE]\n\n");
  });
  fixture.faults.failStreams = true;
  const unitId = "u_chat_stream_http_fail";
  await fixture.runner.run(request(unitId, fixture.baseUrl));
  assert.equal(calls, 1);
  assert.ok(snapshots(fixture.callbacks).length > 0);
  assertResult(fixture.results[0]?.body, unitId, "正式结果仍可完成");
  const billing = billingCallbacks(fixture.callbacks);
  assert.equal(billing.authorized.length, 1);
  assert.deepEqual(billing.recorded.map(value => value.outcome.status), ["settled"]);
  await fixture.assertClean();
});

test("取消CHAT停止展示订阅和模型请求，终态后不再发送草稿", { timeout: 10_000 }, async context => {
  let calls = 0;
  const fixture = await harness(context, (_body, _request, response) => {
    calls++; response.writeHead(200, { "Content-Type": "text/event-stream" }); response.write(frame({ content: "取消前草稿" }));
  });
  const unitId = "u_chat_stream_cancel";
  const running = fixture.runner.run(request(unitId, fixture.baseUrl));
  await waitUntil(() => snapshots(fixture.callbacks).some(value => text(value).includes("取消前草稿")), "取消前应接收实时草稿");
  assert.equal(fixture.runner.cancel(unitId), true);
  await running;
  const count = snapshots(fixture.callbacks).length;
  await delay(150);
  assert.equal(snapshots(fixture.callbacks).length, count);
  assert.equal(calls, 1);
  assert.equal(fixture.results[0]?.body.status, "cancelled");
  await fixture.assertClean();
});
