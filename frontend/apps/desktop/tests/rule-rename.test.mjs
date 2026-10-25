import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { createPinia, setActivePinia } from "pinia";
import { h, KeepAlive } from "vue";
import { createMemoryHistory, createRouter, RouterView } from "vue-router";
import { componentServer, mountComponent, click, textOf, settle } from "./helpers/component-host.mjs";

const server = await componentServer(resolve(import.meta.dirname, ".."));
after(() => server.close());
const { default: RulesPage } = await server.ssrLoadModule("/src/pages/rules/RulesPage.vue");
const { default: RuleRenameDialog } = await server.ssrLoadModule("/src/pages/rules/RuleRenameDialog.vue");
const { ruleApi, creatorApi, referenceApi } = await server.ssrLoadModule("/src/api/modules.ts");
const { useLibrary } = await server.ssrLoadModule("/src/stores/library.ts");
const version = (id, versionNo) => ({ id, ruleId: 11, versionNo, status: "ADOPTED", sampleCount: 0,
  skillMarkdown: "", author: "AGENT", isDev: false, createdAt: "2026-10-25T00:00:00Z" });
const current = version(112, 2); const historical = version(111, 1);
const rule = { rule: { id: 11, creatorId: 1, seriesName: "默认系列", currentVersionId: 112 }, current,
  versions: [current, historical] };
const renamed = { ...rule, rule: { ...rule.rule, seriesName: "口播创作" } };
const button = (view, label) => view.nodes().find(node => node.tag === "button" && textOf(node).trim() === label);
const dialogs = view => view.nodes().filter(node => node.props.role === "dialog");
const input = view => view.nodes().find(node => node.tag === "input" && node.props.id === "rule-name");
const enter = async (field, value) => { field.props["onUpdate:modelValue"](value); await settle(); };

test("重命名预填原名称，空名校验不请求，取消不修改", async context => {
  const calls = []; let closed = 0;
  context.mock.method(ruleApi, "rename", async (...args) => { calls.push(args); return renamed; });
  const view = await mountComponent(context, RuleRenameDialog, { rule, onClose: () => closed++ });
  assert.equal(input(view).value, "默认系列");
  await enter(input(view), "   ");
  await click(button(view, "保存"));
  assert.match(textOf(dialogs(view)[0]), /请输入 1—64 个字/);
  assert.deepEqual(calls, []);
  await click(button(view, "取消"));
  assert.equal(closed, 1);
});

test("保存失败保留名称并显示原因，重试去除空白后仅提交原规则ID", async context => {
  const calls = []; const saved = [];
  context.mock.method(ruleApi, "rename", async (...args) => {
    calls.push(args); if (calls.length === 1) throw new Error("该博主下已有同名规则，请使用其他名称"); return renamed;
  });
  const view = await mountComponent(context, RuleRenameDialog, { rule, onSaved: value => saved.push(value) });
  await enter(input(view), "  口播创作  "); await click(button(view, "保存"));
  assert.equal(input(view).value, "  口播创作  ");
  assert.match(textOf(dialogs(view)[0]), /已有同名规则/);
  assert.equal(saved.length, 0);
  await click(button(view, "保存"));
  assert.deepEqual(calls, [[11, "口播创作"], [11, "口播创作"]]);
  assert.equal(saved[0].rule.id, 11);
});

test("保存期间阻止重复提交和关闭，Escape和取消不会丢掉在途修改", async context => {
  let finish; const calls = []; let closed = 0;
  context.mock.method(ruleApi, "rename", (...args) => { calls.push(args); return new Promise(resolve => { finish = resolve; }); });
  const view = await mountComponent(context, RuleRenameDialog, { rule, onClose: () => closed++ });
  await enter(input(view), "口播创作"); await click(button(view, "保存"));
  assert.equal(input(view).props.disabled, true);
  await click(button(view, "保存中…")); await click(button(view, "取消"));
  view.key("Escape"); await settle();
  assert.equal(closed, 0); assert.deepEqual(calls, [[11, "口播创作"]]);
  finish(renamed); await settle();
});

test("切换规则后忽略旧重命名响应，旧请求完成不覆盖新弹窗的保存状态", async context => {
  const finishes = []; const saved = [];
  context.mock.method(ruleApi, "rename", () => new Promise(resolve => { finishes.push(resolve); }));
  const view = await mountComponent(context, RuleRenameDialog, { rule, onSaved: value => saved.push(value) });
  await enter(input(view), "旧请求的新名称"); await click(button(view, "保存"));
  view.props.value = { ...view.props.value, rule: null }; await settle();
  const other = { ...rule, rule: { ...rule.rule, id: 22, seriesName: "另一份规则" } };
  view.props.value = { ...view.props.value, rule: other }; await settle();
  assert.equal(input(view).value, "另一份规则");
  await enter(input(view), "另一份的新名称"); await click(button(view, "保存"));
  finishes[0](renamed); await settle();
  assert.equal(input(view).value, "另一份的新名称");
  assert.equal(input(view).props.disabled, true);
  assert.deepEqual(saved, []);
  finishes[1]({ ...other, rule: { ...other.rule, seriesName: "另一份的新名称" } }); await settle();
  assert.deepEqual(saved.map(value => value.rule.id), [22]);
  assert.equal(input(view).props.disabled, false);
});

test("弹窗离开后同一规则重新打开，旧失败不会显示到新输入中", async context => {
  let reject;
  context.mock.method(ruleApi, "rename", () => new Promise((resolve, fail) => { reject = fail; }));
  const view = await mountComponent(context, RuleRenameDialog, { rule });
  await enter(input(view), "旧请求的新名称"); await click(button(view, "保存"));
  view.props.value = { rule: null }; await settle();
  view.props.value = { rule }; await settle();
  reject(new Error("旧请求失败")); await settle();
  assert.equal(input(view).value, "默认系列");
  assert.equal(input(view).props.disabled, false);
  assert.doesNotMatch(textOf(dialogs(view)[0]), /旧请求失败/);
});

test("历史版本正在编辑时重命名更新树与标题，保留版本正文草稿并按稳定ID保存", async context => {
  const calls = []; let rows = [rule];
  context.mock.method(ruleApi, "all", async () => rows);
  context.mock.method(ruleApi, "version", async id => ({ version: id === 111 ? historical : current,
    body: { strategy: id === 111 ? "历史正文" : "当前正文", confidence: "STABLE" }, sampleAnalysisIds: [] }));
  context.mock.method(referenceApi, "list", async () => ({ list: [] }));
  context.mock.method(creatorApi, "analyses", async () => []);
  context.mock.method(ruleApi, "rename", async () => { rows = [renamed]; return renamed; });
  context.mock.method(ruleApi, "edit", async (...args) => { calls.push(args); return current; });
  const pinia = createPinia(); setActivePinia(pinia);
  useLibrary(pinia).creators = [{ id: 1, nickname: "测试博主", avatarUrl: null }];
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: "/rules/:ruleId?", component: RulesPage }] });
  await router.push("/rules/11");
  const view = await mountComponent(context, RulesPage, {}, { plugins: [pinia, router] });
  await settle(); await settle();
  let select = view.nodes().find(node => node.props["aria-label"] === "规则版本");
  select.props["onUpdate:modelValue"](111); await settle(); await settle();
  await click(view.nodes().find(node => node.props["aria-label"] === "编辑选题与策略"));
  const textarea = view.nodes().find(node => node.tag === "textarea");
  await enter(textarea, "尚未保存的历史草稿");
  textarea.props.onInput(); await settle();
  await click(view.nodes().find(node => node.props["aria-label"] === "重命名当前规则"));
  await enter(input(view), "口播创作"); await click(button(view, "保存"));
  await settle(); await settle();
  select = view.nodes().find(node => node.props["aria-label"] === "规则版本");
  assert.equal(select.selectedIndex, 1);
  assert.equal(view.nodes().find(node => node.tag === "textarea").value, "尚未保存的历史草稿");
  assert.ok(view.nodes().find(node => node.tag === "h2" && textOf(node) === "口播创作"));
  assert.ok(view.nodes().find(node => node.props["aria-label"] === "重命名规则 口播创作"));
  assert.match(textOf(view.host), /有未保存的修改/);
  await click(button(view, "保存修改"));
  assert.equal(calls.length, 1); assert.equal(calls[0][0], 11);
  assert.equal(calls[0][1].strategy, "尚未保存的历史草稿");
  assert.deepEqual(calls[0][2], []);
});

test("切换树中博主不会改写原规则缓存，返回会刷新名称且保留未保存正文", async context => {
  let rows = [rule];
  context.mock.method(ruleApi, "all", async () => rows);
  context.mock.method(ruleApi, "version", async () => ({ version: current,
    body: { strategy: "原正文", confidence: "STABLE" }, sampleAnalysisIds: [] }));
  context.mock.method(referenceApi, "list", async () => ({ list: [] }));
  context.mock.method(creatorApi, "analyses", async () => []);
  const pinia = createPinia(); setActivePinia(pinia);
  useLibrary(pinia).creators = [{ id: 1, nickname: "测试博主", avatarUrl: null },
    { id: 2, nickname: "另一个博主", avatarUrl: null }];
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: "/rules/:ruleId?", component: RulesPage }] });
  await router.push("/rules/11");
  const Host = { setup: () => () => h(RouterView, {}, { default: ({ Component, route }) =>
    h(KeepAlive, {}, { default: () => Component ? h(Component, { key: route.path }) : null }) }) };
  const view = await mountComponent(context, Host, {}, { plugins: [pinia, router] });
  await settle(); await settle();
  await click(view.nodes().find(node => node.props["aria-label"] === "编辑选题与策略"));
  const textarea = view.nodes().find(node => node.tag === "textarea");
  await enter(textarea, "切换前的草稿"); textarea.props.onInput(); await settle();
  await click(view.nodes().find(node => node.props.role === "treeitem" && textOf(node).includes("另一个博主")));
  await settle(); await settle();
  assert.equal(router.currentRoute.value.fullPath, "/rules?creator=2");
  assert.match(textOf(view.host), /为另一个博主整理第一份规则/);
  rows = [renamed];
  await router.push("/rules/11"); await settle(); await settle();
  assert.ok(view.nodes().find(node => node.tag === "h2" && textOf(node) === "口播创作"));
  assert.equal(view.nodes().find(node => node.tag === "textarea").value, "切换前的草稿");
  assert.match(textOf(view.host), /有未保存的修改/);
});
