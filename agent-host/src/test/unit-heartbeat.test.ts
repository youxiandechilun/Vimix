import assert from "node:assert/strict";
import { setTimeout as delay } from "node:timers/promises";
import { test } from "node:test";
import { followUnitHeartbeat } from "../unit-heartbeat.js";

test("单元心跳不重叠，停止时取消在途请求且不再发出", { timeout: 5_000 }, async () => {
  let calls = 0, signal: AbortSignal | undefined, first!: () => void;
  const ready = new Promise<void>(resolve => { first = resolve; });
  const heartbeat = followUnitHeartbeat(async pulse => {
    calls++; signal = pulse; first();
    await new Promise<void>(resolve => pulse.addEventListener("abort", () => resolve(), { once: true }));
  }, { intervalMs: 5, timeoutMs: 1000 });
  const deadline = setTimeout(first, 2000);
  try {
    await ready;
    assert.equal(calls, 1);
    await delay(30);
    assert.equal(calls, 1);
    await heartbeat.stop();
    assert.equal(signal?.aborted, true);
    await delay(20);
    assert.equal(calls, 1);
  } finally { clearTimeout(deadline); await heartbeat.stop(); }
});

test("心跳网络失败和请求不响应不会阻止后续核实或永久挂住收尾", { timeout: 5_000 }, async () => {
  let calls = 0;
  let reached!: () => void;
  const ready = new Promise<void>(resolve => { reached = resolve; });
  const heartbeat = followUnitHeartbeat(async () => {
    if (++calls === 1) throw Error("temporary network failure");
    reached(); await new Promise<void>(() => {});
  }, { intervalMs: 5, timeoutMs: 20 });
  const deadline = setTimeout(reached, 2000);
  try { await ready; assert.ok(calls >= 2); await heartbeat.stop(); }
  finally { clearTimeout(deadline); await heartbeat.stop(); }
});
