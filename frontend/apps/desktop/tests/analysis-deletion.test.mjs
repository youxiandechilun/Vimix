import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { ref } from "vue";
import { componentServer, mountComponent, click, textOf, settle } from "./helpers/component-host.mjs";
import { mountComposableHost } from "./helpers/composable-host.mjs";

const server = await componentServer(resolve(import.meta.dirname, ".."));
after(() => server.close());
const { useAnalysisDeletion } = await server.ssrLoadModule("/src/components/creators/use-analysis-deletion.ts");
const { referenceApi } = await server.ssrLoadModule("/src/api/modules.ts");
const { default: Dialog } = await server.ssrLoadModule("/src/components/creators/AnalysisDeleteDialog.vue");
const { default: VideoCard } = await server.ssrLoadModule("/src/components/creators/VideoCard.vue");
const video = { id: 4, title: "样例参考视频", analysisStatus: "DONE", durationMs: 1000, publishedAt: null, coverUrl: null };
const target = { videoId: 4, title: video.title };
const button = (view, label) => view.nodes().find(node => node.tag === "button" && textOf(node) === label);

test("取消不发送请求，删除全部报告与指定版本使用不同接口", async context => {
  const calls = []; const completed = [];
  context.mock.method(referenceApi, "deleteAnalyses", async id => { calls.push(["all", id]); });
  context.mock.method(referenceApi, "deleteAnalysis", async id => { calls.push(["version", id]); });
  const { state } = mountComposableHost(context, () => useAnalysisDeletion(ref("user1:video4"), value => completed.push(value)));
  state.open(target); state.close(); await state.confirm();
  assert.deepEqual(calls, []);
  state.open(target); await state.confirm();
  state.open({ ...target, version: { id: 37, number: 2 } }); await state.confirm();
  assert.deepEqual(calls, [["all", 4], ["version", 37]]);
  assert.equal(completed.length, 2);
  assert.equal(state.target.value, null);
});

test("提交期间防止重复和关闭；失败保留对象与错误，可重试", async context => {
  let rejectRequest; let calls = 0;
  context.mock.method(referenceApi, "deleteAnalyses", () => { calls++; return new Promise((_, reject) => { rejectRequest = reject; }); });
  const { state } = mountComposableHost(context, () => useAnalysisDeletion(ref("user1"), () => {}));
  state.open(target); const pending = state.confirm();
  await state.confirm(); state.close(); state.open({ videoId: 5, title: "另一条" });
  assert.equal(calls, 1); assert.equal(state.target.value.videoId, 4); assert.equal(state.busy.value, true);
  rejectRequest(new Error("分析仍在运行，请稍后再试")); await pending;
  assert.match(state.error.value, /分析仍在运行/); assert.equal(state.busy.value, false);
  context.mock.method(referenceApi, "deleteAnalyses", async () => {});
  await state.confirm(); assert.equal(state.target.value, null);
});

test("切换账号或路由、卸载后，旧删除响应不能发布成功或清空新对象", async context => {
  let finish; const completed = [];
  context.mock.method(referenceApi, "deleteAnalyses", () => new Promise(resolve => { finish = resolve; }));
  const scope = ref("user1:/references");
  const host = mountComposableHost(context, () => useAnalysisDeletion(scope, value => completed.push(value)));
  host.state.open(target); const pending = host.state.confirm();
  scope.value = "user2:/references";
  host.state.open({ videoId: 9, title: "新账号的视频" });
  finish(null); await pending;
  assert.deepEqual(completed, []); assert.equal(host.state.target.value.videoId, 9);
  const next = host.state.confirm(); host.unmount(); finish(null); await next;
  assert.deepEqual(completed, []);
});

test("确认弹窗明确删除范围，忙碌时禁用取消并保留服务端错误", async context => {
  let confirmed = 0; let closed = 0;
  const view = await mountComponent(context, Dialog, { target, busy: false, error: null, onClose: () => closed++, onConfirm: () => confirmed++ });
  assert.match(textOf(view.body), /全部分析版本/);
  assert.match(textOf(view.body), /原视频、历史任务与账单保留/);
  await click(button(view, "取消")); assert.equal(closed, 1); assert.equal(confirmed, 0);
  view.props.value = { ...view.props.value, target: { ...target, version: { id: 37, number: 2 } }, busy: true }; await settle();
  assert.match(textOf(view.body), /分析版本 v2/);
  await click(button(view, "取消")); view.key("Escape"); await settle(); assert.equal(closed, 1);
  assert.equal(button(view, "删除中…").props.disabled, true);
  view.props.value = { ...view.props.value, busy: false, error: "分析尚未结束" }; await settle();
  assert.match(textOf(view.body), /分析尚未结束/);
  await click(button(view, "确认删除")); assert.equal(confirmed, 1);
});

test("三种卡片布局提供独立报告操作，未分析视频不显示删除报告", async context => {
  const events = [];
  const view = await mountComponent(context, VideoCard, { video, selected: false, layout: "cards",
    onOpen: () => events.push("open"), onReport: () => events.push("report"), onDeleteReport: () => events.push("delete") });
  for (const layout of ["cards", "list", "compact"]) {
    view.props.value = { ...view.props.value, layout }; await settle();
    await click(button(view, "查看报告")); await click(button(view, "删除报告"));
  }
  assert.deepEqual(events, ["report", "delete", "report", "delete", "report", "delete"]);
  view.props.value = { ...view.props.value, video: { ...video, analysisStatus: "NONE" } }; await settle();
  assert.equal(button(view, "删除报告"), undefined);
});
