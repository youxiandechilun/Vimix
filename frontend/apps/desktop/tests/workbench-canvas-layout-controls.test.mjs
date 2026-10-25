import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { createPinia } from "pinia";
import { toRaw } from "vue";
import { componentServer, mountComponent, click, textOf, settle } from "./helpers/component-host.mjs";

const server = await componentServer(resolve(import.meta.dirname, ".."));
after(() => server.close());
const { useUi } = await server.ssrLoadModule("/src/stores/ui.ts");
const { default: ChatHeader } = await server.ssrLoadModule("/src/components/workbench/ChatHeader.vue");
const button = (view, label) => view.nodes().find(node => node.tag === "button" && textOf(node).trim() === label);
const labeled = (view, label) => view.nodes().find(node => node.tag === "button" && node.props["aria-label"] === label);
const menu = view => view.nodes().find(node => node.props.role === "menu");

function storageFor(context, storage) {
  const previous = Object.getOwnPropertyDescriptor(globalThis, "localStorage");
  Object.defineProperty(globalThis, "localStorage", { configurable: true, value: storage });
  context.after(() => {
    if (previous) Object.defineProperty(globalThis, "localStorage", previous);
    else delete globalThis.localStorage;
  });
}

async function mountHeader(context, extra = {}) {
  const events = [];
  const view = await mountComponent(context, ChatHeader, {
    crumbs: ["创作工作台"], plan: null, mode: "SAME_STYLE", panelOpen: true, hasProject: true,
    onOpenCanvas: () => events.push("toggle"), onCanvasPlacement: value => events.push(["placement", value]),
    onRepeat: () => events.push("repeat"), ...extra,
  });
  return { view, events, trigger: labeled(view, "元素画布布局") };
}

async function key(node, value) {
  const event = { key: value, target: node, currentTarget: node, preventDefault() {}, stopPropagation() {} };
  for (const handler of Array.isArray(node.props.onKeydown) ? node.props.onKeydown : [node.props.onKeydown]) handler?.(event);
  await settle();
}

test("画布布局验证已保存偏好，缺失与非法值使用右侧布局", context => {
  let saved = null;
  storageFor(context, { getItem: key => key === "vimix.canvasPlacement" ? saved : null });
  for (const [value, expected] of [[null, "right"], ["center", "center"], ["right", "right"], ["left", "right"], ["", "right"], ['{"side":"center"}', "right"]]) {
    saved = value;
    const ui = useUi(createPinia());
    assert.equal(ui.canvasPlacement, expected);
    assert.equal(ui.canvasOpen, false);
    assert.equal(ui.sidePanelOpen, true);
  }
});

test("切换布局持久保存，画布开关只留在当前应用状态且不改变辅助栏偏好", context => {
  const saved = new Map([["vimix.sidePanel", "0"]]);
  storageFor(context, { getItem: key => saved.get(key) ?? null, setItem: (key, value) => saved.set(key, value) });
  const ui = useUi(createPinia());
  ui.setCanvasPlacement("center");
  ui.setCanvasOpen(true);
  assert.equal(ui.canvasPlacement, "center");
  assert.equal(ui.canvasOpen, true);
  assert.equal(ui.sidePanelOpen, false);
  assert.deepEqual([...saved], [["vimix.sidePanel", "0"], ["vimix.canvasPlacement", "center"]]);
  const reopened = useUi(createPinia());
  assert.equal(reopened.canvasPlacement, "center");
  assert.equal(reopened.canvasOpen, false);
  reopened.setCanvasPlacement("right");
  reopened.setCanvasOpen(false);
  assert.equal(saved.get("vimix.canvasPlacement"), "right");
  assert.equal(ui.canvasOpen, true);
});

test("浏览器存储不可用时仍能打开画布与切换当前布局", context => {
  storageFor(context, {
    getItem: () => { throw new Error("storage unavailable"); },
    setItem: () => { throw new Error("storage unavailable"); },
  });
  const ui = useUi(createPinia());
  assert.equal(ui.canvasPlacement, "right");
  ui.setCanvasPlacement("center");
  ui.setCanvasOpen(true);
  assert.equal(ui.canvasPlacement, "center");
  assert.equal(ui.canvasOpen, true);
  ui.setCanvasOpen(false);
  assert.equal(ui.canvasOpen, false);
});

test("画布按钮反映受控开关，布局单选菜单只发送所选布局并恢复焦点", async context => {
  const { view, events, trigger } = await mountHeader(context);
  const canvas = button(view, "元素画布");
  assert.equal(canvas.props["aria-pressed"], false);
  await click(canvas);
  assert.deepEqual(events, ["toggle"]);
  view.props.value = { ...view.props.value, canvasOpen: true }; await settle();
  assert.equal(canvas.props["aria-pressed"], true);
  await click(trigger);
  assert.equal(trigger.props["aria-haspopup"], "menu");
  assert.equal(trigger.props["aria-expanded"], true);
  const right = button(view, "聊天居中，画布在右");
  const center = button(view, "画布居中，聊天在右");
  assert.equal(right.props.role, "menuitemradio");
  assert.equal(right.props["aria-checked"], true);
  assert.equal(center.props["aria-checked"], false);
  assert.equal(toRaw(document.activeElement), right);
  await click(center);
  assert.deepEqual(events, ["toggle", ["placement", "center"]]);
  assert.equal(menu(view), undefined);
  assert.equal(toRaw(document.activeElement), trigger);
  view.props.value = { ...view.props.value, canvasPlacement: "center" }; await settle();
  await click(trigger);
  assert.equal(button(view, "画布居中，聊天在右").props["aria-checked"], true);
  assert.equal(toRaw(document.activeElement), button(view, "画布居中，聊天在右"));
});

test("布局菜单支持方向键与首尾键，Escape、Tab 和外部点击可关闭", async context => {
  const { view, trigger, events } = await mountHeader(context);
  await key(trigger, "ArrowDown");
  await key(menu(view), "ArrowDown");
  assert.equal(toRaw(document.activeElement), button(view, "画布居中，聊天在右"));
  await key(menu(view), "ArrowDown");
  assert.equal(toRaw(document.activeElement), button(view, "聊天居中，画布在右"));
  await key(menu(view), "End");
  assert.equal(toRaw(document.activeElement), button(view, "画布居中，聊天在右"));
  await key(menu(view), "Home");
  assert.equal(toRaw(document.activeElement), button(view, "聊天居中，画布在右"));
  view.key("Escape"); await settle();
  assert.equal(menu(view), undefined);
  assert.equal(toRaw(document.activeElement), trigger);
  await key(trigger, "ArrowUp");
  assert.equal(toRaw(document.activeElement), button(view, "画布居中，聊天在右"));
  await key(menu(view), "Tab");
  assert.equal(menu(view), undefined);
  assert.equal(toRaw(document.activeElement), trigger);
  await click(trigger);
  view.documentEvent("mousedown", { target: view.host }); await settle();
  assert.equal(menu(view), undefined);
  assert.deepEqual(events, []);
});

test("布局与更多操作菜单互斥，切换后仍可操作会话菜单", async context => {
  const { view, trigger, events } = await mountHeader(context);
  const more = labeled(view, "更多操作");
  await click(trigger);
  await click(more);
  assert.equal(trigger.props["aria-expanded"], false);
  assert.equal(more.props["aria-expanded"], true);
  assert.equal(view.nodes().filter(node => node.props.role === "menu").length, 1);
  await click(trigger);
  assert.equal(more.props["aria-expanded"], false);
  assert.equal(menu(view).props["aria-label"], "元素画布布局");
  await click(more);
  await click(button(view, "生成流程"));
  assert.deepEqual(events, ["repeat"]);
  assert.equal(menu(view), undefined);
  assert.equal(toRaw(document.activeElement), more);
});

test("打开画布、忙于请求或删除时禁用画布控件，并关闭已展开布局菜单", async context => {
  const { view, trigger, events } = await mountHeader(context);
  for (const flag of ["canvasBusy", "busy", "deleting"]) {
    await click(trigger);
    assert.ok(menu(view));
    view.props.value = { ...view.props.value, [flag]: true }; await settle();
    assert.equal(menu(view), undefined);
    const canvas = view.nodes().find(node => node.tag === "button" && node.props.class === "canvas");
    assert.equal(canvas.props.disabled, true);
    assert.equal(trigger.props.disabled, true);
    assert.equal(await click(canvas), false);
    assert.equal(await click(trigger), false);
    view.props.value = { ...view.props.value, [flag]: false }; await settle();
  }
  assert.deepEqual(events, []);
});
