import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { defineComponent, h, ref } from "vue";
import { click, componentServer, mountComponent, settle, textOf } from "./helpers/component-host.mjs";

const vite = await componentServer(resolve(import.meta.dirname, ".."), { hoistStatic: false });
after(() => vite.close());
const { default: ChatProcessPanel } = await vite.ssrLoadModule("/src/components/workbench/ChatProcessPanel.vue");
const { default: MessageList } = await vite.ssrLoadModule("/src/components/workbench/MessageList.vue");
const { useWorkbenchStream } = await vite.ssrLoadModule("/src/composables/use-workbench-stream.ts");
const { workbenchApi } = await vite.ssrLoadModule("/src/api/modules.ts");
const shot = (shotNo, state = "SAVED", changes = {}) => ({ shotNo, durationSec: 6, visual: `画面${shotNo}：咖啡店窗边`,
  action: `动作${shotNo}：拆开信封`, copy: `原句${shotNo}：我一直在等你`, subtitle: `字幕${shotNo}：三年后`, audioNote: `声音${shotNo}：雨声`, state, ...changes });
const process = (changes = {}) => ({ activities: [{ id: "prepare", label: "读取创作资料", status: "DONE", elapsedMs: 1200 },
  { id: "plan", label: "编写分镜", status: "RUNNING", elapsedMs: 12_000 }], draft: { title: "一封旧信", targetDurationSec: 30,
  savedShots: 1, durationSec: 6, complete: false, shots: [shot(1), shot(2, "WRITING")] }, ...changes });
const toggle = view => view.nodes().find(node => node.tag === "button" && node.props["aria-controls"]);
const rows = view => view.nodes().filter(node => node.tag === "article" && node.props["data-shot-no"]);

test("连接阶段复用消息时钟持续计时，无新模型事件、收起重开及终态都不会重置", async context => {
  const startedAt = "2026-10-29T06:04:00Z";
  context.mock.timers.enable({ apis: ["Date", "setInterval"], now: Date.parse(startedAt) + 34_000 });
  const previous = Object.getOwnPropertyDescriptor(globalThis, "ResizeObserver");
  Object.defineProperty(globalThis, "ResizeObserver", { configurable: true, value: class {
    constructor() { globalThis.HTMLElement.prototype.scrollTo = function () {}; }
    observe() {} disconnect() {}
  } });
  context.after(() => { if (previous) Object.defineProperty(globalThis, "ResizeObserver", previous); else delete globalThis.ResizeObserver; });
  const data = { activities: [{ id: "connect", label: "正在连接模型", status: "RUNNING", elapsedMs: 0 }], draft: null };
  const message = { id: 51, role: "AGENT", kind: "TEXT", content: "", status: "RUNNING", createdAt: startedAt,
    plan: null, task: null, chatTask: { id: 7, status: "RUNNING" }, process: data };
  const view = await mountComponent(context, MessageList, { messages: [message], userName: "测试", userAvatar: null, latestPlanId: null, focusMessageId: null });
  const times = () => view.nodes().filter(node => node.props.class === "stage-time").map(textOf);
  assert.deepEqual(times(), ["已用34秒"]);
  context.mock.timers.tick(2_000); await settle();
  assert.deepEqual(times(), ["已用36秒"]);
  await click(toggle(view)); context.mock.timers.tick(14_000); await settle(); await click(toggle(view));
  assert.deepEqual(times(), ["已用50秒"], "重新展开不重设当前阶段开始时间");
  const completed = { activities: [{ ...data.activities[0], status: "DONE" },
    { id: "done", label: "本轮已完成", status: "DONE", elapsedMs: 50_000 }], draft: null };
  view.props.value = { ...view.props.value, messages: [{ ...message, status: "DONE", process: completed }] }; await settle();
  assert.deepEqual(times(), ["耗时50秒", "第50秒结束"]);
  context.mock.timers.tick(5_000); await settle();
  assert.deepEqual(times(), ["耗时50秒", "第50秒结束"], "终态耗时不再增长");
});

test("当前阶段从自己的开始时间计时，已完成阶段按下一阶段时点显示耗时", async context => {
  const startedAt = "2026-10-29T06:04:00Z", base = Date.parse(startedAt);
  const data = { activities: [{ id: "connect", label: "正在连接模型", status: "DONE", elapsedMs: 0 },
    { id: "write", label: "正在编写分镜（未保存）", status: "RUNNING", elapsedMs: 30_000 }], draft: null };
  const view = await mountComponent(context, ChatProcessPanel, { process: data, running: true, startedAt, nowMs: base + 65_000 });
  const times = () => view.nodes().filter(node => node.props.class === "stage-time").map(textOf);
  assert.deepEqual(times(), ["耗时30秒", "已用35秒"]);
  view.props.value = { ...view.props.value, nowMs: base + 95_000 }; await settle();
  assert.deepEqual(times(), ["耗时30秒", "已用1分05秒"]);
});

test("缺失或异常的本轮时钟明确标出开始时点，不显示NaN或负耗时", async context => {
  const data = { activities: [{ id: "connect", label: "正在连接模型", status: "RUNNING", elapsedMs: 7_000 }], draft: null };
  const view = await mountComponent(context, ChatProcessPanel, { process: data, running: true, startedAt: "bad-date", nowMs: 0 });
  assert.match(textOf(view.host), /开始于第7秒/); assert.doesNotMatch(textOf(view.host), /NaN|已用-/);
  view.props.value = { ...view.props.value, startedAt: "2026-10-29T06:04:00Z", nowMs: Date.parse("2026-10-29T06:03:50Z") }; await settle();
  assert.match(textOf(view.host), /已用0秒/); assert.doesNotMatch(textOf(view.host), /已用-/);
});

test("运行中直接展开真实阶段、时长和逐镜内容，草稿与保存结果明确分开且不泄露内部字段", async context => {
  const data = process({ reasoning: "SECRET_REASONING", rawJson: "SECRET_RAW_TOOL" });
  const view = await mountComponent(context, ChatProcessPanel, { process: data, running: true });
  assert.equal(toggle(view).props["aria-expanded"], true);
  const text = textOf(view.host);
  for (const value of ["读取创作资料", "已完成", "12秒", "已保存 1 镜", "6 / 30 秒", "编写中 · 未保存", "画面1", "动作1", "原句1", "字幕1", "声音1"]) assert.ok(text.includes(value), value);
  assert.equal(rows(view).length, 2);
  assert.deepEqual(rows(view).map(row => row.props["data-shot-state"]), ["SAVED", "WRITING"]);
  assert.doesNotMatch(text, /SECRET_|完整方案已保存/);
  assert.equal(view.nodes().some(node => node.props.role === "dialog"), false);
});

test("用户收起状态跨增量和终态保持，结束后过程不消失，历史消息可手动展开", async context => {
  const view = await mountComponent(context, ChatProcessPanel, { process: process(), running: true });
  await click(toggle(view)); assert.equal(toggle(view).props["aria-expanded"], false);
  const completed = process({ draft: { ...process().draft, savedShots: 2, durationSec: 12, complete: true, shots: [shot(1), shot(2)] } });
  view.props.value = { process: completed, running: false }; await settle();
  assert.equal(toggle(view).props["aria-expanded"], false); assert.equal(rows(view).length, 0);
  assert.match(textOf(view.host), /完整方案已保存 · 2 镜 · 12 \/ 30 秒/);
  assert.match(textOf(view.host), /本轮已结束/);
  await click(toggle(view)); assert.equal(rows(view).length, 2);
  assert.equal(rows(view).some(row => row.props["data-shot-state"] === "WRITING"), false);
  const historical = await mountComponent(context, ChatProcessPanel, { process: completed, running: false });
  assert.equal(toggle(historical).props["aria-expanded"], false);
  await click(toggle(historical)); assert.equal(rows(historical).length, 2);
});

test("长方案默认只预览最近六镜，主动展开全部后后续进度不改变选择", async context => {
  const draft = { ...process().draft, savedShots: 8, durationSec: 48, targetDurationSec: 60, shots: Array.from({ length: 8 }, (_, i) => shot(i + 1)) };
  const view = await mountComponent(context, ChatProcessPanel, { process: process({ draft }), running: true });
  assert.deepEqual(rows(view).map(row => row.props["data-shot-no"]), [3,4,5,6,7,8]);
  assert.match(textOf(view.host), /预览最近 6 \/ 8 镜/);
  await click(view.nodes().find(node => node.tag === "button" && textOf(node).includes("展开全部")));
  assert.equal(rows(view).length, 8);
  view.props.value = { process: process({ draft: { ...draft, savedShots: 9, durationSec: 54, shots: [...draft.shots, shot(9)] } }), running: true };
  await settle(); assert.equal(rows(view).length, 9);
  await click(view.nodes().find(node => node.tag === "button" && textOf(node) === "只看最近 6 镜"));
  assert.deepEqual(rows(view).map(row => row.props["data-shot-no"]), [4,5,6,7,8,9]);
});

test("失败或停止保留未保存草稿且不冒充完整方案，缺少草稿时只显示真实执行阶段", async context => {
  const failed = process({ activities: [{ id: "save", label: "保存方案", status: "FAILED", elapsedMs: 62000 }] });
  const view = await mountComponent(context, ChatProcessPanel, { process: failed, running: true });
  view.props.value = { process: failed, running: false }; await settle();
  assert.match(textOf(view.host), /失败开始于第1分02秒/); assert.match(textOf(view.host), /尚未保存为完整方案/);
  assert.match(textOf(view.host), /未完成的分镜草稿/); assert.doesNotMatch(textOf(view.host), /正在编写的分镜|完整方案已保存/);
  const preparing = await mountComponent(context, ChatProcessPanel, { process: process({ draft: null, activities: [{ id: "reply", label: "生成回复", status: "RUNNING", elapsedMs: 0 }] }), running: true });
  assert.match(textOf(preparing.host), /生成回复/); assert.doesNotMatch(textOf(preparing.host), /正在准备方案|方案生成过程/); assert.equal(rows(preparing).length, 0);
  preparing.props.value = { process: { activities: [], draft: null }, running: true }; await settle();
  assert.match(textOf(preparing.host), /正在处理本轮请求/);
});

test("SSE真实快照在消息内更新过程，正文仍流式显示、镜头节点复用、不拉回阅读位置且终态保留", async context => {
  const previousResize = Object.getOwnPropertyDescriptor(globalThis, "ResizeObserver");
  let scrolls = 0;
  Object.defineProperty(globalThis, "ResizeObserver", { configurable: true, value: class {
    constructor() { globalThis.HTMLElement.prototype.scrollTo = () => { scrolls++; }; }
    observe() {} disconnect() {}
  } });
  context.after(() => { if (previousResize) Object.defineProperty(globalThis, "ResizeObserver", previousResize); else delete globalThis.ResizeObserver; });
  let wire;
  context.mock.method(workbenchApi, "stream", async () => new Response(new ReadableStream({ start(controller) { wire = controller; } }), { headers: { "Content-Type": "text/event-stream" } }));
  context.mock.method(workbenchApi, "send", async () => assert.fail("进度订阅不得重新提交生成"));
  const message = (changes = {}) => ({ id: 20, role: "AGENT", kind: "TEXT", content: "", status: "RUNNING", createdAt: "2026-10-29T03:00:00Z",
    plan: null, task: null, chatTask: { id: 7, status: "RUNNING", progressText: "正在生成方案" }, ...changes });
  const snapshots = ref([message()]);
  const Root = defineComponent({ setup() {
    const state = useWorkbenchStream(ref(1), ref(10), snapshots, async () => {
      snapshots.value = [message({ content: "方案已保存", status: "DONE" })]; // lagging final GET has no process yet
    }, async () => {});
    return () => h(MessageList, { messages: state.messages.value, userName: "测试", userAvatar: null, latestPlanId: null, focusMessageId: null });
  } });
  const view = await mountComponent(context, Root, {});
  const emit = async (type, value) => {
    wire.enqueue(new TextEncoder().encode(`event: ${type}\ndata: ${JSON.stringify(value)}\n\n`)); await settle(); await settle();
  };
  const snapshot = (revision, content, data) => ({ projectId: 1, taskId: 7, messageId: 20, revision, content, progressText: "正在生成方案", process: data });
  await emit("chat.snapshot", snapshot(1, "先整理剧本", process()));
  assert.match(textOf(view.host), /先整理剧本/); const savedRow = rows(view)[0];
  const scroller = view.nodes().find(node => node.props.role === "log");
  scroller.scrollHeight = 2000; scroller.clientHeight = 400; scroller.scrollTop = 0; scroller.props.onScrollPassive();
  const before = scrolls;
  await emit("chat.snapshot", snapshot(2, "先整理剧本，继续写分镜", process()));
  assert.equal(rows(view)[0], savedRow, "公开正文增量不重建已保存镜头节点");
  assert.match(textOf(view.host), /继续写分镜/); assert.equal(scrolls, before, "读旧消息时不拉回底部");
  await emit("chat.snapshot", snapshot(3, "先整理剧本，继续写分镜", process({ activities: [
    { id: "prepare", label: "读取创作资料", status: "DONE", elapsedMs: 1200 },
    { id: "plan", label: "编写分镜", status: "RUNNING", elapsedMs: 13000 } ] })));
  assert.equal(rows(view)[0], savedRow, "活动计时更新不重建未变化的分镜行"); assert.match(textOf(view.host), /耗时11秒/); assert.match(textOf(view.host), /已用/);
  await emit("chat.finished", { projectId: 1, taskId: 7, messageId: 20, status: "SUCCEEDED" });
  assert.match(textOf(view.host), /方案已保存/); assert.match(textOf(view.host), /方案生成过程/);
  assert.equal(rows(view)[0], savedRow); assert.match(textOf(view.host), /本轮已结束/);
  assert.equal(workbenchApi.send.mock.calls.length, 0);
});
