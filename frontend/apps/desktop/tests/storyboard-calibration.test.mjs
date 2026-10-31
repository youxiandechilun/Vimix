import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { componentServer, mountComponent, click, textOf, settle } from "./helpers/component-host.mjs";

const server = await componentServer(resolve(import.meta.dirname, ".."), { hoistStatic: false });
after(() => server.close());
const { emptyStudio, readStudio } = await server.ssrLoadModule("/src/creation/studio-document.ts");
const { parseScreenplay, buildStoryboards } = await server.ssrLoadModule("/src/creation/algorithms.ts");
const StoryboardStudio = (await server.ssrLoadModule("/src/components/studio/StoryboardStudio.vue")).default;
const script = "场景：咖啡店\n林夏：今天终于见到你了。\n林夏拿起信封。";
function fixture() {
  const parsed = parseScreenplay(script);
  return { ...emptyStudio(), script, analysedScript: script, storyboardSourceScript: script,
    beats: parsed.beats, assets: parsed.assets, shots: buildStoryboards(parsed.beats, { targetDurationSeconds: 15 }) };
}
function record() {
  return { taskId: 71, operation: "STORYBOARD_DETAIL", createdAt: "2026-10-27T08:00:00.000Z", sourceScript: script,
    warnings: ["请核对信封的持物手"], assets: [{ id: "letter", kind: "prop", name: "信封", description: "原文中的信封" }],
    shots: [{ id: "shot-1", title: "咖啡店", sceneName: "咖啡店", sourceQuotes: ["今天终于见到你了。", "林夏拿起信封。"] }] };
}
const button = (view, label) => view.nodes().find(node => node.tag === "button" && textOf(node).trim() === label);

test("全片校准记录保存原任务和逐镜原文证据，允许保留历史剧本版本且旧文档保持兼容", () => {
  const document = fixture(), records = [record(), { ...record(), taskId: 72, operation: "ASSET_AUDIT", sourceScript: "旧剧本原文", shots: undefined }];
  const saved = readStudio({ ...document, calibrationRecords: records });
  assert.deepEqual(saved.calibrationRecords, JSON.parse(JSON.stringify(records)));
  assert.equal(saved.script, document.script);
  assert.equal(readStudio(document).calibrationRecords, undefined);
  assert.deepEqual(readStudio({ ...document, calibrationRecords: [] }).calibrationRecords, []);
});

test("伪造任务、错误字段类型与非原文引文不能作为校准证据保存", () => {
  const document = fixture();
  for (const value of [
    { ...record(), taskId: 0 }, { ...record(), taskId: "71" }, { ...record(), operation: "<script>" },
    { ...record(), createdAt: "not a date" }, { ...record(), warnings: [123] },
    { ...record(), assets: [{ ...record().assets[0], kind: ["prop"] }] },
    { ...record(), assets: [{ ...record().assets[0], description: 123 }] },
    { ...record(), shots: [{ ...record().shots[0], sourceQuotes: ["剧本没有出现的动作"] }] },
    { ...record(), shots: [{ ...record().shots[0], sourceQuotes: [""] }] },
    { ...record(), shots: [{ ...record().shots[0], sourceQuotes: [123] }] },
  ]) assert.throws(() => readStudio({ ...document, calibrationRecords: [value] }), /校准记录/);
  assert.throws(() => readStudio({ ...document, calibrationRecords: [record(), record()] }), /校准记录/);
});

test("校准记录只保留最近三条，资产/镜头/引文/文字长度有界且仍受整个文档2MiB限制", () => {
  const document = fixture(), item = record();
  assert.equal(readStudio({ ...document, calibrationRecords: [1, 2, 3].map(taskId => ({ ...item, taskId })) }).calibrationRecords.length, 3);
  for (const value of [
    [1, 2, 3, 4].map(taskId => ({ ...item, taskId })),
    [{ ...item, sourceScript: "甲".repeat(50001) }],
    [{ ...item, warnings: Array(101).fill("提示") }],
    [{ ...item, warnings: ["甲".repeat(2001)] }],
    [{ ...item, assets: Array.from({ length: 301 }, (_, index) => ({ ...item.assets[0], id: `asset-${index}` })) }],
    [{ ...item, shots: Array.from({ length: 301 }, (_, index) => ({ ...item.shots[0], id: `shot-${index}` })) }],
    [{ ...item, shots: [{ ...item.shots[0], sourceQuotes: Array(1001).fill("信封") }] }],
    [{ ...item, sourceScript: "甲".repeat(50000), shots: [{ ...item.shots[0], sourceQuotes: ["甲".repeat(50001)] }] }],
  ]) assert.throws(() => readStudio({ ...document, calibrationRecords: value }), /校准记录/);
  assert.throws(() => readStudio({ ...document, calibrationRecords: [{ ...item, sourceScript: "甲".repeat(50000),
    shots: [{ ...item.shots[0], sourceQuotes: Array(20).fill("甲".repeat(50000)) }] }] }), /2MiB/);
});

test("校准和导出是显式事件，浏览不启动AI；空记录禁导出，执行或队列期间防重", async context => {
  const document = fixture(), calls = []; let view;
  view = await mountComponent(context, StoryboardStudio, { shots: document.shots, assets: document.assets, script,
    visualStyle: "电影写实", durationSeconds: 15, aspectRatio: "16:9", valid: true, validationErrors: [], busy: false, stale: false,
    aiEnabled: true, calibrationCount: 0, "onCalibrate-film": () => calls.push("calibrate"), "onExport-calibration": () => calls.push("export") });
  assert.deepEqual(calls, []);
  await click(button(view,"高级编辑"));
  assert.equal(button(view, "导出校准记录").props.disabled, true);
  assert.equal(await click(button(view, "导出校准记录")), false);
  await click(button(view, "校准全片素材与场景")); assert.deepEqual(calls, ["calibrate"]);
  view.props.value = { ...view.props.value, calibrationCount: 2 }; await settle();
  await click(button(view, "导出校准记录")); assert.deepEqual(calls, ["calibrate", "export"]);
  for (const state of [{ busy: true, queueBusy: false }, { busy: false, queueBusy: true }]) {
    view.props.value = { ...view.props.value, ...state }; await settle();
    assert.equal(button(view, "校准全片素材与场景").props.disabled, true);
    assert.equal(button(view, "导出校准记录").props.disabled, true);
  }
  view.props.value = { ...view.props.value, busy: false, queueBusy: false, scriptStale: true }; await settle();
  assert.equal(button(view, "校准全片素材与场景").props.disabled, true);
  assert.equal(button(view, "导出校准记录").props.disabled, false);
});
