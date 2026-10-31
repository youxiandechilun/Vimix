import assert from "node:assert/strict";
import { test } from "node:test";
import { setTimeout as delay } from "node:timers/promises";
import { followStudioProgress } from "../unit-studio-progress.js";
import type { UpstreamTiming, UpstreamRequestTiming } from "../stream-guard.js";
const request = (sequence: number, receivedBytes = 0): UpstreamRequestTiming => ({ sequence, startedAfterRegisterMs: 0, requestBytes: 50,
  responseStatus: receivedBytes ? 200 : null, headersMs: receivedBytes ? 5 : null, firstByteMs: receivedBytes ? 6 : null,
  lastByteMs: receivedBytes ? 6 : null, receivedBytes, chunks: receivedBytes ? 1 : 0, maxByteGapMs: 0,
  elapsedMs: null, idleBeforeEndMs: null, failure: null, outcome: "pending" });
const snapshot = (requests: UpstreamRequestTiming[]): UpstreamTiming => ({ snapshotAfterRegisterMs: 10, requestCount: requests.length, omittedRequests: 0, requests });

test("工坊公开进度仅显示连接和接收阶段，不暴露正文或冒充已保存镜头", async () => {
  let state = snapshot([]); const values: string[] = [];
  const watcher = followStudioProgress(() => state, async text => { values.push(text); }, { pollMs: 5 });
  await delay(15); state = snapshot([request(1, 200)]); await delay(15);
  state = snapshot([request(1, 500)]); await delay(15); await watcher.stop();
  assert.deepEqual(values, ["正在连接模型", "正在接收模型响应，等待完整创作结果"]);
  assert.equal(values.some(text => /200|500|镜头|思考|reasoning|JSON/.test(text)), false);
});

test("较晚连接进度串行送达并合并过时状态，停止等待有界且之后不再推送", async () => {
  let state = snapshot([]), finish: (() => void) | undefined; const values: string[] = [];
  const gate = new Promise<void>(resolve => { finish = resolve; });
  // Keep the first delivery gated throughout the state changes even on a busy
  // runner; the separate stuck reporter below verifies the timeout itself.
  const watcher = followStudioProgress(() => state, async text => { values.push(text); if (values.length === 1) await gate; }, { pollMs: 5, reportTimeoutMs: 5000 });
  await delay(10); state = snapshot([request(1, 200)]); await delay(10);
  state = snapshot([request(2)]); await delay(10); state = snapshot([request(2, 400)]); await delay(10);
  finish?.(); await watcher.stop();
  assert.deepEqual(values, ["正在连接模型", "正在接收模型响应，等待完整创作结果"]);
  const count = values.length; state = snapshot([request(3)]); await delay(20); assert.equal(values.length, count);
  const stuck = followStudioProgress(() => snapshot([]), async () => new Promise<void>(() => undefined), { pollMs: 5, reportTimeoutMs: 25 });
  await delay(1); await stuck.stop();
});
