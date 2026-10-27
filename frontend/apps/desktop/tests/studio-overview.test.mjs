import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { componentServer, mountComponent, click, textOf, settle } from "./helpers/component-host.mjs";

const server = await componentServer(resolve(import.meta.dirname, ".."), { hoistStatic: false });
after(() => server.close());
const StudioOverview = (await server.ssrLoadModule("/src/components/studio/StudioOverview.vue")).default;
const button = (view, label) => view.nodes().find(node => node.tag === "button" && textOf(node).trim() === label);
const labelled = (view, label) => view.nodes().find(node => node.props["aria-label"] === label);
const classed = (node, name) => String(node.props.class ?? "").split(" ").includes(name);
const rows = view => view.nodes().filter(node => classed(node, "project-row"));
const project = (id, title, updatedAt, mode = "SAME_STYLE") => ({ id, title, updatedAt, createdAt: updatedAt, mode, creatorId: null, replaceMode: "NONE", status: "ACTIVE", referenceVideoId: null, ruleVersionId: null, draftText: null, textModelId: null, reasoningEffort: null });
const projects = () => [project(1, "雨夜剧本", "2026-10-26T13:00:00Z"), project(2, "城市影像", "2026-10-27T10:00:00Z", "REFERENCE"), project(3, "我的原聊天", "2026-10-25T12:00:00Z")];

test("总览只展示真实项目，按更新时间排序且搜索不修改项目数据", async context => {
  const values = projects(), original = structuredClone(values);
  const view = await mountComponent(context, StudioOverview, { projects: values, nickname: "小林" });
  assert.match(textOf(view.host), /欢迎回来，小林/);
  assert.deepEqual(rows(view).map(textOf).map(text => text.includes("城市影像") ? 2 : text.includes("雨夜剧本") ? 1 : 3), [2, 1, 3]);
  assert.equal(view.nodes().filter(node => classed(node, "project-types")).every(node => textOf(node) === "通用项目"), true);
  labelled(view, "搜索创作项目").props["onUpdate:modelValue"]("雨夜"); await settle();
  assert.equal(rows(view).length, 1); assert.match(textOf(rows(view)[0]), /雨夜剧本/);
  labelled(view, "搜索创作项目").props["onUpdate:modelValue"]("不存在的项目"); await settle();
  assert.equal(rows(view).length, 0); assert.match(textOf(view.host), /没有找到匹配的项目/);
  await click(button(view, "清除筛选")); assert.equal(rows(view).length, 3);
  assert.deepEqual(values, original);
});

test("工坊筛选仅使用明确提供的实际归属，不把SAME_STYLE或REFERENCE当作工坊类型", async context => {
  const view = await mountComponent(context, StudioOverview, { projects: projects(), projectSections: { 1: ["creative"], 2: ["media"] } });
  const filters = () => view.nodes().filter(node => node.tag === "button" && node.props["aria-pressed"] !== undefined);
  await click(filters().find(node => textOf(node).startsWith("创作工坊")));
  assert.equal(rows(view).length, 1); assert.match(textOf(rows(view)[0]), /雨夜剧本/);
  await click(filters().find(node => textOf(node).startsWith("影像工坊")));
  assert.equal(rows(view).length, 1); assert.match(textOf(rows(view)[0]), /城市影像/);
  await click(filters().find(node => textOf(node).startsWith("通用项目")));
  assert.equal(rows(view).length, 1); assert.match(textOf(rows(view)[0]), /我的原聊天/);
  view.props.value = { ...view.props.value, projectSections: { 1: ["creative", "media"], 2: ["media"] } }; await settle();
  await click(filters().find(node => textOf(node).startsWith("影像工坊")));
  assert.equal(rows(view).length, 2);
});

test("工坊卡片、创建入口与项目打开均发出准确目标工坊事件", async context => {
  const calls = [];
  const view = await mountComponent(context, StudioOverview, { projects: projects(), projectSections: { 2: ["media"] },
    onCreate: section => calls.push(["create", section]), onNavigate: section => calls.push(["navigate", section]), onOpen: (id, section) => calls.push(["open", id, section]) });
  await click(button(view, "新建创作项目")); await click(button(view, "新建影像项目"));
  const enter = view.nodes().filter(node => node.tag === "button" && textOf(node).startsWith("进入工坊"));
  await click(enter[0]); await click(enter[1]);
  await click(labelled(view, "打开项目 城市影像"));
  await click(labelled(view, "在创作工坊打开 城市影像"));
  await click(labelled(view, "在影像工坊打开 我的原聊天"));
  assert.deepEqual(calls, [["create", "creative"], ["create", "media"], ["navigate", "creative"], ["navigate", "media"], ["open", 2, "media"], ["open", 2, "creative"], ["open", 3, "media"]]);
});

test("从待保存结果进入时置顶并标明来源项目，保留两个工坊入口", async context => {
  const calls = [];
  const view = await mountComponent(context, StudioOverview, { projects: projects(), focusProjectId: 3,
    onOpen: (id, section) => calls.push([id, section]) });
  assert.match(textOf(rows(view)[0]), /我的原聊天/);
  assert.match(textOf(rows(view)[0]), /来源项目/);
  await click(labelled(view, "在创作工坊打开 我的原聊天"));
  await click(labelled(view, "在影像工坊打开 我的原聊天"));
  assert.deepEqual(calls, [[3, "creative"], [3, "media"]]);
  view.props.value = { ...view.props.value, focusProjectId: 77 }; await settle();
  assert.match(textOf(view.host), /来源项目 #77 不在当前项目列表/);
});

test("空项目总览不制造示例项目，加载状态与创建入口真实可用", async context => {
  const calls = [];
  const view = await mountComponent(context, StudioOverview, { projects: [], loading: true, onCreate: section => calls.push(section) });
  assert.equal(rows(view).length, 0); assert.match(textOf(view.host), /正在读取项目/);
  assert.equal(button(view, "创建第一个项目"), undefined);
  view.props.value = { ...view.props.value, loading: false }; await settle();
  assert.match(textOf(view.host), /你的下一部作品，从这里开始/);
  await click(button(view, "创建第一个项目")); assert.deepEqual(calls, ["creative"]);
});
