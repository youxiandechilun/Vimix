import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { createPinia, setActivePinia } from "pinia";
import { createMemoryHistory, createRouter } from "vue-router";
import { componentServer, mountComponent, click, textOf, settle } from "./helpers/component-host.mjs";

const server = await componentServer(resolve(import.meta.dirname, ".."));
after(() => server.close());
const { default: TasksPage } = await server.ssrLoadModule("/src/pages/tasks/TasksPage.vue");
const { taskApi } = await server.ssrLoadModule("/src/pages/tasks/task-api.ts");
const { creatorApi, modelApi } = await server.ssrLoadModule("/src/api/modules.ts");
const { useSession } = await server.ssrLoadModule("/src/stores/session.ts");
const { useToast } = await server.ssrLoadModule("/src/stores/toast.ts");
const task = (id, status = "FAILED") => ({ id, title: `隔离测试视频 ${id}`, taskType: "ANALYSIS", status,
  progressText: "", progressDone: null, progressTotal: null, errorMessage: null, referenceVideoId: null,
  analysisId: null, projectId: null, creatorId: null, creatorName: null, inputTokens: null, outputTokens: null,
  canCancel: false, createdAt: "2026-10-25T00:00:00Z", updatedAt: "2026-10-25T00:00:00Z" });
const dialogs = view => view.nodes().filter(node => node.props.role === "dialog");
const button = (view, label, within = null) => view.nodes().find(node => node.tag === "button" &&
  textOf(node).trim() === label && (!within || within.contains(node)));
const removeButton = (view, id) => {
  const row = view.nodes().find(node => node.tag === "tr" && textOf(node).includes(`#${id}`));
  return row ? button(view, "删除", row) : undefined;
};
const settleClose = async view => { for (let tick = 0; tick < 6 && dialogs(view).length; tick++) await settle(); };

async function mount(context, rows, path = "/tasks") {
  context.mock.method(taskApi, "list", async () => ({ list: [...rows], total: rows.length, page: 1, pageSize: 20 }));
  context.mock.method(creatorApi, "list", async () => []);
  context.mock.method(modelApi, "preferences", async () => []);
  const pinia = createPinia(); setActivePinia(pinia); useSession(pinia).profile = { id: 51 };
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: "/tasks", component: TasksPage }] });
  await router.push(path);
  const view = await mountComponent(context, TasksPage, {}, { plugins: [pinia, router] });
  return { ...view, toast: useToast(pinia) };
}

test("行内删除打开确认弹窗，准确显示任务名；取消、Escape、关闭与遮罩均不删除", async context => {
  const calls = [];
  context.mock.method(taskApi, "remove", async id => { calls.push(id); });
  const view = await mount(context, [task(21)]);
  for (const close of ["取消", "Escape", "关闭", "遮罩"]) {
    await click(removeButton(view, 21));
    const dialog = dialogs(view)[0];
    assert.equal(dialogs(view).length, 1);
    assert.match(textOf(dialog), /隔离测试视频 21/);
    assert.match(textOf(dialog), /只删除列表记录，报告和账单保留/);
    assert.doesNotMatch(textOf(dialog), /待核实请求和积分占用会保留，仍需核对/);
    if (close === "Escape") view.key("Escape");
    else if (close === "关闭") await click(view.nodes().find(node => node.tag === "button" && node.props["aria-label"] === "关闭"));
    else if (close === "遮罩") {
      const mask = dialog.parent;
      mask.props.onMousedown({ target: mask, currentTarget: mask });
    } else await click(button(view, "取消", dialog));
    await settle(); await settle();
    assert.equal(dialogs(view).length, 0);
    assert.deepEqual(calls, []);
  }
});

test("批量删除纳入待核实任务，弹窗准确显示跳过的活动任务并保留逐项失败结果", async context => {
  const calls = [];
  context.mock.method(taskApi, "remove", async id => {
    calls.push(id);
    if (id === 22) throw new Error("网络连接失败，请稍后重试");
  });
  const view = await mount(context, [task(21), task(22, "SUCCEEDED"), task(23, "RUNNING"), task(24, "UNKNOWN")]);
  const selectAll = view.nodes().find(node => node.props["aria-label"] === "选择当前页全部任务");
  selectAll.props.onChange(); await settle();
  await click(button(view, "删除（3）"));
  const dialog = dialogs(view)[0];
  assert.match(textOf(dialog), /将删除 3 条任务记录/);
  assert.match(textOf(dialog), /另 1 条任务尚未结束，将保留/);
  assert.match(textOf(dialog), /待核实请求和积分占用会保留，仍需核对/);
  assert.deepEqual(calls, []);
  await click(button(view, "确认删除", dialog));
  await settleClose(view);
  assert.deepEqual(calls, [21, 22, 24]);
  assert.equal(dialogs(view).length, 0);
  assert.match(textOf(view.body), /2 项已处理 · 1 项未完成/);
  assert.doesNotMatch(textOf(view.host), /操作结果/);
  await click(button(view, "查看详情"));
  assert.match(textOf(dialogs(view)[0]), /隔离测试视频 22/);
  assert.match(textOf(dialogs(view)[0]), /网络连接失败，请稍后重试/);
  await click(button(view, "知道了")); await settleClose(view);
  assert.equal(removeButton(view, 23).props.disabled, true);
  assert.equal(removeButton(view, 24).props.disabled, false);
});

test("待核实筛选中的单条任务可删除，取消保留记录，确认后刷新列表且不触发重试", async context => {
  const calls = [];
  const rows = [task(24, "UNKNOWN")];
  context.mock.method(taskApi, "remove", async id => {
    calls.push(id);
    rows.splice(rows.findIndex(row => row.id === id), 1);
  });
  const view = await mount(context, rows, "/tasks?status=UNKNOWN");
  assert.equal(removeButton(view, 24).props.disabled, false);
  assert.equal(removeButton(view, 24).props.title, "删除列表记录");
  assert.equal(button(view, "重试").props.disabled, true);
  await click(removeButton(view, 24));
  assert.match(textOf(dialogs(view)[0]), /只删除列表记录，报告和账单保留/);
  assert.match(textOf(dialogs(view)[0]), /待核实请求和积分占用会保留，仍需核对/);
  await click(button(view, "取消", dialogs(view)[0]));
  await settleClose(view);
  assert.deepEqual(calls, []);
  assert.ok(removeButton(view, 24));
  await click(removeButton(view, 24));
  await click(button(view, "确认删除", dialogs(view)[0]));
  await settleClose(view);
  assert.deepEqual(calls, [24]);
  assert.equal(Boolean(removeButton(view, 24)), false);
  assert.match(textOf(view.host), /没有符合筛选条件的任务/);
  assert.ok(view.toast.items.some(item => item.text === "已删除 1 条任务记录"));
  assert.doesNotMatch(textOf(view.host), /操作结果/);
});

test("弹窗删除期间显示忙态并禁止重复确认及关闭，完成后恢复任务列表", async context => {
  const calls = []; let finish;
  context.mock.method(taskApi, "remove", id => {
    calls.push(id);
    return new Promise(resolve => { finish = resolve; });
  });
  const view = await mount(context, [task(21)]);
  await click(removeButton(view, 21));
  const dialog = dialogs(view)[0];
  await click(button(view, "确认删除", dialog));
  assert.match(textOf(dialog), /正在删除，请稍候/);
  assert.equal(button(view, "删除中…", dialog).props.disabled, true);
  assert.equal(button(view, "取消", dialog).props.disabled, true);
  await click(button(view, "删除中…", dialog));
  view.key("Escape"); await settle();
  assert.equal(dialogs(view).length, 1);
  assert.deepEqual(calls, [21]);
  finish(); await settleClose(view);
  assert.equal(dialogs(view).length, 0);
  assert.ok(view.toast.items.some(item => item.text === "已删除 1 条任务记录"));
});
