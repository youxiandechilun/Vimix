import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { componentServer, mountComponent, click, textOf, settle } from "./helpers/component-host.mjs";

const server = await componentServer(resolve(import.meta.dirname, ".."));
after(() => server.close());
const { default: CandidateTile } = await server.ssrLoadModule("/src/components/workbench/CandidateTile.vue");
const { default: TaskCard } = await server.ssrLoadModule("/src/components/workbench/TaskCard.vue");
const candidate = (id, overrides = {}) => ({ id, kind: "IMAGE", title: `镜头一候选${id}`, shotNo: 1, shotId: 5, planVersionId: 6, selectedForVideo: false,
  url: "https://example.test/image.png", status: "AVAILABLE", selectedForCompose: false,
  expiresAt: "2026-12-31T12:00:00Z", isDev: false, canRestore: false, restoreUnavailableReason: null, ...overrides });
const task = candidates => ({ id: 3, taskType: "GENERATE", status: "SUCCEEDED", progressDone: 1, progressTotal: 1, planVersionId: 6, generationStage: "IMAGES",
  errorMessage: null, progressText: null, steps: [], candidates, isDev: false });
const button = (view, label) => view.nodes().find(node => node.tag === "button" && textOf(node).trim() === label);

test("候选图片可通过按钮打开大图、加载失败可重试，Escape和关闭按钮均关闭预览", async context => {
  const view = await mountComponent(context, CandidateTile, { candidate: candidate(1) });
  const trigger = view.nodes().find(node => node.props["aria-label"] === "查看大图：镜头一候选1");
  trigger.focus();
  await click(trigger);
  assert.equal(view.nodes().filter(node => node.props.role === "dialog").length, 1);
  const image = view.nodes().find(node => node.tag === "img" && node.parent?.props.class === "preview");
  assert.ok(image);
  image.props.onError();
  await settle();
  assert.match(textOf(view.body), /图片暂时无法加载/);
  await click(button(view, "重新加载"));
  assert.equal(view.nodes().filter(node => node.tag === "img").length, 2);
  view.key("Escape");
  await settle(); await settle();
  assert.equal(view.nodes().filter(node => node.props.role === "dialog").length, 0);
  assert.equal(globalThis.document.activeElement, trigger);
  await click(trigger);
  await click(view.nodes().find(node => node.props["aria-label"] === "关闭"));
  await settle();
  assert.equal(view.nodes().filter(node => node.props.role === "dialog").length, 0);
});

test("修改、优化和单张丢弃只发送对应候选事件，不生成新任务；忙碌时禁用写操作", async context => {
  const events = [];
  const first = candidate(1); const second = candidate(2);
  const view = await mountComponent(context, TaskCard, { task: task([first, second]),
    onModify: value => events.push(["modify", value.id]), onOptimize: value => events.push(["optimize", value.id]),
    onDiscard: value => events.push(["discard", value.id]) });
  await click(button(view, "修改"));
  await click(view.nodes().filter(node => node.tag === "button" && textOf(node).trim() === "优化")[1]);
  await click(view.nodes().find(node => node.props["aria-label"] === "镜头一候选2 的操作"));
  await click(button(view, "丢弃这张图片"));
  assert.deepEqual(events, [["modify", 1], ["optimize", 2], ["discard", 2]]);
  view.props.value = { ...view.props.value, candidateBusyIds: [1] };
  await settle();
  assert.equal(await click(button(view, "修改")), false);
  assert.equal(events.length, 3);
});

test("全部被丢弃时仍可展开找回，找回全部仅含可恢复项，过期项显示原因且不可点击", async context => {
  const events = [];
  const first = candidate(1, { status: "DISCARDED", url: null, canRestore: true });
  const second = candidate(2, { status: "DISCARDED", url: null, canRestore: false, restoreUnavailableReason: "已超过保留时间" });
  const view = await mountComponent(context, TaskCard, { task: task([first, second]),
    onRestore: value => events.push(["restore", value.id]), onRestoreAll: values => events.push(["all", values.map(value => value.id)]) });
  assert.match(textOf(view.host), /已丢弃 2 个结果/);
  await click(button(view, "找回结果"));
  assert.match(textOf(view.host), /已超过保留时间/);
  const restore = view.nodes().filter(node => node.tag === "button" && textOf(node).trim() === "找回");
  assert.equal(restore.length, 2);
  assert.equal(await click(restore[1]), false);
  await click(restore[0]);
  await click(view.nodes().find(node => node.tag === "button" && textOf(node).startsWith("找回全部")));
  assert.deepEqual(events, [["restore", 1], ["all", [1]]]);
  view.props.value = { ...view.props.value, candidateBusyIds: [1] };
  await settle();
  assert.equal(await click(view.nodes().find(node => node.tag === "button" && textOf(node).startsWith("找回全部"))), false);
});

test("视频候选保留播放控件，且不显示图片修改与优化入口", async context => {
  const view = await mountComponent(context, CandidateTile, { candidate: candidate(1, { kind: "VIDEO" }) });
  const video = view.nodes().find(node => node.tag === "video");
  assert.ok(video);
  assert.equal(button(view, "修改"), undefined);
  assert.equal(button(view, "优化"), undefined);
  assert.ok(view.nodes().find(node => node.props["aria-label"] === "播放 镜头一候选1"));
});

test("图片确认仅触发选择和继续事件；已保存图片仍能选择，过期图片不能用于视频或修改", async context => {
  const events = [];
  const image = candidate(1, { status: "SAVED", selectedForVideo: true });
  const expired = candidate(2, { expiresAt: "2020-01-01T00:00:00Z" });
  const view = await mountComponent(context, TaskCard, { task: task([image, expired]),
    onChooseImage: value => events.push(["choose", value.id]), onContinueVideo: () => events.push(["continue"]) });
  assert.equal(view.nodes().filter(node => node.tag === "button" && textOf(node).trim() === "修改").length, 1);
  const chosen = button(view, "已选作视频首帧");
  assert.equal(chosen.props["aria-pressed"], true);
  await click(chosen);
  await click(button(view, "确认图片并生成视频"));
  assert.deepEqual(events, [["choose", 1], ["continue"]]);
});

for (const generationStage of ["AUTO", "CONTINUOUS"]) test(`${generationStage}自动任务不要求逐张审核或手工合成，中间产物不可破坏执行依赖`, async context => {
  const image = candidate(1);
  const video = candidate(2, { kind: "VIDEO", selectedForCompose: true });
  const view = await mountComponent(context, TaskCard, { task: { ...task([image, video]), generationStage, progressDone: 3, progressTotal: 3 } });
  assert.doesNotMatch(textOf(view.host), /确认图片后再生成视频/);
  for (const label of ["选作视频首帧", "确认图片并生成视频", "合成选中镜头", "丢弃未选结果", "修改", "优化"]) assert.equal(button(view, label), undefined);
  assert.match(textOf(view.host), /片段已生成/);
  assert.doesNotMatch(textOf(view.host), /成片请查看后续合成任务/);
  assert.match(textOf(view.host), /查看已生成结果/);
  await click(view.nodes().find(node => node.props["aria-label"] === "镜头一候选2 的操作"));
  assert.equal(button(view, "取消选入合成"), undefined);
  assert.equal(button(view, "丢弃这个结果"), undefined);
  assert.ok(button(view, "保存到作品库"));
});

test("自动生成步骤全部交付但合成仍在运行时，显示服务端拼接进度，不冒充整个成片已完成", async context => {
  const view = await mountComponent(context, TaskCard, { task: { ...task([]), generationStage: "CONTINUOUS", status: "RUNNING",
    progressDone: 3, progressTotal: 3, progressText: "片段已生成，正在自动拼接" } });
  assert.match(textOf(view.host), /片段已生成，正在自动拼接/);
  assert.doesNotMatch(textOf(view.host), /本次任务已完成|正在依次续接上一段末帧|成片请查看后续合成任务/);
});
