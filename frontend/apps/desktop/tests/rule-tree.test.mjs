import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { componentServer, mountComponent, click, textOf, settle } from "./helpers/component-host.mjs";

const server = await componentServer(resolve(import.meta.dirname, ".."));
after(() => server.close());
const { default: RuleTree } = await server.ssrLoadModule("/src/pages/rules/RuleTree.vue");
const rule = (id, creatorId, seriesName) => ({ rule: { id, creatorId, seriesName, currentVersionId: id * 10 },
  current: { id: id * 10, versionNo: 2 }, versions: [{ id: id * 10, versionNo: 2 }] });
const creators = [{ id: 1, nickname: "博主甲", avatarUrl: null }, { id: 2, nickname: "博主乙", avatarUrl: null },
  { id: 3, nickname: "空博主", avatarUrl: null }];
const rules = [rule(11, 1, "默认系列"), rule(12, 1, "另一份规则"), rule(21, 2, "同名规则")];
const item = (view, name) => view.nodes().find(node => node.props.role === "treeitem" && textOf(node).includes(name));

test("文件树显示全体博主，当前规则及所属博主高亮展开，其他博主可独立展开", async context => {
  const selected = [];
  const view = await mountComponent(context, RuleTree, { creators, rules, selectedRuleId: 11, selectedCreatorId: 1,
    onSelectCreator: id => selected.push(id) });
  assert.equal(item(view, "博主甲").props["aria-expanded"], true);
  assert.equal(item(view, "博主甲").props["aria-selected"], true);
  assert.equal(item(view, "默认系列").props["aria-current"], "page");
  assert.ok(item(view, "空博主"));
  assert.equal(item(view, "同名规则"), undefined);
  await click(item(view, "博主乙"));
  assert.ok(item(view, "同名规则"));
  assert.ok(item(view, "默认系列"));
  assert.deepEqual(selected, [2]);
  await click(item(view, "博主乙"));
  assert.equal(item(view, "同名规则"), undefined);
  assert.equal(item(view, "博主乙").props["aria-expanded"], false);
});

test("叶节点打开原规则，重命名入口传递该规则，长名称保留完整提示", async context => {
  const name = "这是一份很长的规则名称".repeat(5);
  const longRule = rule(12, 1, name);
  const opened = []; const renamed = [];
  const view = await mountComponent(context, RuleTree, { creators, rules: [longRule], selectedRuleId: 12,
    selectedCreatorId: 1, onSelectRule: id => opened.push(id), onRename: row => renamed.push(row) });
  await click(item(view, name));
  assert.deepEqual(opened, [12]);
  assert.match(item(view, name).props.title, new RegExp(name));
  const rename = view.nodes().find(node => node.props["aria-label"] === `重命名规则 ${name}`);
  await click(rename);
  assert.equal(renamed[0].rule.id, 12);
  assert.deepEqual(opened, [12]);
});

test("无规则的博主仍可展开与选中，空库保留提炼入口", async context => {
  const chosen = []; let extracted = 0;
  const view = await mountComponent(context, RuleTree, { creators, rules: [], selectedRuleId: null,
    selectedCreatorId: 1, onSelectCreator: id => chosen.push(id), onExtract: () => extracted++ });
  await click(item(view, "空博主"));
  assert.deepEqual(chosen, [3]);
  assert.match(textOf(view.host), /暂无规则/);
  await click(view.nodes().find(node => node.props["aria-label"] === "提炼新规则"));
  assert.equal(extracted, 1);
});

test("键盘左右键折叠展开父节点，F2重命名文件，改变当前规则自动展开父节点", async context => {
  const renamed = [];
  const view = await mountComponent(context, RuleTree, { creators, rules, selectedRuleId: 11,
    selectedCreatorId: 1, onRename: row => renamed.push(row.rule.id) });
  const key = (node, value) => node.props.onKeydown({ key: value, currentTarget: node, preventDefault() {} });
  key(item(view, "默认系列"), "F2"); await settle();
  assert.deepEqual(renamed, [11]);
  key(item(view, "博主甲"), "ArrowLeft"); await settle();
  assert.equal(item(view, "默认系列"), undefined);
  key(item(view, "博主甲"), "ArrowRight"); await settle();
  assert.ok(item(view, "默认系列"));
  view.props.value = { ...view.props.value, selectedRuleId: 21, selectedCreatorId: 2 };
  await settle();
  assert.equal(item(view, "博主乙").props["aria-expanded"], true);
  assert.equal(item(view, "同名规则").props["aria-selected"], true);
});
