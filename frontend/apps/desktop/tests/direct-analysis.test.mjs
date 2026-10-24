import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { nextTick, ref } from "vue";
import { createServer } from "vite";
import { mountComposable, mountComposableHost } from "./helpers/composable-host.mjs";

const root = resolve(import.meta.dirname, "..");
const server = await createServer({ root, configFile: false, appType: "custom", logLevel: "silent",
  resolve: { alias: { "@": resolve(root, "src") } }, server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true } });
after(() => server.close());
const { useDirectAnalysis } = await server.ssrLoadModule("/src/components/creators/use-direct-analysis.ts");
const { referenceApi, modelApi } = await server.ssrLoadModule("/src/api/modules.ts");
const { ApiError } = await server.ssrLoadModule("/src/api/http.ts");
const { analysisSelectionKey, pendingAnalysisSubmission, completeAnalysisSubmission } =
  await server.ssrLoadModule("/src/components/creators/analysis-submission.ts");
const settle = async () => { await nextTick(); await new Promise(resolve => setImmediate(resolve)); };

async function setup(context, overrides = {}) {
  context.mock.method(modelApi, "preferences", async () => [{ kind: "TRANSCRIPTION", status: "LOCAL", ...overrides }]);
  const videos = ref([{ id: 401, title: "视频甲" }, { id: 402, title: "视频乙" }]);
  const model = ref(101);
  const user = ref(77);
  const state = mountComposable(context, () => useDirectAnalysis(videos, model, user));
  context.after(() => completeAnalysisSubmission(analysisSelectionKey(77, videos.value)));
  await settle();
  return { state, videos, model, user };
}

test("一次点击直接接收整批，使用原30积分上限，提交期间阻止重复请求", async context => {
  const calls = []; let release;
  context.mock.method(referenceApi, "startAnalysis", async (...args) => {
    calls.push(args);
    if (calls.length === 1) await new Promise(resolve => { release = resolve; });
    return { id: args[0], status: "QUEUED" };
  });
  const { state, videos } = await setup(context);
  const request = state.start();
  assert.equal(state.busy.value, true);
  assert.equal(await state.start(), null);
  assert.equal(calls.length, 1);
  release();
  const result = await request;
  assert.equal(result.complete, true);
  assert.equal(result.acceptedCount, 2);
  assert.deepEqual(calls.map(call => [call[0], call[2], call[3]]), [[401, 30, 101], [402, 30, 101]]);
  assert.equal(pendingAnalysisSubmission(analysisSelectionKey(77, videos.value)), null);
  assert.equal(state.busy.value, false);
});

test("部分接收保留原键、模型和预算，重试只确认未知项，不受当前模型偏好覆盖", async context => {
  const calls = []; let interrupted = true;
  context.mock.method(referenceApi, "startAnalysis", async (...args) => {
    calls.push(args);
    if (interrupted && args[0] === 402) throw new Error("网络断开");
    return { id: args[0], status: "QUEUED" };
  });
  const { state, model, videos } = await setup(context);
  const first = await state.start();
  assert.equal(first.complete, false);
  assert.equal(first.acceptedCount, 1);
  assert.equal(state.lockedModelId.value, 101);
  assert.equal(videos.value.length, 2);
  assert.match(state.message.value, /已接收 1 条.*接收结果未确认/);
  model.value = 202;
  interrupted = false;
  const second = await state.start();
  assert.equal(second.complete, true);
  assert.equal(calls.length, 3);
  assert.deepEqual(calls[1], calls[2]);
  assert.equal(calls[2][3], 101);
});

test("重新进入页面后未知提交恢复原模型，不凭当前偏好新建任务", async context => {
  const calls = []; let fail = true;
  context.mock.method(referenceApi, "startAnalysis", async (...args) => {
    calls.push(args);
    if (fail) throw new Error("提交超时");
    return { id: args[0], status: "QUEUED" };
  });
  const { state, videos, user } = await setup(context);
  await state.start();
  context.mock.method(modelApi, "preferences", async () => [{ kind: "TRANSCRIPTION", status: "UNSELECTED", effective: null }]);
  const reopened = mountComposable(context, () => useDirectAnalysis(videos, ref(202), user));
  await settle();
  assert.equal(reopened.lockedModelId.value, 101);
  fail = false;
  await reopened.start();
  assert.deepEqual(calls[0], calls[2]);
  assert.deepEqual(calls[1], calls[3]);
});

test("未知提交后改变选择组合不能给同一视频生成新请求键，恢复原批次仍用原键", async context => {
  const calls = []; let interrupted = true;
  context.mock.method(referenceApi, "startAnalysis", async (...args) => {
    calls.push(args);
    if (interrupted) throw new Error("提交结果未知");
    return { id: args[0], status: "QUEUED" };
  });
  const { state, videos } = await setup(context);
  await state.start();
  const original = [...videos.value];
  videos.value = [original[0]];
  assert.equal(await state.start(), null);
  assert.match(state.message.value, /原批次的视频选择/);
  assert.equal(calls.length, 2);
  videos.value = original;
  interrupted = false;
  await state.start();
  assert.deepEqual(calls[0], calls[2]);
  assert.deepEqual(calls[1], calls[3]);
});

test("全部明确拒绝后可改选模型，新请求不会复用已经拒绝的配置", async context => {
  const calls = []; let rejected = true;
  context.mock.method(referenceApi, "startAnalysis", async (...args) => {
    calls.push(args);
    if (rejected) throw new ApiError("MODEL_UNAVAILABLE", "模型不可用", 409, null, "");
    return { id: args[0], status: "QUEUED" };
  });
  const { state, model } = await setup(context);
  await state.start();
  assert.equal(state.lockedModelId.value, undefined);
  assert.match(state.message.value, /未接收，模型不可用/);
  model.value = 202;
  rejected = false;
  await state.start();
  assert.notEqual(calls[0][1], calls[2][1]);
  assert.equal(calls[2][3], 202);
});

test("未选视觉文本模型、转写未配置或身份缺失时不提交，保留视频选择", async context => {
  let writes = 0;
  context.mock.method(referenceApi, "startAnalysis", async () => { writes++; });
  const { state, model, user, videos } = await setup(context, { status: "UNSELECTED", effective: null });
  model.value = null;
  assert.equal(await state.start(), null);
  assert.match(state.message.value, /支持看图/);
  model.value = 101;
  assert.equal(await state.start(), null);
  assert.match(state.message.value, /语音转写模型或本机 Whisper/);
  user.value = null;
  assert.equal(await state.start(), null);
  assert.match(state.message.value, /先登录/);
  assert.equal(writes, 0);
  assert.equal(videos.value.length, 2);
});

test("批次中切换账号后停止后续提交，不能用新身份发送余下请求", async context => {
  let writes = 0; let release;
  context.mock.method(referenceApi, "startAnalysis", async id => {
    writes++;
    await new Promise(resolve => { release = resolve; });
    return { id, status: "QUEUED" };
  });
  const { state, user } = await setup(context);
  const request = state.start();
  user.value = 88;
  release();
  const result = await request;
  assert.equal(writes, 1);
  assert.equal(result, null);
  assert.equal(state.message.value, "");
  assert.equal(state.lockedModelId.value, undefined);
  assert.equal(pendingAnalysisSubmission(analysisSelectionKey(77, [{ id: 401 }, { id: 402 }])).items[1].task, null);
});

for (const outcome of ["success", "failure"]) {
  test(`旧账号单条请求晚到${outcome}不返回可导航结果、不显示旧标题，原账号可确认原请求`, async context => {
    const calls = []; let release; let delayed = true;
    context.mock.method(referenceApi, "startAnalysis", async (...args) => {
      calls.push(args);
      if (delayed) {
        await new Promise(resolve => { release = resolve; });
        if (outcome === "failure") throw new Error("旧账号的视频执行失败");
      }
      return { id: args[0], status: "QUEUED" };
    });
    const { state, videos, user } = await setup(context);
    videos.value = [videos.value[0]];
    const request = state.start();
    user.value = 88;
    release();
    assert.equal(await request, null);
    assert.equal(state.message.value, "");
    assert.equal(state.lockedModelId.value, undefined);
    assert.equal(state.busy.value, false);
    user.value = 77;
    delayed = false;
    assert.equal((await state.start()).complete, true);
    assert.equal(calls.length, outcome === "success" ? 1 : 2);
    if (outcome === "failure") assert.deepEqual(calls[0], calls[1]);
  });
}

test("卸载停止余下批次并保留原请求快照，晚到响应不写界面或触发成功返回", async context => {
  const calls = []; let release; let delayed = true;
  context.mock.method(referenceApi, "startAnalysis", async (...args) => {
    calls.push(args);
    if (delayed) await new Promise(resolve => { release = resolve; });
    return { id: args[0], status: "QUEUED" };
  });
  context.mock.method(modelApi, "preferences", async () => [{ kind: "TRANSCRIPTION", status: "LOCAL" }]);
  const videos = ref([{ id: 501, title: "卸载视频甲" }, { id: 502, title: "卸载视频乙" }]);
  const user = ref(77);
  const host = mountComposableHost(context, () => useDirectAnalysis(videos, ref(101), user));
  const key = analysisSelectionKey(77, videos.value);
  context.after(() => completeAnalysisSubmission(key));
  await settle();
  const request = host.state.start();
  const secondKey = pendingAnalysisSubmission(key).items[1].key;
  host.unmount();
  release();
  assert.equal(await request, null);
  assert.equal(calls.length, 1);
  assert.equal(host.state.message.value, "");
  assert.equal(pendingAnalysisSubmission(key).items[1].key, secondKey);
  delayed = false;
  const reopened = mountComposable(context, () => useDirectAnalysis(videos, ref(202), user));
  await settle();
  assert.equal((await reopened.start()).complete, true);
  assert.equal(calls.length, 2);
  assert.equal(calls[1][1], secondKey);
  assert.equal(calls[1][3], 101);
});

test("完成结果交给调用方的Promise间隙切换账号，调用方仍能阻止提示和导航", async context => {
  context.mock.method(referenceApi, "startAnalysis", async id => ({ id, status: "QUEUED" }));
  const { state, user } = await setup(context);
  const request = state.start();
  request.then(() => { user.value = 88; });
  const result = await request;
  assert.equal(result.complete, true);
  assert.equal(result.isCurrent(), false);
  let successEffects = 0;
  if (result.complete && result.isCurrent()) successEffects++;
  assert.equal(successEffects, 0);
  assert.equal(state.message.value, "");
});

test("KeepAlive离开再返回不能让旧批次复活，重新提交只确认原批次余下项目", async context => {
  const calls = []; let release; let delayed = true;
  context.mock.method(referenceApi, "startAnalysis", async (...args) => {
    calls.push(args);
    if (delayed) await new Promise(resolve => { release = resolve; });
    return { id: args[0], status: "QUEUED" };
  });
  context.mock.method(modelApi, "preferences", async () => [{ kind: "TRANSCRIPTION", status: "LOCAL" }]);
  const videos = ref([{ id: 601, title: "缓存视频甲" }, { id: 602, title: "缓存视频乙" }]);
  const user = ref(77);
  const host = mountComposableHost(context, () => useDirectAnalysis(videos, ref(101), user), true);
  const key = analysisSelectionKey(77, videos.value);
  context.after(() => completeAnalysisSubmission(key));
  await settle();
  const request = host.state.start();
  const secondKey = pendingAnalysisSubmission(key).items[1].key;
  await host.deactivate();
  assert.equal(await host.state.start(), null);
  await host.activate();
  release();
  assert.equal(await request, null);
  assert.equal(calls.length, 1);
  assert.equal(host.state.message.value, "");
  delayed = false;
  assert.equal((await host.state.start()).complete, true);
  assert.equal(calls.length, 2);
  assert.equal(calls[1][1], secondKey);
});
