import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { createPinia } from "pinia";
import { createMemoryHistory, createRouter } from "vue-router";
import { componentServer, mountComponent, click, textOf, settle } from "./helpers/component-host.mjs";

const server = await componentServer(resolve(import.meta.dirname, ".."));
after(() => server.close());
const { default: Action } = await server.ssrLoadModule("/src/components/workbench/ReferenceRuleAction.vue");
const { referenceApi, modelApi } = await server.ssrLoadModule("/src/api/modules.ts");
const { useSession } = await server.ssrLoadModule("/src/stores/session.ts");
const submission = await server.ssrLoadModule("/src/components/workbench/reference-rule-submission.ts");
let sequence = 9000;
const button = (view, label) => view.nodes().find(node => node.tag === "button" && textOf(node) === label);
async function setup(context, distill) {
  const owner = ++sequence, video = ++sequence;
  const pinia = createPinia();
  const session = useSession(pinia); session.profile = { id: owner };
  context.mock.method(referenceApi, "rules", async () => []);
  context.mock.method(referenceApi, "distill", distill);
  context.mock.method(referenceApi, "task", async id => ({ id, status: "SUCCEEDED", errorMessage: null }));
  context.mock.method(modelApi, "preferences", async () => [{ kind: "TEXT", selectedModelId: 9,
    options: [{ id: 9, displayName: "可用模型", priceReady: true, reasoningEfforts: [] }] }]);
  const router = createRouter({ history: createMemoryHistory(), routes: [
    { path: "/references/:id", component: { render: () => null } },
    { path: "/tasks", component: { render: () => null } }, { path: "/rules/:id", component: { render: () => null } },
  ] });
  await router.push(`/references/${video}`);
  const view = await mountComponent(context, Action, { videoId: video, analysisId: 4 }, { plugins: [pinia, router] });
  context.after(() => { const pending = submission.referenceRuleSubmission(owner, video); if (pending) submission.clearReferenceRuleSubmission(pending); });
  await click(button(view, "提炼创作规则 / Skill")); await settle(); await settle();
  return { view, owner, video, session };
}

test("单独收录的视频无需博主即可按精确分析版本提炼规则", async context => {
  const calls = [];
  const { view, video } = await setup(context, async (...args) => { calls.push(args); return { id: 51, status: "SUCCEEDED" }; });
  assert.equal(button(view, "开始提炼").props.disabled, false);
  await click(button(view, "开始提炼")); await settle();
  assert.equal(calls.length, 1);
  assert.equal(calls[0][0], video);
  assert.equal(calls[0][1], "单视频创作规则");
  assert.deepEqual(calls[0][2], [4]);
  assert.equal(calls[0][4], 30);
  assert.equal(calls[0][5], 9);
  assert.match(textOf(view.host), /规则草案已保存/);
  assert.ok(button(view, "重新提炼"));
});

test("未知响应重试保持原分析、名称、模型、预算和请求键，不再次授权新任务", async context => {
  const calls = [];
  const { view } = await setup(context, async (...args) => {
    calls.push(args); if (calls.length === 1) throw new Error("响应中断"); return { id: 52, status: "SUCCEEDED" };
  });
  await click(button(view, "开始提炼"));
  assert.match(textOf(view.host), /接收结果未确认/);
  view.props.value = { ...view.props.value, analysisId: 99 }; await settle();
  await click(button(view, "核实原提交")); await settle();
  assert.equal(calls.length, 2);
  assert.deepEqual(calls[1], calls[0]);
  assert.deepEqual(calls[1][2], [4]);
});

test("提交在途时切换账号，旧响应保留原账号回执且不覆盖新面板", async context => {
  let finish;
  const { view, owner, video, session } = await setup(context, () => new Promise(resolve => { finish = resolve; }));
  await click(button(view, "开始提炼"));
  session.profile = { id: owner + 100000 }; await settle();
  finish({ id: 53, status: "SUCCEEDED" }); await settle(); await settle();
  assert.equal(submission.referenceRuleSubmission(owner, video).taskId, 53);
  assert.doesNotMatch(textOf(view.host), /规则草案已保存/);
  await click(button(view, "提炼创作规则 / Skill")); await settle();
  assert.equal(view.nodes().find(node => node.tag === "input" && node.props.maxlength === "64").value, "单视频创作规则");
  assert.equal(submission.referenceRuleSubmission(owner + 100000, video), null);
});

test("无分析报告时提供先分析提示且不能发起提炼", async context => {
  let calls = 0;
  context.mock.method(referenceApi, "analyses", async () => ({ versions: [], latestTask: null }));
  const { view } = await setup(context, async () => { calls++; });
  view.props.value = { ...view.props.value, analysisId: undefined }; await settle();
  assert.match(textOf(view.host), /请先完成视频分析/);
  assert.equal(button(view, "开始提炼").props.disabled, true);
  await click(button(view, "开始提炼")); assert.equal(calls, 0);
});
