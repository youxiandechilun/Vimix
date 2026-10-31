import assert from "node:assert/strict";
import { test, type TestContext } from "node:test";
import { followUpstreamTiming } from "../unit-upstream-timing.js";
import type { UpstreamTiming } from "../stream-guard.js";

function clock(context: TestContext) {
  let tick: (() => void) | undefined;
  let intervalMs: number | undefined;
  let unrefs = 0, clears = 0;
  const token = { unref(): void { unrefs++; } } as ReturnType<typeof setInterval>;
  context.mock.method(globalThis, "setInterval", (callback: () => void, ms?: number) => {
    tick = callback; intervalMs = ms; return token;
  });
  context.mock.method(globalThis, "clearInterval", (value: ReturnType<typeof setInterval>) => {
    assert.equal(value, token); clears++;
  });
  return { tick(): void { assert.ok(tick); tick(); }, intervalMs: () => intervalMs,
    unrefs: () => unrefs, clears: () => clears };
}

function snapshot(lastByteMs: number | null = 2500): UpstreamTiming {
  return { snapshotAfterRegisterMs: 30_000, requestCount: 1, omittedRequests: 0, requests: [{
    sequence: 1, startedAfterRegisterMs: 50, requestBytes: 1234, responseStatus: 200, headersMs: 300,
    firstByteMs: lastByteMs === null ? null : 350, lastByteMs, receivedBytes: lastByteMs === null ? 0 : 128,
    chunks: lastByteMs === null ? 0 : 2, maxByteGapMs: 2150, elapsedMs: null, idleBeforeEndMs: null,
    failure: null, outcome: "pending",
  }] };
}

test("慢请求每30秒读取一次现有数值快照，当前无数据间隔与结束时延明确区分", context => {
  const timer = clock(context);
  const traces: string[] = [];
  let reads = 0;
  const live = followUpstreamTiming(() => { reads++; return snapshot(); }, value => traces.push(value));
  assert.equal(timer.intervalMs(), 30_000);
  assert.equal(timer.unrefs(), 1);
  assert.equal(reads, 0);
  assert.equal(traces.length, 0);
  timer.tick();
  assert.equal(reads, 1);
  assert.equal(traces.length, 1);
  assert.ok(traces[0]?.startsWith("upstream-timing-live:"));
  const data = JSON.parse(traces[0]!.slice("upstream-timing-live:".length));
  assert.equal(data.requests[0].requestAgeMs, 29_950);
  assert.equal(data.requests[0].sinceLastByteMs, 27_450);
  assert.equal(data.requests[0].elapsedMs, null, "运行中的传输不能伪造结束耗时");
  assert.equal(data.requests[0].headersMs, 300);
  assert.equal(data.requests[0].receivedBytes, 128);
  assert.ok(Object.entries(data.requests[0]).every(([key, value]) => key === "outcome" || key === "failure"
    || value === null || typeof value === "number"));
  live.stop(); live.stop();
  assert.equal(timer.clears(), 1);
  timer.tick();
  assert.equal(reads, 1, "清理后已排队的回调也不能再读取或记录");
  assert.equal(traces.length, 1);
});

test("快请求结束前不产生日志，无首正文块时无末字节间隔，清理后无晚到日志", context => {
  const timer = clock(context);
  const traces: string[] = [];
  const quick = followUpstreamTiming(() => snapshot(), value => traces.push(value));
  quick.stop(); timer.tick();
  assert.equal(traces.length, 0);
  const waiting = followUpstreamTiming(() => snapshot(null), value => traces.push(value));
  timer.tick();
  const data = JSON.parse(traces[0]!.slice("upstream-timing-live:".length));
  assert.equal(data.requests[0].receivedBytes, 0);
  assert.equal(data.requests[0].sinceLastByteMs, null);
  waiting.stop(); timer.tick();
  assert.equal(traces.length, 1);
});

test("读取或日志异常只影响诊断，计时器仍可清理且停止后不再调用日志", context => {
  const timer = clock(context);
  let traceCalls = 0;
  const loggerFailure = followUpstreamTiming(() => snapshot(), () => { traceCalls++; throw new Error("private-log-failure"); });
  assert.doesNotThrow(() => timer.tick());
  assert.equal(traceCalls, 1);
  loggerFailure.stop();
  assert.doesNotThrow(() => timer.tick());
  assert.equal(traceCalls, 1);
  const readFailure = followUpstreamTiming(() => { throw new Error("private-read-failure"); }, () => traceCalls++);
  assert.doesNotThrow(() => timer.tick());
  assert.equal(traceCalls, 1);
  readFailure.stop();
  assert.equal(timer.clears(), 2);
});
