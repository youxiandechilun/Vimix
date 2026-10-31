import assert from "node:assert/strict";
import { EventEmitter } from "node:events";
import { setTimeout as delay } from "node:timers/promises";
import { test } from "node:test";
import type { FoundationEvent } from "@local/agent-foundation";
import { ChatStreamState, CHAT_SEGMENT_LIMIT, CHAT_TOTAL_LIMIT } from "../chat-stream-state.js";
import { followChatStream } from "../unit-chat-stream.js";
import type { ChatStreamSnapshot } from "../contracts.js";

function event(type: string, data: Record<string, unknown>, seq: number | null = null): FoundationEvent {
  return { type, data, seq, schemaVersion: 1, id: "ev-test", runId: "run-test", sessionId: "session-test", timestamp: "2026-10-25T00:00:00Z" };
}

function committed(id: string, text: string): FoundationEvent {
  return event("assistant.message.committed", { messageId: id,
    message: { role: "assistant", content: [{ type: "thinking", text: "private-thought" }, { type: "text", text }] } });
}

test("只转发正文，恢复discard保留已收到文字并明确标记未完成，不丢掉已展示片段", () => {
  const state = new ChatStreamState();
  state.apply(event("assistant.message.started", { messageId: "message-first" }));
  state.apply(event("assistant.message.delta", { messageId: "message-first", text: "失败草稿" }));
  for (const type of ["tool.requested", "private.event"]) {
    assert.equal(state.apply(event(type, { messageId: "message-first", text: "private-arguments" })), false);
  }
  assert.equal(JSON.stringify(state.snapshot(1)).includes("private-arguments"), false);
  state.apply(event("assistant.message.discarded", { messageId: "message-first" }));
  assert.match(state.snapshot(2).messages[0]?.text ?? "", /失败草稿[\s\S]*本段输出未完成/);
  state.apply(event("assistant.message.discarded", { messageId: "message-first" }));
  assert.equal(state.snapshot(2).messages[0]?.text.match(/本段输出未完成/g)?.length, 1);
  state.apply(event("assistant.message.started", { messageId: "message-second" }));
  state.apply(event("assistant.message.delta", { messageId: "message-second", text: "成功草稿" }));
  state.apply(committed("message-second", "完整成功消息"));
  assert.equal(state.snapshot(3).messages.length, 2);
  assert.deepEqual(state.snapshot(3).messages[1], { sdkMessageId: "message-second", text: "完整成功消息" });
  assert.equal(JSON.stringify(state.snapshot(3)).includes("private-thought"), false);
});

test("推理和工具参数只更新活动阶段，连接中不覆盖正在进行的模型工作，也不泄露内容", () => {
  const state = new ChatStreamState();
  state.apply(event("model.route.selected", {}));
  assert.equal(state.snapshot(1).progressText, "正在连接模型…");
  state.apply(event("assistant.reasoning.delta", { text: "private-reasoning" }));
  assert.equal(state.snapshot(2).progressText, "正在思考并组织回复…");
  state.apply(event("tool.arguments.delta", { text: "private-arguments" }));
  assert.equal(state.snapshot(3).progressText, "正在准备下一步操作…");
  assert.deepEqual(state.snapshot(3).messages, []);
  assert.equal(JSON.stringify(state.snapshot(3)).includes("private"), false);
  state.apply(event("assistant.message.delta", { messageId: "m", text: "真实正文" }));
  assert.equal(state.snapshot(4).progressText, "正在生成回复…");
});

test("真实delta按一帧窗口上报，诊断只包含计数和时延且最终状态只上报一次", async context => {
  const events = new EventEmitter();
  const timers: { callback: () => void; ms: number }[] = [];
  const realSetTimeout = globalThis.setTimeout;
  context.mock.method(globalThis, "setTimeout", (callback: () => void, ms?: number) => {
    if (ms === 16) { timers.push({ callback, ms }); return { unref() {} } as ReturnType<typeof setTimeout>; }
    return realSetTimeout(callback, ms);
  });
  const seen: ChatStreamSnapshot[] = [];
  const metrics: unknown[] = [];
  const stream = followChatStream({ events, eventCursor: () => 0, replay: () => [] }, "run-test",
    async value => { seen.push(value); }, { timing: value => metrics.push(value) });
  events.emit("run-test", event("assistant.message.delta", { messageId: "m", text: "一" }));
  events.emit("run-test", event("assistant.message.delta", { messageId: "m", text: "二" }));
  assert.equal(timers.length, 1);
  timers.shift()?.callback();
  await delay(0);
  assert.equal(seen[0]?.messages[0]?.text, "一二");
  events.emit("run-test", event("assistant.message.delta", { messageId: "m", text: "三" }));
  await stream.stop();
  await stream.stop();
  assert.equal(seen.at(-1)?.messages[0]?.text, "一二三");
  assert.equal(metrics.length, 1);
  assert.ok(JSON.stringify(metrics).includes('"deltaEvents":3'));
  assert.equal(JSON.stringify(metrics).includes("一"), false);
});

test("工具阶段只接受中文白名单，结束后更新阶段，不带出参数或工具结果", () => {
  const state = new ChatStreamState();
  state.apply(event("tool.started", { name: "vimix_project_get", args: "private-args" }));
  assert.equal(state.snapshot(1).progressText, "正在读取项目信息…");
  state.apply(event("tool.settled", { name: "vimix_project_get", result: "private-result" }));
  assert.equal(state.snapshot(2).progressText, "工具执行完成，正在整理结果…");
  state.apply(event("assistant.message.started", { messageId: "message-next" }));
  assert.equal(state.snapshot(3).progressText, "正在生成回复…");
  assert.equal(state.apply(event("tool.started", { name: "private-tool-name" })), false);
  assert.equal(JSON.stringify(state.snapshot(4)).includes("private"), false);
});

function batchReceipt(overrides: Record<string, unknown> = {}): FoundationEvent {
  return event("tool.settled", { name: "vimix_plan_save_batch", isError: false, result: { content: [{ type: "text", text: JSON.stringify({
    draftSaved: true, savedShots: 12, durationSec: 63.123, targetDurationSec: 378.58, nextStartShot: 13, complete: false,
    message: "private-result-and-instructions", ...overrides,
  }) }] } });
}

test("分批进度只取已保存回执的数字，后续模型阶段仍保留真实保存数，完整保存不等于任务终态", () => {
  const state = new ChatStreamState();
  state.apply(batchReceipt());
  const expected = "已保存 12 个分镜 · 63.123 / 378.58 秒，正在继续…";
  assert.equal(state.snapshot(1).progressText, expected);
  for (const signal of [event("assistant.message.started", { messageId: "next-batch" }),
    event("assistant.reasoning.delta", { text: "private-thought" }), event("tool.arguments.delta", { text: "private-arguments" })]) {
    state.apply(signal); assert.equal(state.snapshot(2).progressText, expected);
  }
  state.apply(batchReceipt({ savedShots: 24, durationSec: 110.21, nextStartShot: 25 }));
  assert.equal(state.snapshot(3).progressText, "已保存 24 个分镜 · 110.21 / 378.58 秒，正在继续…");
  state.apply(batchReceipt());
  assert.equal(state.snapshot(4).progressText, "已保存 24 个分镜 · 110.21 / 378.58 秒，正在继续…");
  state.apply(batchReceipt({ savedShots: 100, durationSec: 378.58, nextStartShot: 101, complete: true }));
  assert.equal(state.snapshot(5).progressText, "完整方案已保存，正在整理结果…");
  assert.deepEqual(state.snapshot(5).messages, []);
  assert.equal(JSON.stringify(state.snapshot(5)).includes("private"), false);
  state.clear(); state.apply(event("model.route.selected", {}));
  assert.equal(state.snapshot(6).progressText, "正在连接模型…");
});

test("未确认结果、任意消息、越界或不一致的批次不产生已保存进度", () => {
  for (const invalid of [{ draftSaved: false }, { savedShots: 0 }, { savedShots: 121 }, { nextStartShot: 99 },
    { durationSec: -1 }, { durationSec: 7201 }, { durationSec: 380 }, { targetDurationSec: "private" },
    { complete: true }, { complete: "true" }]) {
    const state = new ChatStreamState(); state.apply(batchReceipt(invalid));
    assert.equal(state.snapshot(1).progressText, "工具执行完成，正在整理结果…");
  }
  const state = new ChatStreamState();
  state.apply(event("tool.settled", { name: "vimix_plan_save_batch", isError: true, result: { content: [{ type: "text", text: "已保存 120 个分镜" }] } }));
  assert.equal(state.snapshot(2).progressText, "工具未完成，正在整理结果…");
  state.apply(batchReceipt({ targetDurationSec: null }));
  assert.equal(state.snapshot(3).progressText, "已保存 12 个分镜 · 63.123 秒，正在继续…");
});

test("长度与段数有界，完整消息保留最近正文；凭据跨增量拆分也不发布", () => {
  const state = new ChatStreamState(["sdk-fixture-secret"]);
  state.apply(event("assistant.message.delta", { messageId: "secret", text: "正文 sdk-fixture-" }));
  assert.equal(state.snapshot(1).messages[0]?.text, "正文 ");
  state.apply(event("assistant.message.delta", { messageId: "secret", text: "secret 结尾" }));
  assert.equal(state.snapshot(2).messages[0]?.text, "正文 [已隐藏] 结尾");
  state.apply(committed("long", "长".repeat(CHAT_SEGMENT_LIMIT + 1000)));
  assert.equal(state.snapshot(3).messages.at(-1)?.text.length, CHAT_SEGMENT_LIMIT);
  for (let index = 0; index < 70; index++) state.apply(committed(`message-${index}`, "字".repeat(4096)));
  const snapshot = state.snapshot(4);
  assert.equal(snapshot.messages.length, 64);
  assert.equal(snapshot.messages.reduce((total, message) => total + message.text.length, 0), CHAT_TOTAL_LIMIT);
  assert.equal(snapshot.messages[0]?.sdkMessageId, "message-6");
});

test("公开事件订阅捕获瞬态delta，慢上报只保留最新完整状态，停止后卸载且无晚到请求", async () => {
  const events = new EventEmitter();
  const source = { events, eventCursor: () => 1, replay: () => [event("assistant.message.started", { messageId: "message-live" }, 1)] };
  const seen: ChatStreamSnapshot[] = [];
  let release: (() => void) | undefined;
  let active = 0, maximum = 0;
  const stream = followChatStream(source, "run-test", async snapshot => {
    active++; maximum = Math.max(maximum, active); seen.push(snapshot);
    if (seen.length === 1) await new Promise<void>(resolve => { release = resolve; });
    active--;
  }, { mergeMs: 1 });
  await delay(10);
  for (let index = 0; index < 100; index++) events.emit("run-test", event("assistant.message.delta", { messageId: "message-live", text: "字" }));
  assert.equal(seen.length, 1);
  release?.();
  await stream.stop();
  assert.equal(maximum, 1);
  assert.equal(seen.length, 2);
  assert.equal(seen[1]?.messages[0]?.text, "字".repeat(100));
  assert.deepEqual(seen.map(snapshot => snapshot.sequence), [1, 2]);
  assert.equal(events.listenerCount("run-test"), 0);
  events.emit("run-test", event("assistant.message.delta", { messageId: "message-live", text: "晚到" }));
  await delay(5);
  assert.equal(seen.length, 2);
});

test("上报异常、永不响应与取消保持有界，不向SDK事件发布栈抛错", async () => {
  const events = new EventEmitter();
  const source = { events, eventCursor: () => 0, replay: () => [] };
  const signals: AbortSignal[] = [];
  const stream = followChatStream(source, "run-test", async (_snapshot, signal) => {
    signals.push(signal);
    await new Promise<void>(() => undefined);
  }, { mergeMs: 1, reportTimeoutMs: 20, stopTimeoutMs: 30 });
  assert.doesNotThrow(() => events.emit("run-test", event("assistant.message.delta", { messageId: "message-live", text: "正文" })));
  await delay(5);
  stream.cancel();
  await stream.stop();
  assert.equal(signals[0]?.aborted, true);
  assert.equal(events.listenerCount("run-test"), 0);
  const hungSignals: AbortSignal[] = [];
  const hung = followChatStream(source, "run-test", async (_snapshot, signal) => {
    hungSignals.push(signal); await new Promise<void>(() => undefined);
  }, { reportTimeoutMs: 10, stopTimeoutMs: 20 });
  events.emit("run-test", committed("message-timeout", "有界等待"));
  await hung.stop();
  assert.equal(hungSignals[0]?.aborted, true);
  assert.equal(events.listenerCount("run-test"), 0);
  const throwing = followChatStream(source, "run-test", async () => { throw new Error("private transport error"); });
  events.emit("run-test", committed("message-final", "完整"));
  await throwing.stop();
  assert.equal(events.listenerCount("run-test"), 0);
});
