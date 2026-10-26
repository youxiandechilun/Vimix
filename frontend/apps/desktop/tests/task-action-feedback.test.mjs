import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { createPinia } from "pinia";
import { componentServer, mountComponent, click, textOf, settle } from "./helpers/component-host.mjs";

const server = await componentServer(resolve(import.meta.dirname, ".."));
after(() => server.close());
const { default: Feedback } = await server.ssrLoadModule("/src/pages/tasks/components/TaskActionFeedback.vue");
const { useToast } = await server.ssrLoadModule("/src/stores/toast.ts");
const result = (id, success, message = "服务暂不可用，请稍后重试") => ({ id, title: `任务标题 ${id}`, success, message });
const dialogs = view => view.nodes().filter(node => node.props.role === "dialog");
const button = (view, text) => view.nodes().find(node => node.tag === "button" && textOf(node).trim() === text);

async function mount(context, props) {
  const pinia = createPinia();
  const view = await mountComponent(context, Feedback, props, { plugins: [pinia] });
  return { ...view, toast: useToast(pinia) };
}

test("批量取消等全部响应后仅显示成功轻提示，不将已接收请求写成已取消", async context => {
  const view = await mount(context, { results: [result(1, true)], busy: true, operation: "取消" });
  assert.equal(view.toast.items.length, 0);
  assert.equal(textOf(view.body), "");
  view.props.value = { results: [result(1, true), result(2, true)], busy: false, operation: "取消" };
  await settle();
  assert.deepEqual(view.toast.items.map(item => item.text), ["已发送 2 项取消请求"]);
  assert.equal(textOf(view.body), "");
  assert.equal(dialogs(view).length, 0);
  await settle();
  assert.equal(view.toast.items.length, 1);
});

test("部分失败仅显示紧凑通知，详情按任务名展示失败原因且能关闭", async context => {
  const view = await mount(context, { results: [result(812, true), result(913, false)], busy: false, operation: "删除" });
  assert.equal(view.toast.items.length, 0);
  assert.match(textOf(view.body), /部分任务未完成/);
  assert.match(textOf(view.body), /1 项已处理 · 1 项未完成/);
  assert.doesNotMatch(textOf(view.body), /服务暂不可用/);
  assert.equal(dialogs(view).length, 0);
  await click(button(view, "查看详情"));
  const dialog = dialogs(view)[0];
  assert.match(textOf(dialog), /已删除 1 条任务记录，1 项未完成/);
  assert.match(textOf(dialog), /任务标题 913/);
  assert.match(textOf(dialog), /服务暂不可用，请稍后重试/);
  assert.doesNotMatch(textOf(dialog), /#913|任务标题 812/);
  view.key("Escape"); await settle(); await settle();
  assert.equal(dialogs(view).length, 0);
  assert.match(textOf(view.body), /查看详情/);
  await click(view.nodes().find(node => node.props["aria-label"] === "关闭操作结果"));
  assert.equal(textOf(view.body), "");
  await settle();
  assert.equal(textOf(view.body), "");
});

test("新操作或身份切换清理旧明细，全失败保持可读反馈", async context => {
  const view = await mount(context, { results: [result(91, false)], busy: false, operation: "重试" });
  assert.match(textOf(view.body), /重试未完成/);
  await click(button(view, "查看详情"));
  assert.equal(dialogs(view).length, 1);
  view.props.value = { results: [], busy: false, operation: "重试" };
  await settle(); await settle();
  assert.equal(dialogs(view).length, 0);
  assert.equal(textOf(view.body), "");
  view.props.value = { results: [result(92, true)], busy: true, operation: "重试" };
  await settle();
  assert.equal(view.toast.items.length, 0);
  view.props.value = { ...view.props.value, busy: false };
  await settle();
  assert.deepEqual(view.toast.items.map(item => item.text), ["已提交 1 项重试任务"]);
});
