import assert from "node:assert/strict";
import { EventEmitter } from "node:events";
import { test } from "node:test";
import type { FoundationEvent } from "@local/agent-foundation";
import { followChatStream, type ChatStreamTiming } from "../unit-chat-stream.js";

function event(type: string, data: Record<string, unknown>, seq: number | null = null): FoundationEvent {
  return { type, data, seq, schemaVersion: 1, id: "event-timing", runId: "run-timing", sessionId: "session-timing",
    timestamp: "2026-10-29T00:00:00Z" };
}

test("SDK活动诊断只数时间和数量，区分思考、正文、参数、重连与工具，不记录私密内容", async () => {
  const events = new EventEmitter();
  const seen: ChatStreamTiming[] = [];
  const stream = followChatStream({ events, eventCursor: () => 0, replay: () => [] }, "run-timing", async () => undefined,
    { timing: value => seen.push(value) });
  const emit = (type: string, data: Record<string, unknown>, seq: number | null = null): void => {
    events.emit("run-timing", event(type, data, seq));
  };
  emit("assistant.message.started", { messageId: "message-secret" }, 1);
  emit("assistant.message.started", { messageId: "message-secret" }, 1);
  emit("model.route.selected", { model: "private-model" }, 2);
  emit("model-step.started", { step: 1 });
  emit("assistant.reasoning.delta", { text: "private-reasoning" });
  emit("assistant.message.delta", { messageId: "message-secret", text: "private-output" });
  emit("tool.arguments.delta", { callId: "private-call", text: "私密{}" });
  emit("tool.arguments.delta", { callId: "private-call", text: "private-arguments" });
  emit("assistant.message.discarded", { messageId: "message-secret", reason: "private-error" }, 3);
  emit("model.recovery.scheduled", { reason: "private-error" }, 4);
  emit("assistant.message.started", { messageId: "second-secret" }, 5);
  emit("tool.started", { name: "private-tool", args: "private-args" }, 6);
  emit("tool.settled", { name: "private-tool", result: "private-result" }, 7);
  emit("assistant.message.committed", { messageId: "second-secret", message: { role: "assistant", content: [] } }, 8);
  emit("model-step.completed", { step: 1, stopReason: "error", error: "private-error" });
  emit("model-step.completed", { step: 2, stopReason: "aborted", error: "private-error" });
  await stream.stop(); await stream.stop();
  assert.equal(seen.length, 1);
  const timing = seen[0]; assert.ok(timing);
  assert.equal(timing.assistantStarts, 2);
  assert.equal(timing.assistantCommits, 1);
  assert.equal(timing.assistantDiscards, 1);
  assert.equal(timing.modelRouteSelections, 1);
  assert.equal(timing.modelStepsStarted, 1);
  assert.equal(timing.modelStepsCompleted, 2);
  assert.equal(timing.modelStepErrors, 1);
  assert.equal(timing.modelStepAborts, 1);
  assert.equal(timing.recoverySchedules, 1);
  assert.equal(timing.toolsStarted, 1);
  assert.equal(timing.toolsSettled, 1);
  assert.equal(timing.deltaEvents, 1);
  assert.equal(timing.deltaCharacters, "private-output".length);
  assert.equal(timing.toolArgumentEvents, 2);
  assert.equal(timing.toolArgumentCharacters, "私密{}private-arguments".length);
  assert.equal(timing.toolArgumentBytes, Buffer.byteLength("私密{}private-arguments"));
  assert.ok(timing.firstReasoningMs !== null && timing.firstDeltaMs !== null && timing.firstToolArgumentsMs !== null
    && timing.firstReasoningMs <= timing.firstDeltaMs && timing.firstDeltaMs <= timing.firstToolArgumentsMs);
  assert.ok(timing.lastActivityMs !== null && timing.idleBeforeStopMs !== null && timing.idleBeforeStopMs >= 0);
  assert.ok(Object.values(timing).every(value => value === null || typeof value === "number"));
  assert.equal(JSON.stringify(timing).includes("private"), false);
  assert.equal(JSON.stringify(timing).includes("私密"), false);
});

test("没有参数或正文的轮次保持null与零，不能把路由事件当作模型内容", async () => {
  const events = new EventEmitter();
  let timing: ChatStreamTiming | undefined;
  const stream = followChatStream({ events, eventCursor: () => 0, replay: () => [] }, "run-timing", async () => undefined,
    { timing: value => { timing = value; } });
  events.emit("run-timing", event("model.route.selected", {}));
  events.emit("run-timing", event("tool.arguments.delta", { text: "" }));
  await stream.stop();
  assert.ok(timing);
  assert.equal(timing.firstDeltaMs, null);
  assert.equal(timing.firstReasoningMs, null);
  assert.equal(timing.firstToolArgumentsMs, null);
  assert.equal(timing.lastActivityMs, null);
  assert.equal(timing.idleBeforeStopMs, null);
  assert.equal(timing.toolArgumentCharacters, 0);
  assert.equal(timing.toolArgumentBytes, 0);
});
