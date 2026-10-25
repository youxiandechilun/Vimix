import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { createMemoryHistory, createRouter } from "vue-router";
import { toRaw } from "vue";
import { componentServer, mountComponent, click, textOf, settle } from "./helpers/component-host.mjs";

const server = await componentServer(resolve(import.meta.dirname, ".."));
after(() => server.close());
const { default: ChatSessionItem } = await server.ssrLoadModule("/src/components/workbench/ChatSessionItem.vue");
const find = (view, text) => view.nodes().find(node => node.tag === "button" && textOf(node).trim() === text);
async function mount(context, extra = {}) {
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: "/workbench/:id", component: { render: () => null } }] });
  await router.push("/workbench/10");
  const events = [];
  const view = await mountComponent(context, ChatSessionItem, { project: { id: 10, title: "原会话" }, active: true,
    onFork: () => events.push("fork"), onArchive: () => events.push("archive"), ...extra }, { plugins: [router] });
  return { view, router, events, trigger: view.nodes().find(node => node.props["aria-haspopup"] === "menu") };
}

test("三点与聊天链接为兄弟控件，菜单在 body 打开，操作只发对应事件", async context => {
  const { view, router, events, trigger } = await mount(context);
  const link = view.nodes().find(node => node.tag === "a");
  assert.equal(trigger.parent, link.parent);
  assert.equal(trigger.props["aria-expanded"], false);
  trigger.focus();
  await click(trigger);
  const menu = view.nodes().find(node => node.props.role === "menu");
  assert.equal(menu.parent, view.body);
  assert.equal(toRaw(document.activeElement), find(view, "分叉对话"));
  await click(find(view, "分叉对话"));
  assert.deepEqual(events, ["fork"]);
  assert.equal(router.currentRoute.value.fullPath, "/workbench/10");
  assert.equal(toRaw(document.activeElement), trigger);
  await click(trigger);
  await click(find(view, "归档"));
  assert.deepEqual(events, ["fork", "archive"]);
  assert.equal(view.nodes().some(node => node.props.role === "menu"), false);
});

test("菜单支持方向键与 Escape，点击外部和路由切换关闭", async context => {
  const { view, trigger, router } = await mount(context);
  await click(trigger);
  const menu = view.nodes().find(node => node.props.role === "menu");
  menu.props.onKeydown({ key: "ArrowDown", preventDefault() {} });
  assert.equal(toRaw(document.activeElement), find(view, "归档"));
  menu.props.onKeydown({ key: "Home", preventDefault() {} });
  assert.equal(toRaw(document.activeElement), find(view, "分叉对话"));
  view.key("Escape"); await settle();
  assert.equal(trigger.props["aria-expanded"], false);
  assert.equal(toRaw(document.activeElement), trigger);
  await click(trigger);
  view.documentEvent("mousedown", { target: view.host }); await settle();
  assert.equal(trigger.props["aria-expanded"], false);
  await click(trigger);
  await router.push("/workbench/11"); await settle();
  assert.equal(trigger.props["aria-expanded"], false);
});

test("菜单在窗口底部向上展开，随滚动重定位，忙态禁用操作", async context => {
  const { view, trigger, events } = await mount(context);
  trigger.bounds = { left: 100, right: 130, top: 680, bottom: 710, width: 30, height: 30 };
  await click(trigger);
  let menu = view.nodes().find(node => node.props.role === "menu");
  assert.equal(menu.props.style.top, "588px");
  trigger.bounds = { ...trigger.bounds, top: 100, bottom: 130 };
  view.windowEvent("scroll"); await settle();
  menu = view.nodes().find(node => node.props.role === "menu");
  assert.equal(menu.props.style.top, "136px");
  view.props.value = { ...view.props.value, busy: true }; await settle();
  assert.equal(trigger.props.disabled, true);
  assert.equal(await click(trigger), false);
  assert.equal(view.nodes().some(node => node.props.role === "menu"), false);
  assert.deepEqual(events, []);
});
