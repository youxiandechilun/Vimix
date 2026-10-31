import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { effectScope, nextTick, reactive, ref } from "vue";
import { createServer } from "vite";

const root = resolve(import.meta.dirname, "..");
const server = await createServer({ root, configFile: false, appType: "custom", logLevel: "silent",
  resolve: { alias: { "@": resolve(root, "src") } }, server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true } });
after(() => server.close());
const { taskApi, parseTaskPage } = await server.ssrLoadModule("/src/pages/tasks/task-api.ts");
const { taskProgressCount, taskResultLink, isActiveTask, needsTaskRefresh } = await server.ssrLoadModule("/src/pages/tasks/task-display.ts");
const { useTaskList } = await server.ssrLoadModule("/src/pages/tasks/use-task-list.ts");
const { useTextModelSelect } = await server.ssrLoadModule("/src/components/common/use-text-model-select.ts");
const { createAnalysisSubmission, submitAnalysis, pendingAnalysisSubmission, completeAnalysisSubmission, analysisSelectionKey,
  isAnalysisSubmissionRejected, canReconfigureAnalysisSubmission } =
  await server.ssrLoadModule("/src/components/creators/analysis-submission.ts");
const { ApiError } = await server.ssrLoadModule("/src/api/http.ts");
const settle = async () => { await nextTick(); await new Promise(resolve => setImmediate(resolve)); };
const task = overrides => ({ id: 2, taskType: "ANALYSIS", status: "RUNNING", title: "测试视频", progressText: "获取媒体",
  progressDone: null, progressTotal: null, errorMessage: null, referenceVideoId: 4, projectId: null,
  creatorId: null, creatorName: null, inputTokens: null, outputTokens: null, canCancel: false, analysisId: null, hasConversation: false,
  createdAt: "2026-10-24T10:00:00Z", updatedAt: "2026-10-24T10:01:00Z", ...overrides });
const page = list => ({ list, total: list.length, page: 1, pageSize: 20 });
const response = list => Response.json({ code: "OK", message: "", traceId: "", data: page(list) });

test("任务查询传递筛选分页，保留未知状态并拒绝不完整响应", async context => {
  let url;
  context.mock.method(globalThis, "fetch", async input => { url = new URL(String(input)); return response([task({ status: "FUTURE_STATE", taskType: "FUTURE_TYPE" })]); });
  const result = await taskApi.list({ status: "RUNNING", type: "ANALYSIS", page: 3, pageSize: 50 });
  assert.equal(url.pathname, "/api/v1/tasks");
  assert.equal(url.searchParams.get("status"), "RUNNING");
  assert.equal(url.searchParams.get("type"), "ANALYSIS");
  assert.equal(url.searchParams.get("page"), "3");
  assert.equal(url.searchParams.get("pageSize"), "50");
  assert.equal(result.list[0].status, "FUTURE_STATE");
  assert.throws(() => parseTaskPage(page([task({ progressDone: "1" })])), /格式不完整/);
  assert.throws(() => parseTaskPage(page([task({ updatedAt: "invalid" })])), /格式不完整/);
  assert.throws(() => parseTaskPage({ list: [], total: -1, page: 1, pageSize: 20 }), /格式不完整/);
});

test("只有真实有效计数显示进度，分析与创作结果指向已存在页面", () => {
  assert.equal(taskProgressCount(task({})), null);
  assert.equal(taskProgressCount(task({ progressDone: 0, progressTotal: 0 })), null);
  assert.equal(taskProgressCount(task({ progressDone: 4, progressTotal: 3 })), null);
  assert.equal(taskProgressCount(task({ progressDone: 1, progressTotal: 3 })), "已完成 1 / 3");
  assert.equal(taskResultLink(task({})), null);
  assert.deepEqual(taskResultLink(task({ status: "SUCCEEDED", analysisId: 91 })), { to: "/references/4/analysis?version=91", label: "查看分析" });
  assert.deepEqual(taskResultLink(task({ taskType: "GENERATE", referenceVideoId: null, projectId: 7, hasConversation: true })), { to: "/workbench/7", label: "查看会话" });
  assert.equal(isActiveTask(task({ status: "SUCCEEDED" })), false);
  assert.equal(isActiveTask(task({})), true);
});

test("提交部分接收后只重试未确认项，相同项使用原幂等键和配置", async () => {
  const videos = [{ id: 31, title: "视频甲" }, { id: 32, title: "视频乙" }];
  const key = analysisSelectionKey(77, videos);
  const submission = createAnalysisSubmission(key, videos, 3, 30);
  const calls = [];
  let first = true;
  const submit = async (...args) => {
    calls.push(args);
    if (args[0] === 32 && first) throw new Error("接收结果未确认");
    return task({ id: args[0], status: "QUEUED" });
  };
  await submitAnalysis(submission, submit);
  assert.equal(submission.items[0].task.status, "QUEUED");
  assert.match(submission.items[1].error.message, /未确认/);
  assert.equal(pendingAnalysisSubmission(analysisSelectionKey(77, [...videos].reverse())), submission);
  assert.equal(pendingAnalysisSubmission(analysisSelectionKey(88, videos)), null);
  first = false;
  await submitAnalysis(submission, submit);
  assert.equal(calls.length, 3);
  assert.deepEqual(calls[1], calls[2]);
  assert.equal(submission.items[1].task.status, "QUEUED");
  completeAnalysisSubmission(key);
  assert.equal(pendingAnalysisSubmission(key), null);
});

test("全部明确拒绝时允许重配并创建新 key；网络未知和部分接收继续保留原快照", async () => {
  for (const code of ["CREDIT_INSUFFICIENT", "MODEL_UNAVAILABLE", "CAPABILITY_UNSUPPORTED", "PRICE_NOT_READY"]) {
    const key = `definite-${code}`;
    const original = createAnalysisSubmission(key, [{ id: 51, title: "未接收视频" }], 101, 30);
    await submitAnalysis(original, async () => { throw new ApiError(code, "提交被拒绝", 409, null, ""); });
    assert.equal(canReconfigureAnalysisSubmission(original), true);
    assert.equal(canReconfigureAnalysisSubmission(pendingAnalysisSubmission(key)), true);
    const replacement = createAnalysisSubmission(key, [{ id: 51, title: "未接收视频" }], 202, 5);
    assert.notEqual(replacement.items[0].key, original.items[0].key);
    const calls = [];
    await submitAnalysis(replacement, async (...args) => { calls.push(args); return task({ status: "QUEUED" }); });
    assert.equal(calls[0][2], 5);
    assert.equal(calls[0][3], 202);
    completeAnalysisSubmission(key);
  }
  for (const code of ["NETWORK", "TIMEOUT", "BAD_RESPONSE", "INTERNAL_ERROR", "CONFLICT", "AUTHORIZATION_CHANGED"]) {
    const error = new ApiError(code, "结果未知", 0, null, "");
    assert.equal(isAnalysisSubmissionRejected(error), false);
    const key = `uncertain-${code}`;
    const submission = createAnalysisSubmission(key, [{ id: 61, title: "待确认视频" }], 101, 30);
    const originalKey = submission.items[0].key;
    await submitAnalysis(submission, async () => { throw error; });
    assert.equal(canReconfigureAnalysisSubmission(submission), false);
    assert.equal(pendingAnalysisSubmission(key).modelId, 101);
    assert.equal(pendingAnalysisSubmission(key).maxPoints, 30);
    assert.equal(pendingAnalysisSubmission(key).items[0].key, originalKey);
    completeAnalysisSubmission(key);
  }
  const mixed = createAnalysisSubmission("mixed", [{ id: 71, title: "已接收" }, { id: 72, title: "积分不足" }], 101, 30);
  await submitAnalysis(mixed, async id => {
    if (id === 72) throw new ApiError("CREDIT_INSUFFICIENT", "积分不足", 402, null, "");
    return task({ id, status: "QUEUED" });
  });
  assert.equal(canReconfigureAnalysisSubmission(mixed), false);
  assert.equal(pendingAnalysisSubmission("mixed").items[0].task.id, 71);
  const retryCalls = [];
  await submitAnalysis(mixed, async (...args) => { retryCalls.push(args); return task({ id: 72, status: "QUEUED" }); });
  assert.equal(retryCalls.length, 1);
  assert.equal(retryCalls[0][0], 72);
  completeAnalysisSubmission("mixed");
});

test("模型 A 提交超时后偏好改为 B，重新打开仍显示并重试 A，正常未锁定仍使用当前偏好", async context => {
  const modelA = { id: 101, displayName: "模型 A", acceptsImages: true, priceReady: true };
  const modelB = { id: 202, displayName: "模型 B", acceptsImages: true, priceReady: true };
  let currentModel = modelA.id;
  let preferenceRequests = 0;
  context.mock.method(globalThis, "fetch", async () => {
    preferenceRequests++;
    return Response.json({ code: "OK", data: [{ kind: "TEXT", selectedModelId: currentModel, options: [modelA, modelB] }] });
  });
  const scope = effectScope();
  context.after(() => scope.stop());
  const props = reactive({ active: true, requiresImages: true, disabled: false, modelValue: null, lockedValue: undefined });
  const updates = [];
  const selector = scope.run(() => useTextModelSelect(props, value => { props.modelValue = value; updates.push(value); }));
  await settle();
  assert.deepEqual(updates, [null, 101]);
  const videos = [{ id: 41, title: "模型快照测试" }];
  const key = analysisSelectionKey(91, videos);
  const submission = createAnalysisSubmission(key, videos, props.modelValue, 30);
  await submitAnalysis(submission, async () => { throw new Error("请求超时"); });
  props.active = false;
  await settle();
  currentModel = modelB.id;
  props.lockedValue = pendingAnalysisSubmission(key).modelId;
  props.disabled = true;
  props.active = true;
  updates.length = 0;
  await settle();
  assert.equal(selector.selectedId.value, 101);
  assert.equal(selector.selected.value.displayName, "模型 A");
  assert.equal(props.modelValue, 101);
  assert.deepEqual(updates, []);
  const beforeChange = preferenceRequests;
  await selector.change({ target: { value: "202" } });
  assert.equal(preferenceRequests, beforeChange);
  const retryCalls = [];
  await submitAnalysis(submission, async (...args) => { retryCalls.push(args); return task({ status: "QUEUED" }); });
  assert.equal(retryCalls[0][3], 101);
  assert.equal(retryCalls[0][1], submission.items[0].key);
  completeAnalysisSubmission(key);
  props.lockedValue = undefined;
  props.disabled = false;
  await settle();
  assert.equal(selector.selectedId.value, 202);
  assert.equal(props.modelValue, 202);
  assert.deepEqual(updates, [null, 202]);
});

test("锁定提交模型时取消未完成的偏好请求，迟到结果不覆盖提交模型", async context => {
  let finishOld;
  let oldSignal;
  let calls = 0;
  context.mock.method(globalThis, "fetch", async (_url, options) => {
    calls++;
    const result = Response.json({ code: "OK", data: [{ kind: "TEXT", selectedModelId: 202,
      options: [{ id: 101, displayName: "模型 A", acceptsImages: true, priceReady: true },
        { id: 202, displayName: "模型 B", acceptsImages: true, priceReady: true }] }] });
    if (calls === 1) { oldSignal = options.signal; return await new Promise(resolve => { finishOld = () => resolve(result); }); }
    return result;
  });
  const scope = effectScope();
  context.after(() => scope.stop());
  const props = reactive({ active: true, requiresImages: true, modelValue: 101, lockedValue: undefined });
  const updates = [];
  const selector = scope.run(() => useTextModelSelect(props, value => updates.push(value)));
  props.lockedValue = 101;
  await settle();
  assert.equal(oldSignal.aborted, true);
  finishOld();
  await settle();
  assert.equal(selector.selectedId.value, 101);
  assert.equal(selector.selected.value.displayName, "模型 A");
  assert.deepEqual(updates, [null]);
});

test("查询切换取消旧请求，迟到结果不能覆盖新列表；隐藏页面取消请求", async context => {
  let finishOld;
  let oldSignal;
  let calls = 0;
  context.mock.method(globalThis, "fetch", async (_input, options) => {
    calls++;
    if (calls === 1) { oldSignal = options.signal; return await new Promise(resolve => { finishOld = resolve; }); }
    return response([task({ title: "新结果", status: "SUCCEEDED" })]);
  });
  const scope = effectScope();
  context.after(() => scope.stop());
  const query = ref({ status: "", type: "", page: 1, pageSize: 20 });
  const visible = ref(true);
  const state = scope.run(() => useTaskList(query, visible));
  query.value = { ...query.value, type: "ANALYSIS" };
  await settle();
  assert.equal(oldSignal.aborted, true);
  finishOld(response([task({ title: "旧结果", status: "SUCCEEDED" })]));
  await settle();
  assert.equal(state.tasks.value[0].title, "新结果");
  visible.value = false;
  await settle();
  await state.refresh();
  assert.equal(calls, 2);
});

test("后台刷新保留现有行，连续暂时断线以有界退避持续恢复，也可手动刷新", async context => {
  const scheduled = [];
  const originalSetTimeout = globalThis.setTimeout;
  context.mock.method(globalThis, "setTimeout", (callback, ms, ...args) => {
    if (ms >= 3_000 && ms <= 30_000) { scheduled.push(callback); return originalSetTimeout(() => {}, 60_000); }
    return originalSetTimeout(callback, ms, ...args);
  });
  let failures = false;
  context.mock.method(globalThis, "fetch", async () => {
    if (failures) throw new Error("offline");
    return response([task({})]);
  });
  const scope = effectScope();
  context.after(() => scope.stop());
  const state = scope.run(() => useTaskList(ref({ status: "", type: "", page: 1, pageSize: 20 }), ref(true)));
  await settle();
  assert.equal(scheduled.length, 1);
  failures = true;
  for (let index = 0; index < 3; index++) {
    scheduled.shift()();
    assert.equal(state.tasks.value.length, 1);
    await settle();
  }
  assert.equal(scheduled.length, 1);
  assert.equal(state.error.value, null); assert.match(state.connectionMessage.value, /后台刷新/);
  scheduled.length = 0;
  failures = false;
  await state.refresh();
  assert.equal(state.error.value, null);
  assert.equal(scheduled.length, 1);
});

test("UNKNOWN 每 15 秒只查询原任务状态，晚到成功后停止轮询", async context => {
  const scheduled = [];
  const originalSetTimeout = globalThis.setTimeout;
  context.mock.method(globalThis, "setTimeout", (callback, ms, ...args) => {
    if (ms === 3_000 || ms === 15_000) { scheduled.push({ callback, ms }); return originalSetTimeout(() => {}, 60_000); }
    return originalSetTimeout(callback, ms, ...args);
  });
  let finalStatus = "UNKNOWN";
  const requests = [];
  context.mock.method(globalThis, "fetch", async (input, options) => {
    requests.push({ url: String(input), method: options.method });
    return response([task({ status: finalStatus })]);
  });
  const scope = effectScope();
  context.after(() => scope.stop());
  const state = scope.run(() => useTaskList(ref({ status: "", type: "", page: 1, pageSize: 20 }), ref(true)));
  await settle();
  assert.equal(isActiveTask(state.tasks.value[0]), false);
  assert.equal(needsTaskRefresh(state.tasks.value[0]), true);
  assert.equal(scheduled.length, 1);
  const next = scheduled.shift();
  assert.equal(next.ms, 15_000);
  finalStatus = "SUCCEEDED";
  next.callback();
  await settle();
  assert.equal(state.tasks.value[0].status, "SUCCEEDED");
  assert.equal(scheduled.length, 0);
  assert.equal(requests.length, 2);
  assert.ok(requests.every(request => request.method === "GET" && new URL(request.url).pathname === "/api/v1/tasks"));
});
