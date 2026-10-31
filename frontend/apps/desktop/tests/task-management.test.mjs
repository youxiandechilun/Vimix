import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { effectScope, nextTick, ref } from "vue";
import { createServer } from "vite";
import { mountComposable } from "./helpers/composable-host.mjs";

const root = resolve(import.meta.dirname, "..");
const server = await createServer({ root, configFile: false, appType: "custom", logLevel: "silent",
  resolve: { alias: { "@": resolve(root, "src") } }, server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true } });
after(() => server.close());
const { taskApi, parseTaskPage, parseTaskActivity } = await server.ssrLoadModule("/src/pages/tasks/task-api.ts");
const { parseTaskFilters, taskFilterRoute, taskListQuery, emptyTaskFilters, validDate } = await server.ssrLoadModule("/src/pages/tasks/task-filter.ts");
const { TASK_TYPES, taskProgressPercent, canRetryTask, retryReferenceIds, tokenCount, taskResultLink, taskStepLabel } = await server.ssrLoadModule("/src/pages/tasks/task-display.ts");
const { useTaskList } = await server.ssrLoadModule("/src/pages/tasks/use-task-list.ts");
const { useTaskActions } = await server.ssrLoadModule("/src/pages/tasks/use-task-actions.ts");
const { useTaskCreators } = await server.ssrLoadModule("/src/pages/tasks/use-task-creators.ts");
const { ApiError } = await server.ssrLoadModule("/src/api/http.ts");
const { referenceApi, workbenchApi, creatorApi, modelApi } = await server.ssrLoadModule("/src/api/modules.ts");
const task = (overrides = {}) => ({ id: 2, taskType: "ANALYSIS", status: "RUNNING", title: "测试视频", progressText: "获取媒体",
  progressDone: null, progressTotal: null, errorMessage: null, referenceVideoId: 4, analysisId: null, projectId: null,
  creatorId: 7, creatorName: "测试博主", inputTokens: null, outputTokens: null, canCancel: false, hasConversation: false,
  createdAt: "2026-10-24T10:00:00Z", updatedAt: "2026-10-24T10:01:00Z", ...overrides });
const page = list => ({ list, total: list.length, page: 1, pageSize: 20 });
const response = list => Response.json({ code: "OK", message: "", traceId: "", data: page(list) });
const settle = async () => { await nextTick(); await new Promise(resolve => setImmediate(resolve)); };

test("日期筛选使用上海日界线，结束日不包含下一日；无效路由值不进入查询", () => {
  const filters = parseTaskFilters({ keyword: " 视频 ", creatorId: "7", startDate: "2026-10-24", endDate: "2026-10-25", status: "FAILED" });
  assert.deepEqual(taskListQuery(filters, 2, 50), { keyword: "视频", creatorId: 7, status: "FAILED", type: "", page: 2, pageSize: 50,
    createdFrom: "2026-10-23T16:00:00.000Z", createdTo: "2026-10-25T16:00:00.000Z" });
  assert.deepEqual(taskFilterRoute(filters, 2), { keyword: " 视频 ", creatorId: 7, status: "FAILED", startDate: "2026-10-24", endDate: "2026-10-25", page: 2 });
  assert.deepEqual(parseTaskFilters({ creatorId: "-1", startDate: "2026-02-30", endDate: ["2026-10-25"], type: ["ANALYSIS"] }), emptyTaskFilters());
  assert.equal(validDate("2024-02-29"), true);
  assert.equal(validDate("2026-02-29"), false);
  assert.equal(validDate("2026-1-1"), false);
});

test("任务 API 传递全部筛选参数，严格检查 Token 与取消能力，未知用量保留 null", async context => {
  let url;
  context.mock.method(globalThis, "fetch", async input => { url = new URL(String(input)); return response([task()]); });
  const result = await taskApi.list({ status: "FAILED", type: "ANALYSIS", keyword: "  视频 & 甲  ", creatorId: 7,
    createdFrom: "2026-10-23T16:00:00.000Z", createdTo: "2026-10-25T16:00:00.000Z", page: 1, pageSize: 20 });
  assert.equal(url.searchParams.get("keyword"), "视频 & 甲");
  assert.equal(url.searchParams.get("creatorId"), "7");
  assert.equal(url.searchParams.get("createdFrom"), "2026-10-23T16:00:00.000Z");
  assert.equal(url.searchParams.get("createdTo"), "2026-10-25T16:00:00.000Z");
  assert.equal(result.list[0].inputTokens, null);
  for (const override of [{ inputTokens: -1 }, { outputTokens: "0" }, { canCancel: "true" }, { hasConversation: "true" }, { creatorId: -3 }, { creatorName: 2 }, { analysisId: "4" }]) {
    assert.throws(() => parseTaskPage(page([task(override)])), /格式不完整/);
  }
  const missing = task(); delete missing.canCancel;
  assert.throws(() => parseTaskPage(page([missing])), /格式不完整/);
  assert.equal(tokenCount(null), "—");
  assert.equal(tokenCount(0), "0");
  assert.equal(tokenCount(1234), "1,234");
});

test("分析结果链接指向当前任务保存的精确版本，已保存后失败仍可查看", () => {
  assert.equal(taskResultLink(task({ status: "SUCCEEDED" })), null);
  assert.equal(taskResultLink(task({ status: "PARTIAL" })), null);
  assert.deepEqual(taskResultLink(task({ status: "FAILED", analysisId: 37 })), { to: "/references/4/analysis?version=37", label: "查看分析" });
  assert.equal(taskResultLink(task({ status: "SUCCEEDED", analysisId: 37, referenceVideoId: null })), null);
});

test("创作工坊文字任务返回原项目并携带恢复任务ID，旧任务入口保持原行为", () => {
  assert.equal(TASK_TYPES.STUDIO, "创作工坊文字任务");
  for (const status of ["RUNNING", "UNKNOWN", "SUCCEEDED", "FAILED"]) assert.deepEqual(taskResultLink(task({ id: 81, taskType: "STUDIO", projectId: 7, status })),
    { to: "/studio/7?section=creative&tab=cast&aiTask=81", label: "查看创作工坊" });
  assert.equal(taskResultLink(task({ taskType: "STUDIO", projectId: null })), null);
  for (const taskType of ["CHAT", "GENERATE", "REDO_SHOT", "COMPOSE", "SPEECH", "VIDEO_REVIEW"]) {
    assert.deepEqual(taskResultLink(task({ taskType, projectId: 7, hasConversation: true })), { to: "/workbench/7", label: "查看会话" });
    assert.equal(taskResultLink(task({ taskType, projectId: 7, hasConversation: false })), null);
    assert.equal(taskResultLink(task({ taskType, projectId: null, hasConversation: true })), null);
  }
  assert.deepEqual(taskResultLink(task({ taskType: "DISTILL", projectId: 7, status: "SUCCEEDED" })), { to: "/rules", label: "查看规则" });
  assert.equal(TASK_TYPES.ANALYSIS, "视频分析"); assert.equal(TASK_TYPES.GENERATE, "生成镜头");
});

test("任务步骤使用真实后端类型，未知类型保留已脱敏阶段说明", () => {
  for (const [stepType, label] of [["MEDIA_FETCH", "获取媒体"], ["MODEL_START", "启动模型"], ["ANALYSIS", "视频分析"],
    ["DISTILL", "提炼规则"], ["PLAN_SAVE", "保存可编辑方案"], ["IMAGE", "生成图片"], ["VIDEO", "生成视频"], ["COMPOSE", "合成成片"]]) {
    assert.equal(taskStepLabel({ stepType, progressText: "" }), label);
  }
  assert.equal(taskStepLabel({ stepType: "FUTURE_STEP", progressText: "正在核对结果" }), "正在核对结果");
  assert.equal(taskStepLabel({ stepType: "FUTURE_STEP", progressText: "" }), "执行步骤");
});

test("博主筛选在身份变更时立即清空，旧账号迟到响应和失败不能恢复旧数据", async context => {
  const pending = [];
  context.mock.method(creatorApi, "list", async () => new Promise((resolve, reject) => { pending.push({ resolve, reject }); }));
  const scope = effectScope(); context.after(() => scope.stop());
  const identity = ref(1);
  const state = scope.run(() => useTaskCreators(identity));
  pending[0].resolve([{ id: 11, nickname: "账号A博主" }]); await settle();
  assert.deepEqual(state.creators.value.map(creator => creator.id), [11]);
  const oldRefresh = state.refresh();
  identity.value = 2;
  assert.deepEqual(state.creators.value, []);
  pending[1].resolve([{ id: 12, nickname: "账号A迟到博主" }]); await oldRefresh;
  assert.deepEqual(state.creators.value, []);
  pending[2].reject(new Error("当前账号博主加载失败")); await settle();
  assert.deepEqual(state.creators.value, []);
  assert.match(state.error.value, /加载失败/);
  const retry = state.refresh();
  pending[3].resolve([{ id: 21, nickname: "账号B博主" }]); await retry;
  assert.deepEqual(state.creators.value.map(creator => creator.id), [21]);
  identity.value = null;
  assert.deepEqual(state.creators.value, []);
  assert.equal(state.error.value, null);
});

test("进度只取真实计数，失败不能显示满条；UNKNOWN 不可收费重试，重复视频只取一条", () => {
  assert.equal(taskProgressPercent(task()), null);
  assert.equal(taskProgressPercent(task({ progressDone: 2, progressTotal: 3 })), 66);
  assert.equal(taskProgressPercent(task({ progressDone: 4, progressTotal: 3 })), null);
  assert.equal(taskProgressPercent(task({ progressDone: 0, progressTotal: 0 })), null);
  assert.equal(taskProgressPercent(task({ status: "FAILED", progressDone: 3, progressTotal: 3 })), null);
  assert.equal(taskProgressPercent(task({ status: "SUCCEEDED", progressDone: 3, progressTotal: 3 })), 100);
  assert.equal(canRetryTask(task({ status: "UNKNOWN" })), false);
  assert.equal(canRetryTask(task({ status: "SUCCEEDED" })), false);
  assert.equal(canRetryTask(task({ status: "FAILED", taskType: "CHAT" })), false);
  assert.equal(canRetryTask(task({ status: "CANCELLED", referenceVideoId: null })), false);
  assert.deepEqual(retryReferenceIds([task({ status: "FAILED" }), task({ id: 3, status: "CANCELLED" }),
    task({ id: 4, status: "FAILED", referenceVideoId: 5 }), task({ id: 5, status: "UNKNOWN", referenceVideoId: 6 })]), [4, 5]);
});

test("任务日志校验步骤与时间，详情 GET 不执行取消或重试", async context => {
  const body = { task: task(), steps: [{ id: 1, stepNo: 1, stepType: "FETCH_MEDIA", status: "RUNNING", progressText: "获取媒体",
    errorMessage: null, startedAt: "2026-10-24T10:00:00Z", finishedAt: null }], errorCode: null };
  let request;
  context.mock.method(globalThis, "fetch", async (input, options) => { request = { url: new URL(String(input)), method: options.method };
    return Response.json({ code: "OK", data: body }); });
  assert.deepEqual(await taskApi.activity(2), body);
  assert.equal(request.url.pathname, "/api/v1/tasks/2/activity");
  assert.equal(request.method, "GET");
  assert.throws(() => parseTaskActivity({ ...body, steps: [{ ...body.steps[0], finishedAt: "bad" }] }), /格式不完整/);
  assert.throws(() => parseTaskActivity({ ...body, steps: [{ ...body.steps[0], stepNo: "1" }] }), /格式不完整/);
});

test("关闭自动刷新会清除轮询，手动刷新仍可用，开启恢复；隐藏后停止请求", async context => {
  const timers = new Map(); let seq = 0; let calls = 0;
  const originalSetTimeout = globalThis.setTimeout;
  const originalClearTimeout = globalThis.clearTimeout;
  context.mock.method(globalThis, "setTimeout", (callback, ms, ...args) => {
    if (ms === 3_000 || ms === 15_000) { const id = ++seq; timers.set(id, { callback, ms }); return id; }
    return originalSetTimeout(callback, ms, ...args);
  });
  context.mock.method(globalThis, "clearTimeout", id => { if (timers.has(id)) timers.delete(id); else originalClearTimeout(id); });
  context.mock.method(globalThis, "fetch", async () => { calls++; return response([task()]); });
  const scope = effectScope(); context.after(() => scope.stop());
  const enabled = ref(true); const visible = ref(true);
  const state = scope.run(() => useTaskList(ref({ status: "", type: "", page: 1, pageSize: 20 }), visible, enabled));
  await settle(); assert.equal(calls, 1); assert.equal(timers.size, 1);
  enabled.value = false;
  await settle(); assert.equal(timers.size, 0); assert.equal(calls, 1);
  await state.refresh(); assert.equal(calls, 2); assert.equal(timers.size, 0);
  enabled.value = true;
  await settle(); assert.equal(calls, 3); assert.equal(timers.size, 1);
  visible.value = false;
  await settle(); assert.equal(timers.size, 0);
  await state.refresh(); assert.equal(calls, 3);
});

test("任务列表使用自动链的服务端RUNNING状态继续刷新，发现合成任务并在全链完成后停止", async context => {
  const timers = new Map(); let sequence = 0; let reads = 0;
  const realSet = globalThis.setTimeout, realClear = globalThis.clearTimeout;
  context.mock.method(globalThis, "setTimeout", (callback, delay, ...args) => {
    if (delay === 3000) { const id = ++sequence; timers.set(id, callback); return id; }
    return realSet(callback, delay, ...args);
  });
  context.mock.method(globalThis, "clearTimeout", id => { if (!timers.delete(id)) realClear(id); });
  const source = status => task({ id: 81, taskType: "GENERATE", status, projectId: 8, referenceVideoId: null,
    progressDone: 3, progressTotal: 3, progressText: status === "RUNNING" ? "片段已生成，正在自动拼接" : "已完成" });
  const compose = status => task({ id: 82, taskType: "COMPOSE", status, projectId: 8, referenceVideoId: null });
  const snapshots = [[source("RUNNING")], [source("RUNNING"), compose("QUEUED")], [source("SUCCEEDED"), compose("SUCCEEDED")]];
  context.mock.method(taskApi, "list", async () => page(snapshots[Math.min(reads++, snapshots.length - 1)]));
  const scope = effectScope(); context.after(() => scope.stop());
  const state = scope.run(() => useTaskList(ref({ status: "", type: "", page: 1, pageSize: 20 }), ref(true), ref(true)));
  await settle();
  assert.equal(timers.size, 1); assert.equal(state.tasks.value[0].progressText, "片段已生成，正在自动拼接");
  for (let step = 1; step <= 2; step++) {
    const [id, callback] = [...timers][0]; timers.delete(id); callback(); await settle();
    assert.equal(reads, step + 1);
    assert.deepEqual(state.tasks.value.map(value => value.id), [81, 82]);
    assert.equal(timers.size, step === 1 ? 1 : 0);
  }
});

test("请求尚未完成时关自动刷新，结果仍显示但不排下一次轮询", async context => {
  let finish; const scheduled = [];
  const originalSetTimeout = globalThis.setTimeout;
  context.mock.method(globalThis, "setTimeout", (callback, ms, ...args) => {
    if (ms === 3_000 || ms === 15_000) scheduled.push(ms);
    return originalSetTimeout(callback, ms, ...args);
  });
  context.mock.method(globalThis, "fetch", async () => new Promise(resolve => { finish = resolve; }));
  const scope = effectScope(); context.after(() => scope.stop());
  const enabled = ref(true);
  const state = scope.run(() => useTaskList(ref({ status: "", type: "", page: 1, pageSize: 20 }), ref(true), enabled));
  enabled.value = false; await settle(); finish(response([task()])); await settle();
  assert.equal(state.tasks.value.length, 1);
  assert.deepEqual(scheduled, []);
});

test("批量取消严格遵循 canCancel 并逐项报告，不把拒绝和网络失败当成功", async context => {
  const called = []; let refreshed = 0;
  context.mock.method(workbenchApi, "cancelTask", async id => { called.push(id); if (id === 4) throw new Error("offline"); return id === 2; });
  context.mock.method(modelApi, "preferences", async () => [{ kind: "TRANSCRIPTION", status: "LOCAL" }]);
  const actions = mountComposable(context, () => useTaskActions(async () => { refreshed++; }, ref(1)));
  await actions.cancel([task({ id: 1, status: "RUNNING", canCancel: false }), task({ id: 2, canCancel: true }),
    task({ id: 3, canCancel: true }), task({ id: 4, canCancel: true })]);
  assert.deepEqual(called, [2, 3, 4]);
  assert.deepEqual(actions.results.value.map(item => item.success), [true, false, false]);
  assert.equal(refreshed, 1);
  assert.equal(actions.busy.value, false);
});

test("重试去重读取参考视频后直接提交，部分读取失败保留结果，不处理待核实任务", async context => {
  const reads = []; let writes = 0;
  context.mock.method(modelApi, "preferences", async () => [{ kind: "TRANSCRIPTION", status: "LOCAL" }]);
  context.mock.method(referenceApi, "get", async id => { reads.push(id); if (id === 5) throw new Error("missing"); return { id, title: "视频" }; });
  context.mock.method(referenceApi, "startAnalysis", async (_id, _key, maxPoints, modelId) => {
    writes++; assert.equal(maxPoints, 30); assert.equal(modelId, 101); return task({ status: "QUEUED" });
  });
  const actions = mountComposable(context, () => useTaskActions(async () => {}, ref(1)));
  await settle();
  await actions.prepareRetry([task({ status: "FAILED" }), task({ id: 3, status: "CANCELLED" }),
    task({ id: 4, status: "FAILED", referenceVideoId: 5 }), task({ id: 5, status: "UNKNOWN", referenceVideoId: 6 })], 101);
  assert.deepEqual(reads, [4, 5]);
  assert.equal(writes, 1);
  assert.equal(actions.results.value[0].success, false);
  assert.equal(actions.results.value[0].id, 4);
  assert.equal(actions.results.value[1].success, true);
});

test("任务查询连续断线超过三次仍退避恢复，初始空列表也不永久卡住或堆红块", async context => {
  const timers = new Map(); let seq = 0, reads = 0;
  const originalSet = setTimeout, originalClear = clearTimeout;
  context.mock.method(globalThis, "setTimeout", (callback, ms, ...args) => {
    if (ms >= 3000 && ms <= 30000) { const id = ++seq; timers.set(id, { callback, ms }); return id; }
    return originalSet(callback, ms, ...args);
  });
  context.mock.method(globalThis, "clearTimeout", id => { if (!timers.delete(id)) originalClear(id); });
  context.mock.method(taskApi, "list", async () => { if (++reads <= 4) throw new ApiError("NETWORK", "断线", 0, null, ""); return page([task({ status: "SUCCEEDED" })]); });
  const scope = effectScope(); context.after(() => scope.stop());
  const result = scope.run(() => useTaskList(ref({ status: "", type: "", page: 1, pageSize: 20 }), ref(true), ref(true)));
  await settle();
  for (let index = 0; index < 4; index++) {
    assert.equal(result.error.value, null); assert.match(result.connectionMessage.value, /后台刷新/); assert.equal(timers.size, 1);
    const [id, value] = [...timers][0]; assert.ok(value.ms <= 30000); timers.delete(id); value.callback(); await settle();
  }
  assert.equal(reads, 5); assert.equal(result.tasks.value[0].status, "SUCCEEDED");
  assert.equal(result.connectionMessage.value, null); assert.equal(timers.size, 0);
});
