import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { h, ref } from "vue";
import { createPinia, setActivePinia } from "pinia";
import { createMemoryHistory, createRouter } from "vue-router";
import { componentServer, mountComponent, click, textOf, settle } from "./helpers/component-host.mjs";

const server = await componentServer(resolve(import.meta.dirname, ".."));
after(() => server.close());
const { default: TaskActivityDialog } = await server.ssrLoadModule("/src/pages/tasks/components/TaskActivityDialog.vue");
const { taskApi } = await server.ssrLoadModule("/src/pages/tasks/task-api.ts");
const { default: TasksPage } = await server.ssrLoadModule("/src/pages/tasks/TasksPage.vue");
const { creatorApi, modelApi } = await server.ssrLoadModule("/src/api/modules.ts");
const { useSession } = await server.ssrLoadModule("/src/stores/session.ts");
const activity = (id, stepCount = 0) => ({ task: { id, title: `任务${id}`, status: "RUNNING", progressText: "正在处理" },
  steps: Array.from({ length: stepCount }, (_, index) => ({ id: index + 1, stepNo: index + 1, stepType: "ANALYSIS", status: "RUNNING",
    progressText: `处理步骤${index + 1}`, errorMessage: null, startedAt: null, finishedAt: null })), errorCode: null });
const closeButton = view => view.nodes().find(node => node.tag === "button" && node.props["aria-label"] === "关闭");
const dialogs = view => view.nodes().filter(node => node.props.role === "dialog");

async function mount(context, initialId = 21) {
  const taskId = ref(initialId);
  const shown = ref(true);
  const parent = { setup: () => () => shown.value ? h(TaskActivityDialog, { taskId: taskId.value, onClose: () => { taskId.value = null; } }) : null };
  return { ...await mountComponent(context, parent, {}), taskId, shown };
}

test("任务日志关闭按钮和 Escape 均关闭弹窗，关闭中止请求，晚到响应不重新打开", async context => {
  const requests = [];
  context.mock.method(taskApi, "activity", (id, signal) => new Promise(resolve => requests.push({ id, signal, resolve })));
  const view = await mount(context);
  assert.equal(dialogs(view).length, 1);
  assert.match(textOf(view.body), /正在加载日志/);
  await click(closeButton(view)); await settle();
  assert.equal(view.taskId.value, null);
  assert.equal(requests[0].signal.aborted, true);
  assert.equal(dialogs(view).length, 0);
  requests[0].resolve(activity(21)); await settle();
  assert.equal(dialogs(view).length, 0);
  view.taskId.value = 22; await settle();
  assert.equal(dialogs(view).length, 1);
  view.key("Escape"); await settle(); await settle();
  assert.equal(view.taskId.value, null);
  assert.equal(requests[1].signal.aborted, true);
  assert.equal(view.listenerCount("keydown"), 0);
  requests[1].resolve(activity(22)); await settle();
  assert.equal(dialogs(view).length, 0);
});

test("任务列表长日志反复打开、刷新读取中关闭，晚到刷新不重新打开", async context => {
  const row = { id: 21, taskType: "ANALYSIS", title: "测试任务", status: "FAILED", progressText: "处理失败",
    progressDone: null, progressTotal: null, errorMessage: null, referenceVideoId: null, analysisId: null, projectId: null,
    creatorId: null, creatorName: null, inputTokens: null, outputTokens: null, canCancel: false,
    createdAt: "2026-10-25T00:00:00Z", updatedAt: "2026-10-25T00:00:00Z" };
  context.mock.method(taskApi, "list", async () => ({ list: [row], total: 1, page: 1, pageSize: 20 }));
  const pending = [];
  let requestCount = 0;
  context.mock.method(taskApi, "activity", (id, signal) => {
    requestCount++;
    if (requestCount % 2) return Promise.resolve(activity(id, 120));
    return new Promise(resolve => pending.push({ signal, resolve }));
  });
  context.mock.method(creatorApi, "list", async () => []);
  context.mock.method(modelApi, "preferences", async () => []);
  const pinia = createPinia(); setActivePinia(pinia); useSession(pinia).profile = { id: 51 };
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: "/tasks", component: TasksPage }] });
  await router.push("/tasks");
  const view = await mountComponent(context, TasksPage, {}, { plugins: [pinia, router] });
  const logs = view.nodes().find(node => node.tag === "button" && textOf(node).trim() === "日志");
  for (let index = 0; index < 3; index++) {
    await click(logs);
    assert.equal(dialogs(view).length, 1);
    assert.match(textOf(view.body), /处理步骤120/);
    const refresh = view.nodes().find(node => node.tag === "button" && textOf(node).trim() === "刷新" && dialogs(view)[0].contains(node));
    await click(refresh);
    assert.equal(refresh.props.disabled, true);
    await click(closeButton(view)); await settle();
    assert.equal(pending[index].signal.aborted, true);
    assert.equal(dialogs(view).length, 0);
    pending[index].resolve(activity(21, 121)); await settle();
    assert.equal(dialogs(view).length, 0);
  }
  assert.equal(requestCount, 6);
});

test("关闭事件同步中止读取，不等待父层下次渲染；卸载也取消读取并清理键盘监听", async context => {
  const requests = [];
  context.mock.method(taskApi, "activity", (id, signal) => new Promise(resolve => requests.push({ id, signal, resolve })));
  const view = await mount(context);
  closeButton(view).props.onClick();
  assert.equal(requests[0].signal.aborted, true);
  assert.equal(view.taskId.value, null);
  await settle(); await settle();
  view.taskId.value = 22; await settle();
  assert.equal(requests[1].signal.aborted, false);
  view.shown.value = false; await settle();
  assert.equal(requests[1].signal.aborted, true);
  assert.equal(view.listenerCount("keydown"), 0);
  requests.forEach(request => request.resolve(activity(request.id)));
  await settle();
  assert.equal(dialogs(view).length, 0);
});

test("旧任务的读取失败晚到不能覆盖重新打开的新任务日志", async context => {
  let rejectPrevious;
  context.mock.method(taskApi, "activity", (id, signal) => {
    if (id === 21 && !rejectPrevious) return new Promise((_resolve, reject) => { rejectPrevious = reject; });
    assert.equal(signal.aborted, false);
    return Promise.resolve(activity(id));
  });
  const view = await mount(context);
  await click(closeButton(view)); await settle();
  view.taskId.value = 22; await settle();
  rejectPrevious(new Error("旧任务读取失败")); await settle();
  assert.match(textOf(view.body), /任务22/);
  assert.doesNotMatch(textOf(view.body), /旧任务读取失败/);
  assert.equal(dialogs(view).length, 1);
});
