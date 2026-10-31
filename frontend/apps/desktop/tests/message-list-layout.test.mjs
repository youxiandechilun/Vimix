import assert from "node:assert/strict";
import { after, test } from "node:test";
import { readFile } from "node:fs/promises";
import { resolve } from "node:path";
import { parse, compileStyle } from "vue/compiler-sfc";
import { click, componentServer, mountComponent, textOf } from "./helpers/component-host.mjs";

const root = resolve(import.meta.dirname, "..");
const source = await readFile(resolve(root, "src/components/workbench/MessageList.vue"), "utf8");
const theme = await readFile(resolve(root, "src/styles/theme.css"), "utf8");
const { descriptor } = parse(source);
const style = compileStyle({ source: descriptor.styles[0].content, filename: "MessageList.vue", id: "data-v-message-layout", scoped: true });
const vite = await componentServer(root, { hoistStatic: false });
after(() => vite.close());
const { default: MessageList } = await vite.ssrLoadModule("/src/components/workbench/MessageList.vue");

function declarations(rule) {
  return Object.fromEntries(rule.nodes.filter(node => node.type === "decl").map(node => [node.prop, node.value]));
}
const unscoped = selector => selector.replace(/\[data-v-[^\]]+\]/g, "").trim();

test("编译后的Agent行明确顶端对齐覆盖全局居中，基础规则同时覆盖桌面和640px窄屏", () => {
  // Verify the actual scoped CSS contract, not pixel positions in the lightweight Vue renderer.
  assert.deepEqual(style.errors, []);
  assert.match(theme, /\.row\s*\{[^}]*align-items:\s*center/);
  const rules = [];
  style.rawResult.root.walkRules(rule => rules.push(rule));
  const agent = rules.find(rule => unscoped(rule.selector) === ".row.agent");
  assert.ok(agent, "Agent行必须显式覆盖通用row的交叉轴居中");
  assert.match(agent.selector, /\[data-v-message-layout\]/, "规则须保留Vue作用域，不改变其它页面row");
  assert.equal(declarations(agent)["align-items"], "flex-start");
  assert.equal(agent.parent.type, "root", "基础顶对齐规则不局限于桌面或窄屏分支");
  const relevant = rules.filter(rule => [".row", ".row.agent", ".agent-avatar"].includes(unscoped(rule.selector)));
  for (const rule of relevant) {
    const css = declarations(rule);
    assert.notEqual(css["align-items"], "center", "局部消息行不能重新继承头像居中");
    assert.notEqual(css["align-self"], "center", "头像不能单独覆盖为居中");
    assert.equal(css.transform, undefined, "不靠垂直位移补偿头像位置");
  }
  const compactAvatar = relevant.find(rule => unscoped(rule.selector) === ".agent-avatar"
    && rule.parent.type === "atrule" && rule.parent.name === "container" && /max-width:\s*640px/.test(rule.parent.params));
  assert.ok(compactAvatar);
  assert.equal(declarations(compactAvatar).width, "32px"); assert.equal(declarations(compactAvatar).height, "32px");
  assert.equal(declarations(compactAvatar)["align-self"], undefined, "窄屏尺寸变化不覆盖基础顶对齐");
});

test("过程展开和收起保留同一消息行与前置头像节点，ContentTransition不重建整条消息", async context => {
  const previous = Object.getOwnPropertyDescriptor(globalThis, "ResizeObserver");
  Object.defineProperty(globalThis, "ResizeObserver", { configurable: true, value: class {
    constructor() { globalThis.HTMLElement.prototype.scrollTo = function () {}; }
    observe() {} disconnect() {}
  } });
  context.after(() => { if (previous) Object.defineProperty(globalThis, "ResizeObserver", previous); else delete globalThis.ResizeObserver; });
  const shot = { shotNo: 1, durationSec: 6, visual: "雨中的咖啡店", action: "拆信", copy: "好久不见", subtitle: "三年后", audioNote: "雨声", state: "SAVED" };
  const view = await mountComponent(context, MessageList, { userName: "布局测试", userAvatar: null, latestPlanId: null, focusMessageId: null,
    messages: [{ id: 20, role: "AGENT", kind: "TEXT", content: "方案已保存", status: "DONE", createdAt: "2026-10-29T00:00:00Z",
      plan: null, task: null, chatTask: null, process: { activities: [{ id: "save", label: "保存方案", status: "DONE", elapsedMs: 1200 }],
        draft: { title: "旧信", targetDurationSec: 6, durationSec: 6, savedShots: 1, complete: true, shots: [shot] } } }] });
  const row = view.nodes().find(node => node.props["data-mid"] === 20);
  const avatar = row.children.find(node => node.props.class === "agent-avatar");
  const panel = view.nodes().find(node => node.props["data-chat-process"] !== undefined);
  assert.ok(avatar); assert.equal(avatar.parent, row);
  assert.equal(row.children.indexOf(avatar), 0, "头像是消息行的首个实际元素");
  const trigger = () => view.nodes().find(node => node.tag === "button" && node.props["aria-controls"] && textOf(node).includes("方案生成过程"));
  assert.equal(trigger().props["aria-expanded"], false);
  for (const expanded of [true, false, true]) {
    await click(trigger());
    assert.equal(trigger().props["aria-expanded"], expanded);
    assert.equal(view.nodes().find(node => node.props["data-mid"] === 20), row);
    assert.equal(row.children.find(node => node.props.class === "agent-avatar"), avatar);
    assert.equal(view.nodes().find(node => node.props["data-chat-process"] !== undefined), panel);
  }
  // DOM identity/order + compiled CSS are covered; this renderer does not calculate screen coordinates.
});
