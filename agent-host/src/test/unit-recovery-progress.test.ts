import assert from "node:assert/strict";
import { setTimeout as delay } from "node:timers/promises";
import { test } from "node:test";
import { followRecoveryProgress, recoveryProgressText, type RecoveryEvent, type RecoveryEventSource } from "../unit-recovery-progress.js";

function event(seq: number, type = "model.recovery.scheduled", data: Record<string, unknown> = {}): RecoveryEvent {
  return { seq, type, data: { step: 1, attempt: 1, maxRetries: 3, delayMs: 2_000, reason: "network", ...data } };
}

function source(events: RecoveryEvent[]): RecoveryEventSource {
  return {
    eventCursor: () => events.at(-1)?.seq ?? 0,
    replay: (_run, after = 0, limit = 64, until = Number.MAX_SAFE_INTEGER) => events
      .filter(value => value.seq !== null && value.seq > after && value.seq <= until).slice(0, limit),
  };
}

test("恢复进度仅取白名单事件和有限数值，不带出异常、URL或正文", () => {
  const privateData = { error: "private-api-key", message: "private model body", url: "https://private.invalid/?key=secret" };
  assert.equal(recoveryProgressText(event(1, undefined, privateData)), "模型连接暂时中断，正在自动重连（第 1/3 次）");
  assert.equal(recoveryProgressText(event(2, "model.recovery.completed", { ...privateData, delayMs: 0, attempt: 2 })),
    "模型连接已恢复，继续执行（已自动重连 2 次）");
  for (const data of [
    { step: 0 }, { step: Infinity }, { attempt: 0 }, { attempt: 4 }, { maxRetries: 21 },
    { attempt: 1.5 }, { reason: "private model body" }, { delayMs: -1 }, { delayMs: 300_001 },
  ]) assert.equal(recoveryProgressText(event(1, undefined, data)), null, JSON.stringify(data));
  assert.equal(recoveryProgressText(event(1, "assistant.message.discarded", privateData)), null);
});

test("公开游标扫描涵盖订阅前事件，分页去重、串行上报，停止后无晚到进度", async () => {
  const events: RecoveryEvent[] = Array.from({ length: 70 }, (_, index) => event(index + 1, "model.delta"));
  events.push(event(71));
  const messages: string[] = [];
  let active = 0;
  let maximum = 0;
  const follower = followRecoveryProgress(source(events), "run", async text => {
    active++; maximum = Math.max(maximum, active);
    await delay(5);
    messages.push(text);
    active--;
  }, { pollMs: 5 });
  events.push(event(72, "model.recovery.completed", { delayMs: 0 }));
  await follower.stop();
  assert.equal(maximum, 1);
  assert.deepEqual(messages, ["模型连接暂时中断，正在自动重连（第 1/3 次）", "模型连接已恢复，继续执行（已自动重连 1 次）"]);
  events.push(event(73, undefined, { attempt: 2 }));
  await delay(15);
  await follower.stop();
  assert.equal(messages.length, 2);
});

test("进度故障或不响应不改变运行，停止等待有界并终止HTTP信号", async () => {
  const events = [event(1), event(2, "model.recovery.completed", { delayMs: 0 })];
  const signals: AbortSignal[] = [];
  let calls = 0;
  const follower = followRecoveryProgress(source(events), "run", async (_text, signal) => {
    calls++; signals.push(signal);
    if (calls === 1) throw new Error("private upstream detail");
    await new Promise<void>(() => undefined);
  }, { pollMs: 5, reportTimeoutMs: 10 });
  await follower.stop();
  assert.equal(calls, 2);
  assert.equal(signals[0]?.aborted, false);
  assert.equal(signals[1]?.aborted, true);
});

test("日志存储已关闭时停止展示订阅仍可完成", async () => {
  const follower = followRecoveryProgress({
    eventCursor: () => { throw new Error("closed"); }, replay: () => [],
  }, "run", async () => assert.fail("closed store must not report"));
  await follower.stop();
});

test("运行尚未结束时也会展示新到达的恢复事件", { timeout: 1_000 }, async () => {
  const events: RecoveryEvent[] = [];
  let seen: ((text: string) => void) | undefined;
  const observed = new Promise<string>(resolve => { seen = resolve; });
  const deadline = setTimeout(() => seen?.("未收到运行进度"), 500);
  const follower = followRecoveryProgress(source(events), "run", async text => { seen?.(text); }, { pollMs: 5 });
  try {
    events.push(event(1));
    assert.equal(await observed, "模型连接暂时中断，正在自动重连（第 1/3 次）");
  } finally { clearTimeout(deadline); await follower.stop(); }
});
