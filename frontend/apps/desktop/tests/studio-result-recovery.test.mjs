import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { effectScope, ref } from "vue";
import { componentServer, settle } from "./helpers/component-host.mjs";

const server = await componentServer(resolve(import.meta.dirname, ".."));
after(() => server.close());
const { useStudioResultRecovery } = await server.ssrLoadModule("/src/composables/use-studio-result-recovery.ts");
const { workbenchApi } = await server.ssrLoadModule("/src/api/modules.ts");
const gate = () => { let resolve; return { promise: new Promise(yes => { resolve = yes; }), resolve: value => resolve(value) }; };
const task = (id = 151, extra = {}) => ({ id, status: "FAILED", taskType: "GENERATE", isDev: false, canRecoverResult: true,
  steps: [{ stepNo: 1, stepType: "VIDEO", status: "FAILED" }, { stepNo: 2, stepType: "VIDEO", status: "FAILED" }], ...extra });
const response = (id = 151, statuses = ["RECOVERED", "RECOVERED"]) => ({ taskId: id, items: statuses.map((status, index) => ({
  stepNo: index + 1, status, candidateId: status === "RECOVERED" ? id * 100 + index : null, message: "原请求结果", retrievedAt: null, expiresAt: null,
})) });

function setup(context, overrides = {}) {
  const original = Object.getOwnPropertyDescriptor(globalThis, "localStorage"), storage = new Map([["vimix.token", "recovery-test"]]);
  Object.defineProperty(globalThis, "localStorage", { configurable: true, value: { getItem: key => storage.get(key) ?? null } });
  context.after(() => original ? Object.defineProperty(globalThis, "localStorage", original) : delete globalThis.localStorage);
  const ownerId = ref(2), projectId = ref(47), ready = ref(true), tasks = ref(overrides.tasks ?? [task()]), eligibleTaskIds = ref(new Set(overrides.ids ?? [151]));
  const calls = { recover: [], refresh: 0, errors: [] }, scope = effectScope();
  const transport = { recover: async id => { calls.recover.push(id); return overrides.recover ? overrides.recover(id) : response(id); } };
  let recovery;
  scope.run(() => { recovery = useStudioResultRecovery({ ownerId, projectId, ready, tasks, eligibleTaskIds,
    refresh: async () => { calls.refresh++; if (overrides.refresh) await overrides.refresh({ tasks, calls }); },
    onError: message => calls.errors.push(message), pollIntervalMs: overrides.pollIntervalMs, ...(overrides.useDefault ? {} : { transport }) }); });
  context.after(() => scope.stop());
  return { recovery, ownerId, projectId, ready, tasks, eligibleTaskIds, calls, storage, scope };
}

test("页面挂载和任务刷新不自动找回，只有活跃流程显式调用才核对原请求一次", async context => {
  const state = setup(context); await settle();
  assert.equal(state.recovery.available.value, true); assert.equal(state.recovery.blocked.value, true); assert.deepEqual(state.calls.recover, []);
  state.tasks.value = [task()]; await settle(); assert.deepEqual(state.calls.recover, []);
  assert.equal(await state.recovery.attemptAutomatic(), true); assert.deepEqual(state.calls.recover, [151]); assert.equal(state.calls.refresh, 1);
  assert.equal(state.recovery.blocked.value, false); assert.equal(await state.recovery.attemptAutomatic(), true); assert.deepEqual(state.calls.recover, [151]);
});

test("未知和下载中的原结果只自动核对一次，用户可主动再次找回，不创建新任务", async context => {
  let complete = false;
  const state = setup(context, { recover: id => response(id, complete ? ["RECOVERED", "RECOVERED"] : ["RECOVERED", "UNKNOWN"]) });
  assert.equal(await state.recovery.attemptAutomatic(), false); assert.equal(state.recovery.blocked.value, true);
  assert.equal(state.recovery.available.value, true); assert.match(state.recovery.status.value, /稍后重试找回/);
  assert.equal(await state.recovery.attemptAutomatic(), false); assert.deepEqual(state.calls.recover, [151]);
  complete = true; assert.equal(await state.recovery.recover(), true); assert.equal(state.recovery.blocked.value, false);
  assert.deepEqual(state.calls.recover, [151, 151]);
});

for (const status of ["RUNNING", "UNKNOWN", "CHECKING"]) test(`${status} 响应保留原上游请求核实保护`, async context => {
  const state = setup(context, { recover: id => response(id, [status, status]) });
  assert.equal(await state.recovery.recover(), false); assert.equal(state.recovery.blocked.value, true); assert.equal(state.calls.refresh, 1);
});

for (const status of ["FAILED", "UNAVAILABLE"]) test(`${status} 原结果已核实但未找回，不伪装成功或阻止后续明确生成`, async context => {
  const state = setup(context, { recover: id => response(id, ["RECOVERED", status]) });
  assert.equal(await state.recovery.recover(), false); assert.equal(state.recovery.blocked.value, false); assert.match(state.recovery.status.value, /未能找回/);
  assert.equal(state.recovery.available.value, false, "已核实无结果时应切换到明确的生成重试入口");
});

test("网络错误保持结果未知且自动不循环，主动找回成功后清除错误", async context => {
  let unavailable = true;
  const state = setup(context, { recover: id => { if (unavailable) throw Error("网络中断"); return response(id); } });
  assert.equal(await state.recovery.attemptAutomatic(), false); assert.equal(state.recovery.blocked.value, true);
  assert.equal(state.recovery.error.value, "网络中断"); assert.equal(state.calls.refresh, 0);
  await state.recovery.attemptAutomatic(); assert.deepEqual(state.calls.recover, [151]);
  unavailable = false; assert.equal(await state.recovery.recover(), true); assert.equal(state.recovery.error.value, "");
});

test("仅当前缺失视频绑定的终态任务可以核对，开发、运行中和其他任务均排除", async context => {
  const state = setup(context, { tasks: [task(151), task(152), task(153, { status: "RUNNING" }), task(154, { isDev: true }), task(155, { canRecoverResult: false })], ids: [151, 153, 154, 155] });
  assert.equal(await state.recovery.recover(), true); assert.deepEqual(state.calls.recover, [151]);
});

test("并发自动与手动找回共享同一次核对，后续任务离开当前范围不会再请求", async context => {
  const hold = gate(), state = setup(context, { tasks: [task(151), task(152)], ids: [151, 152], recover: async id => { if (id === 151) await hold.promise; return response(id); } });
  const first = state.recovery.attemptAutomatic(), second = state.recovery.recover();
  assert.equal(first, second); assert.deepEqual(state.calls.recover, [151]);
  state.eligibleTaskIds.value = new Set([151]); hold.resolve(); assert.equal(await first, true);
  assert.deepEqual(state.calls.recover, [151]);
});

for (const change of ["project", "owner", "token", "dispose"]) test(`${change} 切换后旧找回响应不刷新新项目、不改变新状态`, async context => {
  const hold = gate(), state = setup(context, { recover: () => hold.promise });
  const run = state.recovery.recover();
  if (change === "project") state.projectId.value = 48;
  else if (change === "owner") state.ownerId.value = 3;
  else if (change === "token") state.storage.set("vimix.token", "another-login");
  else state.scope.stop();
  hold.resolve(response()); assert.equal(await run, false); assert.equal(state.calls.refresh, 0); assert.equal(state.calls.errors.length, 0);
  if (change !== "dispose") assert.equal(state.recovery.running.value, false);
});

test("登录令牌切换后可以发起新核对，旧请求不能释放新请求的运行状态", async context => {
  const firstGate = gate(), secondGate = gate(); let count = 0;
  const state = setup(context, { recover: () => ++count === 1 ? firstGate.promise : secondGate.promise });
  const first = state.recovery.recover(); state.storage.set("vimix.token", "new-session");
  const second = state.recovery.recover(); assert.notEqual(first, second); assert.equal(state.recovery.running.value, true);
  firstGate.resolve(response()); assert.equal(await first, false); assert.equal(state.recovery.running.value, true); assert.equal(state.calls.refresh, 0);
  secondGate.resolve(response()); assert.equal(await second, true); assert.equal(state.recovery.running.value, false); assert.equal(state.calls.refresh, 1);
});

test("错误任务号、重复步骤、非法状态或缺少真实候选编号都保留核实保护", async context => {
  for (const result of [response(152), { taskId: 151, items: [] }, response(151, ["BOGUS"]),
    { taskId: 151, items: [response().items[0], response().items[0]] },
    { taskId: 151, items: [{ ...response().items[0], candidateId: null }] },
    { taskId: 151, items: [{ ...response().items[0], stepNo: 99 }] }]) {
    const state = setup(context, { recover: () => result });
    assert.equal(await state.recovery.recover(), false); assert.equal(state.recovery.blocked.value, true); assert.equal(state.calls.refresh, 0);
    assert.equal(state.calls.errors.length, 1);
  }
});

test("默认传输只调用原任务找回接口，不接触生成或报价接口", async context => {
  const recovered = [];
  context.mock.method(workbenchApi, "recoverTaskResults", async id => { recovered.push(id); return response(id); });
  context.mock.method(workbenchApi, "quote", async () => { throw Error("不允许报价"); });
  context.mock.method(workbenchApi, "confirm", async () => { throw Error("不允许重新生成"); });
  const state = setup(context, { useDefault: true });
  assert.equal(await state.recovery.recover(), true); assert.deepEqual(recovered, [151]);
  assert.equal(workbenchApi.quote.mock.calls.length, 0); assert.equal(workbenchApi.confirm.mock.calls.length, 0);
});

test("找回响应只覆盖一部分超时步骤时，不能把其余原请求当作已确认失败", async context => {
  const original = task(151, { steps: [
    { stepNo: 1, stepType: "VIDEO", status: "SUCCEEDED" },
    { stepNo: 2, stepType: "VIDEO", status: "FAILED", errorCode: "MEDIA_RECONCILIATION_EXPIRED" },
    { stepNo: 3, stepType: "VIDEO", status: "FAILED", errorCode: "MEDIA_RECONCILIATION_EXPIRED" },
  ] });
  const state = setup(context, { tasks: [original], recover: id => ({ taskId: id, items: [{ ...response(id, ["FAILED"]).items[0], stepNo: 2 }] }) });
  assert.equal(await state.recovery.recover(), false); assert.equal(state.recovery.blocked.value, true);
  assert.equal(state.recovery.available.value, true); assert.match(state.recovery.error.value, /缺少部分/); assert.equal(state.calls.refresh, 0);
});

const pause = ms => new Promise(resolve => setTimeout(resolve, ms));
const waitFor = async predicate => {
  const end = Date.now() + 1000;
  while (!predicate() && Date.now() < end) { await settle(); await pause(2); }
  assert.equal(!!predicate(), true);
};

test("找回请求下载期间只读刷新已交付视频，响应完成后停止轮询", async context => {
  const hold = gate(), state = setup(context, { pollIntervalMs: 5, recover: () => hold.promise });
  const run = state.recovery.recover();
  await waitFor(() => state.calls.refresh >= 2);
  assert.equal(state.recovery.running.value, true); assert.deepEqual(state.calls.recover, [151]);
  hold.resolve(response()); assert.equal(await run, true);
  const count = state.calls.refresh; await pause(25); assert.equal(state.calls.refresh, count);
});

test("重开已有找回租约时只读观察进度，不自动POST，租约结束即停止刷新", async context => {
  const state = setup(context, { pollIntervalMs: 5, tasks: [task(151, { recoveryInProgress: true })],
    refresh: ({ tasks, calls }) => { if (calls.refresh >= 2) tasks.value = [task(151, { recoveryInProgress: false })]; } });
  await waitFor(() => state.calls.refresh >= 2); assert.deepEqual(state.calls.recover, []);
  const count = state.calls.refresh; await pause(25); assert.equal(state.calls.refresh, count);
});

test("轮询刷新和找回完成后的刷新合并，不并发读取同一项目", async context => {
  const post = gate(), read = gate(); let activeReads = 0, maximum = 0;
  const state = setup(context, { pollIntervalMs: 5, recover: () => post.promise, refresh: async () => {
    activeReads++; maximum = Math.max(maximum, activeReads); await read.promise; activeReads--;
  } });
  const run = state.recovery.recover(); await waitFor(() => state.calls.refresh === 1);
  post.resolve(response()); await pause(15); assert.equal(state.calls.refresh, 1);
  read.resolve(); assert.equal(await run, true); assert.equal(maximum, 1); assert.equal(state.calls.refresh, 1);
});

test("连续三次只读失败停止轮询并提供手动错误，明确找回可恢复刷新", async context => {
  let available = false;
  const state = setup(context, { pollIntervalMs: 5, tasks: [task(151, { recoveryInProgress: true })], refresh: ({ tasks }) => {
    if (!available) throw Error("读取暂时失败"); tasks.value = [task(151, { recoveryInProgress: false })];
  } });
  await waitFor(() => state.recovery.pollingPaused.value); assert.equal(state.calls.refresh, 3);
  await pause(25); assert.equal(state.calls.refresh, 3); assert.deepEqual(state.calls.recover, []);
  assert.match(state.recovery.error.value, /自动刷新已暂停/); assert.equal(state.calls.errors.length, 1);
  available = true; assert.equal(await state.recovery.recover(), true); assert.equal(state.recovery.pollingPaused.value, false);
  assert.equal(state.recovery.error.value, ""); assert.deepEqual(state.calls.recover, [151]);
});

test("找回响应后的成功读取打断连续失败计数，不在下一次单独失败时提前停刷", async context => {
  const post = gate(), state = setup(context, { pollIntervalMs: 10, tasks: [task(151, { recoveryInProgress: true })], recover: () => post.promise,
    refresh: ({ calls }) => { if (calls.refresh !== 3) throw Error("暂时不可读"); } });
  const run = state.recovery.recover(); await waitFor(() => state.calls.refresh === 2);
  post.resolve(response(151, ["CHECKING", "CHECKING"])); assert.equal(await run, false); assert.equal(state.calls.refresh, 3);
  await waitFor(() => state.recovery.pollingPaused.value); assert.equal(state.calls.refresh, 6);
});

for (const change of ["project", "owner", "token", "ready", "dispose"]) test(`${change} 变化取消旧找回进度轮询，迟到读取不会开始新范围的轮询`, async context => {
  const read = gate(), state = setup(context, { pollIntervalMs: 5, tasks: [task(151, { recoveryInProgress: true })], refresh: () => read.promise });
  await waitFor(() => state.calls.refresh === 1);
  if (change === "project") state.projectId.value = 48;
  else if (change === "owner") state.ownerId.value = 3;
  else if (change === "token") state.storage.set("vimix.token", "next-login");
  else if (change === "ready") state.ready.value = false;
  else state.scope.stop();
  read.resolve(); await pause(30); assert.equal(state.calls.refresh, 1); assert.deepEqual(state.calls.recover, []);
});
