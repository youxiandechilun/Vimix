import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { nextTick, ref } from "vue";
import { createServer } from "vite";
import { mountComposableHost } from "./helpers/composable-host.mjs";

const root = resolve(import.meta.dirname, "..");
const server = await createServer({ root, configFile: false, appType: "custom", logLevel: "silent",
  resolve: { alias: { "@": resolve(root, "src") } }, server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true } });
after(() => server.close());
const { useTaskActions } = await server.ssrLoadModule("/src/pages/tasks/use-task-actions.ts");
const { referenceApi, workbenchApi, modelApi } = await server.ssrLoadModule("/src/api/modules.ts");
const { completeAnalysisSubmission } = await server.ssrLoadModule("/src/components/creators/analysis-submission.ts");
const settle = async () => { await nextTick(); await new Promise(resolve => setImmediate(resolve)); };
const task = (id, overrides = {}) => ({ id, title: `原账号任务${id}`, taskType: "ANALYSIS", status: "FAILED",
  referenceVideoId: id, canCancel: true, ...overrides });

async function setup(context, cached = false) {
  context.mock.method(modelApi, "preferences", async () => [{ kind: "TRANSCRIPTION", status: "LOCAL" }]);
  const identity = ref(71);
  let refreshed = 0;
  const host = mountComposableHost(context, () => useTaskActions(async () => { refreshed++; }, identity), cached);
  context.after(() => { completeAnalysisSubmission("71:701"); completeAnalysisSubmission("71:701,702"); });
  await settle();
  return { ...host, identity, refreshed: () => refreshed };
}

for (const transition of ["切换账号", "卸载页面", "缓存页面离开再返回"]) {
  test(`读取参考视频期间${transition}，晚到读取不能创建新身份任务或显示旧结果`, async context => {
    let release; let writes = 0;
    context.mock.method(referenceApi, "get", async id => {
      await new Promise(resolve => { release = resolve; });
      return { id, title: "原账号视频" };
    });
    context.mock.method(referenceApi, "startAnalysis", async () => { writes++; return { id: 1 }; });
    const host = await setup(context, transition === "缓存页面离开再返回");
    const request = host.state.prepareRetry([task(701)], 101);
    assert.equal(host.state.busy.value, true);
    if (transition === "切换账号") host.identity.value = 72;
    else if (transition === "卸载页面") host.unmount();
    else { await host.deactivate(); await host.activate(); }
    release();
    await request;
    assert.equal(writes, 0);
    assert.equal(host.refreshed(), 0);
    assert.deepEqual(host.state.results.value, []);
    assert.equal(host.state.retryMessage.value, "");
  });
}

for (const transition of ["切换账号", "卸载页面"]) {
  test(`批量取消第一个请求期间${transition}，不再取消余下任务，不显示旧成功或失败`, async context => {
    const calls = []; let release;
    context.mock.method(workbenchApi, "cancelTask", async id => {
      calls.push(id);
      await new Promise(resolve => { release = resolve; });
      if (transition === "卸载页面") throw new Error("原任务取消失败");
      return true;
    });
    const host = await setup(context);
    const request = host.state.cancel([task(701), task(702)]);
    if (transition === "切换账号") host.identity.value = 72;
    else host.unmount();
    release();
    await request;
    assert.deepEqual(calls, [701]);
    assert.deepEqual(host.state.results.value, []);
    assert.equal(host.refreshed(), 0);
  });
}

test("重试提交期间切换账号，停止剩余写入，旧模型失败不进入新账号结果", async context => {
  const writes = []; let release;
  context.mock.method(referenceApi, "get", async id => ({ id, title: `原账号视频${id}` }));
  context.mock.method(referenceApi, "startAnalysis", async (...args) => {
    writes.push(args);
    await new Promise(resolve => { release = resolve; });
    throw new Error("原账号模型提交失败");
  });
  const host = await setup(context);
  const request = host.state.prepareRetry([task(701), task(702)], 101);
  await settle();
  assert.equal(writes.length, 1);
  host.identity.value = 72;
  release();
  await request;
  assert.equal(writes.length, 1);
  assert.equal(host.refreshed(), 0);
  assert.deepEqual(host.state.results.value, []);
  assert.equal(host.state.retryMessage.value, "");
  assert.equal(host.state.retryLockedModelId.value, undefined);
});

test("旧账号取消请求晚到不能清除新账号进行中的动作状态", async context => {
  const releases = new Map();
  context.mock.method(workbenchApi, "cancelTask", async id => {
    await new Promise(resolve => { releases.set(id, resolve); });
    return true;
  });
  const host = await setup(context);
  const oldRequest = host.state.cancel([task(701)]);
  host.identity.value = 72;
  const currentRequest = host.state.cancel([task(801, { title: "新账号任务" })]);
  releases.get(701)();
  await oldRequest;
  assert.equal(host.state.busy.value, true);
  assert.deepEqual(host.state.results.value, []);
  assert.equal(host.refreshed(), 0);
  releases.get(801)();
  await currentRequest;
  assert.equal(host.state.busy.value, false);
  assert.equal(host.state.results.value[0].title, "新账号任务");
  assert.equal(host.refreshed(), 1);
});
