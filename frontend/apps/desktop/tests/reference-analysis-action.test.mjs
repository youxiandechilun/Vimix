import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { createPinia, setActivePinia } from "pinia";
import { createMemoryHistory, createRouter } from "vue-router";
import { componentServer, mountComponent, click, textOf, settle } from "./helpers/component-host.mjs";

const server = await componentServer(resolve(import.meta.dirname, ".."));
after(() => server.close());
const { default: Action } = await server.ssrLoadModule("/src/components/workbench/ReferenceAnalysisAction.vue");
const { referenceApi, modelApi } = await server.ssrLoadModule("/src/api/modules.ts");
const { ApiError } = await server.ssrLoadModule("/src/api/http.ts");
const { useSession } = await server.ssrLoadModule("/src/stores/session.ts");
const { completeAnalysisSubmission, analysisSelectionKey } = await server.ssrLoadModule("/src/components/creators/analysis-submission.ts");
const task = (id, status = "QUEUED", errorMessage = null) => ({ id, status, errorMessage, taskType: "ANALYSIS",
  errorCode: null, progressDone: null, progressTotal: null, isDev: false, createdAt: "2026-10-25T00:00:00Z" });
const button = (view, label) => view.nodes().find(node => node.tag === "button" && textOf(node).trim() === label);
let nextVideo = 8000;
async function mount(context, overrides = {}) {
  context.mock.method(modelApi, "preferences", async () => [{ kind: "TRANSCRIPTION", status: "LOCAL" }]);
  const pinia = createPinia(); setActivePinia(pinia);
  const session = useSession(pinia); session.profile = { id: 91 };
  const video = { id: nextVideo++, title: "未分析的参考视频" };
  context.after(() => completeAnalysisSubmission(analysisSelectionKey(91, [video])));
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: "/tasks", component: { template: "<div />" } }] });
  await router.push("/tasks");
  const view = await mountComponent(context, Action, { referenceVideo: video, latestTask: null, modelId: 101,
    modelSupportsImages: true, ...overrides }, { plugins: [pinia, router] });
  return { view, video, session };
}

test("选择未分析视频不启动模型，明确点击后按输入框模型与30积分授权提交，提交接收即退出忙态", async context => {
  const calls = []; let release; let poll;
  context.mock.method(referenceApi, "startAnalysis", (...args) => { calls.push(args); return new Promise(resolve => { release = resolve; }); });
  context.mock.method(referenceApi, "task", () => new Promise(resolve => { poll = resolve; }));
  const { view, video } = await mount(context);
  assert.equal(calls.length, 0);
  assert.match(textOf(view.host), /先分析视频/);
  await click(button(view, "分析视频"));
  assert.equal(button(view, "提交中…").props.disabled, true);
  await click(button(view, "提交中…"));
  assert.equal(calls.length, 1);
  assert.deepEqual([calls[0][0], calls[0][2], calls[0][3]], [video.id, 30, 101]);
  release(task(501)); await settle();
  assert.match(textOf(view.host), /分析已提交，等待执行/);
  assert.equal(button(view, "提交中…"), undefined);
  assert.match(textOf(view.host), /查看任务列表/);
  poll(task(501, "RUNNING")); await settle();
});

test("所选文字模型不支持看图时禁止分析并说明应在输入框更换，不静默选择其他模型", async context => {
  const calls = [];
  context.mock.method(referenceApi, "startAnalysis", async (...args) => { calls.push(args); return task(502); });
  const { view } = await mount(context, { modelSupportsImages: false });
  assert.equal(button(view, "分析视频").props.disabled, true);
  assert.match(textOf(view.host), /请在输入框选择支持看图的文本模型/);
  await click(button(view, "分析视频"));
  assert.equal(calls.length, 0);
});

test("已有待核实分析仅查询原任务，刷新不重新提交", async context => {
  const submissions = [], queries = [];
  context.mock.method(referenceApi, "startAnalysis", async (...args) => { submissions.push(args); return task(503); });
  context.mock.method(referenceApi, "task", async id => { queries.push(id); return task(id, "UNKNOWN"); });
  const { view } = await mount(context, { latestTask: task(503, "UNKNOWN") });
  assert.match(textOf(view.host), /分析结果待核实，请勿重复提交/);
  assert.equal(button(view, "分析视频"), undefined);
  await click(button(view, "刷新进度"));
  assert.deepEqual(queries, [503, 503]);
  assert.equal(submissions.length, 0);
});

test("后台分析结束通知父组件重读真实报告，失败不显示分析成功且不自动续发模型请求", async context => {
  context.mock.timers.enable({ apis: ["setTimeout"] });
  let calls = 0, completed = 0;
  context.mock.method(referenceApi, "task", async id => task(id, ++calls === 1 ? "RUNNING" : "FAILED", "媒体准备失败"));
  const { view } = await mount(context, { latestTask: task(504), onCompleted: () => completed++ });
  assert.match(textOf(view.host), /正在分析/);
  context.mock.timers.tick(3000); await settle();
  assert.equal(completed, 1);
  assert.match(textOf(view.host), /媒体准备失败/);
  assert.equal(button(view, "重新分析").props.disabled, false);
  context.mock.timers.tick(60000); await settle();
  assert.equal(calls, 2);
  assert.equal(completed, 1);
});

test("分析进度连续断线超过三次持续后台恢复，中性提示且手动刷新仍可用", async context => {
  context.mock.timers.enable({ apis: ["setTimeout"] });
  let calls = 0, fail = true;
  context.mock.method(referenceApi, "task", async id => { calls++; if (fail) throw new ApiError("NETWORK", "进度网络故障", 0, null, ""); return task(id, "RUNNING"); });
  const { view } = await mount(context, { latestTask: task(505) });
  context.mock.timers.tick(15000); await settle();
  context.mock.timers.tick(15000); await settle();
  assert.equal(calls, 3);
  context.mock.timers.tick(60000); await settle();
  assert.equal(calls, 4);
  assert.match(textOf(view.host), /正在后台核实分析进度/);
  assert.equal(view.nodes().some(node=>node.props.role==="alert"),false);
  fail = false; await click(button(view, "刷新进度"));
  assert.equal(calls, 5);
  assert.doesNotMatch(textOf(view.host), /正在后台核实分析进度/);
});

test("切换账号中止旧进度查询，迟到终态不触发新账号报告更新", async context => {
  let finish, signal, completed = 0, calls = 0;
  context.mock.method(referenceApi, "task", (id, abort) => { calls++; signal = abort; return new Promise(resolve => { finish = resolve; }); });
  const { view, session } = await mount(context, { latestTask: task(506), onCompleted: () => completed++ });
  session.profile = { id: 92 }; await settle();
  assert.equal(signal.aborted, true);
  finish(task(506, "SUCCEEDED")); await settle();
  assert.equal(completed, 0);
  assert.equal(calls, 1);
  assert.match(textOf(view.host), /先分析视频/);
});

test("切换参考后旧提交回执不替换当前视频任务", async context => {
  let finish;
  context.mock.method(referenceApi, "startAnalysis", () => new Promise(resolve => { finish = resolve; }));
  const { view } = await mount(context);
  await click(button(view, "分析视频"));
  view.props.value = { ...view.props.value, referenceVideo: { id: 8999, title: "新的参考视频" } };
  await settle(); finish(task(507)); await settle();
  assert.match(textOf(view.host), /先分析视频/);
  assert.equal(button(view, "分析视频").props.disabled, false);
  assert.doesNotMatch(textOf(view.host), /分析已提交/);
});

test("其他窗口已提交产生冲突时读取原分析任务，不用新请求键绕过防重", async context => {
  let submissions = 0;
  context.mock.method(referenceApi, "startAnalysis", async () => { submissions++; throw new ApiError("CONFLICT", "已有活动分析", 409, null, ""); });
  context.mock.method(referenceApi, "analyses", async () => ({ versions: [], latestTask: task(508, "RUNNING") }));
  context.mock.method(referenceApi, "task", async id => task(id, "RUNNING"));
  const { view } = await mount(context);
  await click(button(view, "分析视频"));
  assert.match(textOf(view.host), /正在分析参考视频/);
  assert.equal(submissions, 1);
  assert.equal(button(view, "分析视频"), undefined);
});

test("页面隐藏中止进度请求，恢复后只查原任务，迟到响应不覆盖新状态", async context => {
  let finish, oldSignal, calls = 0, completed = 0;
  context.mock.method(referenceApi, "task", (id, signal) => {
    calls++;
    if (calls === 1) { oldSignal = signal; return new Promise(resolve => { finish = resolve; }); }
    return Promise.resolve(task(id, "FAILED", "视频获取失败"));
  });
  const { view } = await mount(context, { latestTask: task(509), onCompleted: () => completed++ });
  document.hidden = true; view.documentEvent("visibilitychange"); await settle();
  assert.equal(oldSignal.aborted, true);
  document.hidden = false; view.documentEvent("visibilitychange"); await settle();
  assert.equal(calls, 2);
  assert.match(textOf(view.host), /视频获取失败/);
  finish(task(509, "SUCCEEDED")); await settle();
  assert.match(textOf(view.host), /视频获取失败/);
  assert.equal(completed, 1);
});

test("提交超时后确认原提交沿用原键模型与授权，不受当前输入框模型改变影响", async context => {
  const calls = []; let failed = true;
  context.mock.method(referenceApi, "startAnalysis", async (...args) => {
    calls.push(args); if (failed) throw new Error("提交超时"); return task(510);
  });
  context.mock.method(referenceApi, "task", async id => task(id, "RUNNING"));
  const { view } = await mount(context);
  await click(button(view, "分析视频"));
  assert.match(textOf(view.host), /接收结果未确认/);
  view.props.value = { ...view.props.value, modelId: 202, modelSupportsImages: false };
  await settle();
  assert.equal(button(view, "确认原提交结果").props.disabled, false);
  failed = false; await click(button(view, "确认原提交结果"));
  assert.equal(calls.length, 2);
  assert.deepEqual(calls[0], calls[1]);
  assert.match(textOf(view.host), /正在分析参考视频/);
});
