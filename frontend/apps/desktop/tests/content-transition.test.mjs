import assert from "node:assert/strict";
import { after, test } from "node:test";
import { defineComponent, h, onMounted, ref } from "vue";
import { resolve } from "node:path";
import { componentServer, mountComponent, settle } from "./helpers/component-host.mjs";

const server = await componentServer(resolve(import.meta.dirname, ".."), { hoistStatic: false });
after(() => server.close());
const { default: ContentTransition } = await server.ssrLoadModule("/src/components/common/ContentTransition.vue");

async function mount(context, reducedMotion = false) {
  let mounts = 0, animationCalls = 0;
  const Editor = defineComponent({ setup() {
    const text = ref("未提交草稿");
    onMounted(() => mounts++);
    return () => h("input", { "aria-label": "创作草稿", value: text.value, onInput: event => { text.value = event.target.value; } });
  } });
  const Page = defineComponent({ props: ["section", "pending"], setup: props => () =>
    h(ContentTransition, { viewKey: props.section, pending: props.pending, preserve: true }, { default: () => h(Editor) }) });
  const view = await mountComponent(context, Page, { section: "script", pending: false });
  window.matchMedia = () => ({ matches: reducedMotion });
  const surface = view.nodes().find(node => String(node.props.class).includes("content-transition-view"));
  if (reducedMotion) {
    surface.isConnected = true;
    surface.animate = () => { animationCalls++; return { cancel() {} }; };
  }
  return { view, mounts: () => mounts, animationCalls: () => animationCalls };
}

test("页内淡入淡出切换标签和加载状态时保留输入实例、草稿及滚动位置", async context => {
  const { view, mounts } = await mount(context);
  const input = view.nodes().find(node => node.props["aria-label"] === "创作草稿");
  input.value = "等待期间继续编辑";
  input.props.onInput({ target: input });
  input.scrollTop = 73;
  await settle();
  for (const props of [{ section: "cast", pending: false }, { section: "cast", pending: true }, { section: "cast", pending: false }]) {
    view.props.value = props;
    await settle();
    assert.equal(view.nodes().find(node => node.props["aria-label"] === "创作草稿"), input);
    assert.equal(input.value, "等待期间继续编辑");
    assert.equal(input.scrollTop, 73);
    assert.equal(mounts(), 1);
  }
});

test("减少动态效果时直接更新内容，不创建淡入或淡出动画", async context => {
  const { view, animationCalls, mounts } = await mount(context, true);
  view.props.value = { section: "video", pending: false };
  await settle();
  assert.equal(animationCalls(), 0);
  assert.equal(mounts(), 1);
});
