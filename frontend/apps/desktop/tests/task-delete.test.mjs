import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { effectScope, ref } from "vue";
import { createServer } from "vite";

const root = resolve(import.meta.dirname, "..");
const server = await createServer({ root, configFile: false, appType: "custom", logLevel: "silent",
  resolve: { alias: { "@": resolve(root, "src") } }, server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true } });
after(() => server.close());
const { taskApi } = await server.ssrLoadModule("/src/pages/tasks/task-api.ts");
const { useTaskDelete, canDeleteTask, taskDeleteReason } = await server.ssrLoadModule("/src/pages/tasks/use-task-delete.ts");
const task = (id, status = "FAILED") => ({ id, status, title: `视频 ${id}`, taskType: "ANALYSIS" });
const createState = (context, refresh = async () => {}) => {
  const scope = effectScope();
  context.after(() => scope.stop());
  const identity = ref(1);
  return { state: scope.run(() => useTaskDelete(refresh, identity)), identity, scope };
};

test("删除 API 使用 DELETE，严格接受 null；响应异常不能当作删除成功", async context => {
  let request;
  context.mock.method(globalThis, "fetch", async (input, options) => {
    request = { url: new URL(String(input)), method: options.method, body: options.body };
    return Response.json({ code: "OK", data: null });
  });
  assert.equal(await taskApi.remove(12), undefined);
  assert.equal(request.url.pathname, "/api/v1/tasks/12");
  assert.equal(request.method, "DELETE");
  assert.equal(request.body, undefined);
  for (const data of [true, false, {}, []]) {
    context.mock.method(globalThis, "fetch", async () => Response.json({ code: "OK", data }));
    await assert.rejects(taskApi.remove(12), { code: "BAD_RESPONSE" });
  }
});

test("终态和待核实任务可删除列表记录，活动任务及未知状态仍不可删除", () => {
  for (const status of ["SUCCEEDED", "FAILED", "PARTIAL", "CANCELLED", "UNKNOWN"]) {
    assert.equal(canDeleteTask({ status, taskType: "CHAT", referenceVideoId: null }), true);
    assert.equal(taskDeleteReason({ status }), "删除列表记录");
  }
  for (const status of ["QUEUED", "RUNNING", "CANCEL_REQUESTED", "FUTURE_STATUS"]) {
    assert.equal(canDeleteTask({ status }), false);
  }
  assert.equal(taskDeleteReason({ status: "RUNNING" }), "任务尚未结束，暂不能删除");
});

test("准备与撤回确认不删除；确认去重后的终态和待核实记录，混合选择保留活动任务", async context => {
  const calls = []; let refreshes = 0;
  context.mock.method(taskApi, "remove", async id => { calls.push(id); });
  const { state } = createState(context, async () => { refreshes++; });
  state.prepare([task(1), task(1), task(2, "RUNNING"), task(3, "UNKNOWN"), task(4, "SUCCEEDED")]);
  assert.deepEqual(state.pending.value.map(item => item.id), [1, 3, 4]);
  assert.equal(state.skippedCount.value, 1);
  assert.deepEqual(calls, []);
  state.dismiss();
  await state.confirm();
  assert.deepEqual(calls, []);
  state.prepare([task(1), task(3, "UNKNOWN"), task(4, "SUCCEEDED")]);
  await state.confirm();
  assert.deepEqual(calls, [1, 3, 4]);
  assert.deepEqual(state.results.value.map(item => item.success), [true, true, true]);
  assert.equal(state.pending.value.length, 0);
  assert.equal(refreshes, 1);
});

test("批量删除逐项反馈冲突和网络失败，成功也刷新；提交中禁止重复或替换确认", async context => {
  const calls = []; let firstDone; let refreshes = 0;
  context.mock.method(taskApi, "remove", async id => {
    calls.push(id);
    if (id === 1) await new Promise(resolve => { firstDone = resolve; });
    if (id === 2) throw new Error("任务状态已变化，暂不能删除");
    if (id === 3) throw new Error("连接失败");
  });
  const { state } = createState(context, async () => { refreshes++; });
  state.prepare([task(1), task(2), task(3)]);
  const first = state.confirm();
  await state.confirm();
  state.prepare([task(4)]);
  state.dismiss();
  assert.deepEqual(calls, [1]);
  assert.deepEqual(state.pending.value.map(item => item.id), [1, 2, 3]);
  firstDone();
  await first;
  assert.deepEqual(calls, [1, 2, 3]);
  assert.deepEqual(state.results.value.map(item => item.success), [true, false, false]);
  assert.match(state.results.value[1].message, /状态已变化/);
  assert.match(state.results.value[2].message, /连接失败/);
  assert.equal(state.busy.value, false);
  assert.equal(refreshes, 1);
});

test("身份切换清空确认，停止余下删除，旧请求不写入新账号结果或刷新", async context => {
  const calls = []; let finish; let refreshes = 0;
  context.mock.method(taskApi, "remove", async id => { calls.push(id); await new Promise(resolve => { finish = resolve; }); });
  const { state, identity } = createState(context, async () => { refreshes++; });
  state.prepare([task(1), task(2)]);
  const pending = state.confirm();
  identity.value = 2;
  assert.equal(state.pending.value.length, 0);
  assert.equal(state.results.value.length, 0);
  finish();
  await pending;
  assert.deepEqual(calls, [1]);
  assert.deepEqual(state.results.value, []);
  assert.equal(refreshes, 0);
  assert.equal(state.busy.value, false);
  identity.value = null;
  state.prepare([task(3)]);
  await state.confirm();
  assert.deepEqual(calls, [1]);
});

test("退出页面后不继续下一条删除或更新操作结果", async context => {
  const calls = []; let finish; let refreshes = 0;
  context.mock.method(taskApi, "remove", async id => { calls.push(id); await new Promise(resolve => { finish = resolve; }); });
  const { state, scope } = createState(context, async () => { refreshes++; });
  state.prepare([task(1), task(2)]);
  const pending = state.confirm();
  scope.stop();
  finish();
  await pending;
  assert.deepEqual(calls, [1]);
  assert.deepEqual(state.results.value, []);
  assert.equal(refreshes, 0);
});
