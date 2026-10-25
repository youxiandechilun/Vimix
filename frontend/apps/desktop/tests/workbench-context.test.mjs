import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { effectScope, ref } from "vue";
import { componentServer, mountComponent, click, textOf, settle } from "./helpers/component-host.mjs";

const server = await componentServer(resolve(import.meta.dirname, ".."));
after(() => server.close());
const { useWorkbenchContext } = await server.ssrLoadModule("/src/composables/use-workbench-context.ts");
const { referenceApi, creatorApi, ruleApi, assetApi } = await server.ssrLoadModule("/src/api/modules.ts");
const { default: SelectedSourceChips } = await server.ssrLoadModule("/src/components/workbench/SelectedSourceChips.vue");
const { default: ChatComposer } = await server.ssrLoadModule("/src/components/workbench/ChatComposer.vue");
const row = (itemType, itemId, projectId = 11) => ({ itemType, itemId, projectId });
const deferred = () => { let resolve; let reject; const promise = new Promise((yes, no) => { resolve = yes; reject = no; }); return { promise, resolve, reject }; };
function setup(context, changes = {}) {
  context.mock.method(globalThis, "fetch", async () => { throw new Error("Unexpected external request"); });
  const options = { selections: ref([]), ruleVersionId: ref(null), creatorId: ref(5), ownerId: ref(7), projectId: ref(11), ...changes };
  const scope = effectScope();
  const state = scope.run(() => useWorkbenchContext(options));
  context.after(() => scope.stop());
  return { ...options, ...state, scope };
}
const model = { id: 1, displayName: "测试文字模型", priceReady: true, reasoningEfforts: [], acceptsImages: false };
const composerProps = changes => ({ modelValue: "保留输入内容", placeholder: "输入消息", sending: false, assets: [], models: [model],
  modelId: 1, effort: null, estimate: null, maxTextPoints: 20, sources: [], selectionBusy: false, ...changes });
const source = (itemType, itemId, kind, name, changes = {}) => ({ itemType, itemId, kind, name, loading: false, unavailable: false, ...changes });
const namedButton = (view, label) => view.nodes().find(node => node.tag === "button" && node.props["aria-label"] === label);
function mockResizeObserver(context) {
  const previous = Object.getOwnPropertyDescriptor(globalThis, "ResizeObserver");
  const observers = [];
  class ResizeObserver {
    constructor(callback) { this.callback = callback; this.disconnected = false; observers.push(this); }
    observe(element) { this.element = element; element.offsetHeight ??= 0; }
    disconnect() { this.disconnected = true; }
    resize(height) { this.element.offsetHeight = height; this.callback([{ target: this.element }], this); }
  }
  Object.defineProperty(globalThis, "ResizeObserver", { configurable: true, writable: true, value: ResizeObserver });
  context.after(() => {
    if (previous) Object.defineProperty(globalThis, "ResizeObserver", previous);
    else delete globalThis.ResizeObserver;
  });
  return observers;
}

test("已选参考、精确版本文案、规则与资料显示各自类型和名称，素材与重复规则不重复显示", async context => {
  context.mock.method(referenceApi, "get", async id => ({ title: id === 31 ? "参考视频甲" : "文案来源视频" }));
  context.mock.method(referenceApi, "analysis", async id => { assert.equal(id, 41); return { row: { referenceVideoId: 32, versionNo: 3 } }; });
  context.mock.method(creatorApi, "rules", async id => { assert.equal(id, 5); return [{ rule: { seriesName: "情景系列" }, current: { id: 51, versionNo: 2 }, versions: [{ id: 51, versionNo: 2 }] }]; });
  context.mock.method(assetApi, "profile", async () => ({ profile: { name: "我的商品资料" } }));
  const state = setup(context, { selections: ref([row("REFERENCE", 31), row("ANALYSIS", 41), row("RULE", 51), row("PROFILE", 61), row("ASSET", 71)]), ruleVersionId: ref(51) });
  await settle(); await settle();
  assert.deepEqual(state.sources.value.map(value => [value.itemType, value.itemId, value.kind, value.name]), [
    ["REFERENCE", 31, "参考视频", "参考视频甲"], ["ANALYSIS", 41, "视频文案", "文案来源视频 · v3"],
    ["RULE", 51, "创作规则", "情景系列 · v2"], ["PROFILE", 61, "人物／商品", "我的商品资料"],
  ]);
  assert.ok(state.sources.value.every(value => !value.loading && !value.unavailable));
});

test("旧项目仅在项目列保存的规则能显示，取消同步两处状态后不再成为输入资料", async context => {
  context.mock.method(ruleApi, "all", async () => [{ rule: { seriesName: "旧版系列" }, current: null, versions: [{ id: 51, versionNo: 1 }] }]);
  const state = setup(context, { creatorId: ref(null), ruleVersionId: ref(51) });
  await settle();
  assert.equal(state.sources.value.length, 1); assert.equal(state.sources.value[0].name, "旧版系列 · v1");
  state.ruleVersionId.value = null; state.selections.value = [];
  assert.deepEqual(state.sources.value, []);
});

test("移除尚在读取名称的资料后，旧成功响应不能重新加入；再次加入只接受新请求", async context => {
  const old = deferred(); const fresh = deferred(); let calls = 0;
  context.mock.method(referenceApi, "get", () => (++calls === 1 ? old.promise : fresh.promise));
  const state = setup(context, { selections: ref([row("REFERENCE", 31)]) });
  assert.equal(state.sources.value[0].loading, true);
  state.selections.value = [];
  assert.deepEqual(state.sources.value, []);
  state.selections.value = [row("REFERENCE", 31)];
  fresh.resolve({ title: "重新加入的最新名称" }); await settle();
  old.resolve({ title: "已经移除的旧名称" }); await settle();
  assert.equal(state.sources.value.length, 1); assert.equal(state.sources.value[0].name, "重新加入的最新名称");
});

test("切换项目时清除旧名称，前项目晚到响应不能覆盖同ID的新项目资料", async context => {
  const old = deferred(); let calls = 0;
  context.mock.method(referenceApi, "get", async () => ++calls === 1 ? old.promise : { title: "项目二名称" });
  const state = setup(context, { selections: ref([row("REFERENCE", 31)]) });
  state.projectId.value = 12; state.selections.value = [row("REFERENCE", 31, 12)];
  await settle(); await settle();
  old.resolve({ title: "项目一旧名称" }); await settle();
  assert.equal(state.sources.value[0].name, "项目二名称");
  assert.doesNotMatch(JSON.stringify(state.sources.value), /项目一/);
});

test("退出账号会清名称并停止读取，旧账号晚到的名称不能进入新账号", async context => {
  const old = deferred(); let calls = 0;
  context.mock.method(referenceApi, "get", async () => ++calls === 1 ? old.promise : { title: "新账号资料" });
  const state = setup(context, { selections: ref([row("REFERENCE", 31)]) });
  state.ownerId.value = null;
  assert.equal(calls, 1); assert.deepEqual(state.sources.value, []);
  state.ownerId.value = 8; await settle();
  old.resolve({ title: "旧账号私有名称" }); await settle();
  assert.equal(state.sources.value[0].name, "新账号资料");
  assert.doesNotMatch(JSON.stringify(state.sources.value), /旧账号/);
});

test("名称读取失败显示不可读取状态但保留移除入口，不把发布描述当作分析文案名称", async context => {
  context.mock.method(referenceApi, "analysis", async () => { throw new Error("读取失败"); });
  context.mock.method(referenceApi, "get", async () => ({ title: "发布标题 #话题", description: "发布描述 #话题" }));
  const state = setup(context, { selections: ref([row("ANALYSIS", 41)]) });
  await settle();
  assert.equal(state.sources.value[0].name, "资料暂不可读取");
  assert.equal(state.sources.value[0].loading, false); assert.equal(state.sources.value[0].unavailable, true);
  assert.equal(referenceApi.get.mock.calls.length, 0);
  const removed = [];
  const view = await mountComponent(context, SelectedSourceChips, { sources: state.sources.value, busy: false, onRemove: value => removed.push(value) });
  assert.match(textOf(view.host), /视频文案 · 资料暂不可读取/);
  await click(namedButton(view, "移除视频文案 资料暂不可读取"));
  assert.equal(removed.length, 1); assert.equal(removed[0].itemId, 41);
});

test("卸载资料作用域后返回的名称不能重新写入缓存", async context => {
  const late = deferred();
  context.mock.method(referenceApi, "get", () => late.promise);
  const state = setup(context, { selections: ref([row("REFERENCE", 31)]) });
  state.scope.stop(); late.resolve({ title: "卸载后的旧名称" }); await settle();
  assert.doesNotMatch(JSON.stringify(state.sources.value), /卸载后的旧名称/);
});

test("真实输入组件在输入区显示类型名称，移除只发准确资料事件且保留用户输入", async context => {
  mockResizeObserver(context);
  context.mock.method(globalThis, "fetch", async () => { throw new Error("Unexpected external request"); });
  const removed = []; const sends = [];
  const sources = [source("RULE", 51, "创作规则", "情景系列 · v2"), source("ANALYSIS", 41, "视频文案", "视频甲 · v3")];
  const view = await mountComponent(context, ChatComposer, composerProps({ sources, onRemoveSource: value => removed.push(value), onSend: () => sends.push(true) }));
  assert.match(textOf(view.host), /创作规则 · 情景系列 · v2/); assert.match(textOf(view.host), /视频文案 · 视频甲 · v3/);
  await click(namedButton(view, "移除视频文案 视频甲 · v3"));
  assert.equal(removed.length, 1); assert.deepEqual(removed[0], sources[1]);
  assert.match(textOf(view.host), /视频文案 · 视频甲 · v3/);
  assert.equal(view.nodes().find(node => node.tag === "textarea").props.value, "保留输入内容");
  view.props.value = { ...view.props.value, sources: [sources[0]] }; await settle();
  assert.doesNotMatch(textOf(view.host), /视频甲/);
  await click(namedButton(view, "发送")); assert.equal(sends.length, 1);
});

test("资料操作忙碌和发送中都禁用移除，忙碌时按钮与Enter均不触发发送", async context => {
  mockResizeObserver(context);
  context.mock.method(globalThis, "fetch", async () => { throw new Error("Unexpected external request"); });
  const events = [];
  const selected = source("RULE", 51, "创作规则", "系列甲");
  const asset = { id: 71, assetType: "TEXT", name: "产品事实", url: null };
  const view = await mountComponent(context, ChatComposer, composerProps({ sources: [selected], assets: [asset], selectionBusy: true,
    onRemoveSource: () => events.push("source"), onRemoveAsset: () => events.push("asset"), onSend: () => events.push("send") }));
  assert.equal(await click(namedButton(view, "移除创作规则 系列甲")), false);
  assert.equal(await click(namedButton(view, "移除 产品事实")), false);
  assert.equal(await click(namedButton(view, "发送")), false);
  const textarea = view.nodes().find(node => node.tag === "textarea");
  textarea.props.onKeydown({ key: "Enter", shiftKey: false, isComposing: false, preventDefault() {} }); await settle();
  assert.deepEqual(events, []);
  view.props.value = { ...view.props.value, selectionBusy: false, sending: true }; await settle();
  assert.equal(await click(namedButton(view, "移除创作规则 系列甲")), false);
  view.props.value = { ...view.props.value, sending: false }; await settle();
  await click(namedButton(view, "移除创作规则 系列甲")); assert.deepEqual(events, ["source"]);
});

test("资料未从父组件成功移除前不自行消失，空输入不会因有资料而允许发送", async context => {
  mockResizeObserver(context);
  const events = [];
  const selected = source("ANALYSIS", 41, "视频文案", "视频甲 · v1");
  const view = await mountComponent(context, ChatComposer, composerProps({ modelValue: "", sources: [selected], onRemoveSource: value => events.push(value) }));
  await click(namedButton(view, "移除视频文案 视频甲 · v1"));
  // 父级保存失败时保留原props，正式组件不可先显示成功或丢失选择。
  assert.equal(events.length, 1); assert.match(textOf(view.host), /视频文案 · 视频甲 · v1/);
  assert.equal(namedButton(view, "发送").props.disabled, true);
});

test("资料区域高度变化会通知父级，移除后归零且忽略已断开观察器的迟到回调", async context => {
  const observers = mockResizeObserver(context);
  const heights = [];
  const selected = source("RULE", 51, "创作规则", "系列甲");
  const view = await mountComponent(context, ChatComposer, composerProps({ sources: [selected], onContextHeight: height => heights.push(height) }));
  assert.equal(observers.length, 1);
  observers[0].resize(64); await settle();
  assert.equal(heights.at(-1), 64);
  observers[0].resize(128); await settle();
  assert.equal(heights.at(-1), 128);
  view.props.value = { ...view.props.value, sources: [] }; await settle();
  assert.equal(heights.at(-1), 0);
  assert.equal(observers[0].disconnected, true);
  const eventCount = heights.length;
  observers[0].resize(192); await settle();
  assert.equal(heights.length, eventCount);
  assert.equal(view.nodes().find(node => node.tag === "textarea").props.value, "保留输入内容");
});
