import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { h, provide, reactive } from "vue";
import { createPinia, setActivePinia } from "pinia";
import { routerKey, routeLocationKey } from "vue-router";
import { componentServer, mountComponent, click, textOf, settle } from "./helpers/component-host.mjs";

const server = await componentServer(resolve(import.meta.dirname, ".."));
after(() => server.close());
const { default: ConfirmGenerateDialog } = await server.ssrLoadModule("/src/components/workbench/ConfirmGenerateDialog.vue");
const { default: RepeatConfigDialog } = await server.ssrLoadModule("/src/components/workbench/RepeatConfigDialog.vue");
const { default: PlanEditorPage } = await server.ssrLoadModule("/src/pages/workbench/PlanEditorPage.vue");
const { workbenchApi, assetApi, modelApi } = await server.ssrLoadModule("/src/api/modules.ts");
const { ApiError } = await server.ssrLoadModule("/src/api/http.ts");
const plan = (id = 6, status = "DRAFT") => ({
  plan: { id, projectId: 8, versionNo: 1, status, title: `方案 ${id}`, topic: "拍摄产品细节", scriptText: "完整口播文案",
    voicePlan: "轻声旁白", subtitlePlan: "白色字幕", keepNotes: "保留人物", changeNotes: "修改背景" },
  shots: [{ id: 50, planVersionId: id, shotNo: 1, durationMs: 3000, visual: "镜头一的全部画面描述", copyText: "镜头文案",
    subtitle: "字幕内容", audioNote: "杯子碰撞声", generationMethod: "IMAGE_TO_VIDEO", prompt: "详细生成提示词", sourceRange: null, needsUpdate: false }], shotAssets: {},
});
const quote = (stage = "IMAGES", overrides = {}) => ({ planVersionId: 6, stage, totalMicro: "2000000", availableMicro: "9000000", shortfallMicro: "0", blockers: [],
  lines: [{ kind: stage === "IMAGES" ? "IMAGE" : "VIDEO", modelId: 10, modelName: "本次选择模型", unitPriceMicro: "2000000", units: 1, subtotalMicro: "2000000", isDev: false }],
  units: [{ stepNo: 1, stepType: stage === "IMAGES" ? "IMAGE" : "VIDEO", shotNo: 1, shotId: 50, method: "IMAGE_TO_VIDEO", inputCandidateId: stage === "VIDEOS" ? 77 : null }], ...overrides });
const button = (view, label) => view.nodes().find(node => node.tag === "button" && textOf(node).trim() === label);
const mockReads = (context, overrides = {}) => {
  context.mock.method(modelApi, "preferences", async () => [{ kind: "IMAGE", selectedModelId: 10, options: [{ id: 10, displayName: "本次选择模型", priceReady: true }] }, { kind: "VIDEO", selectedModelId: 10, options: [{ id: 10, displayName: "本次选择模型", priceReady: true }] }]);
  context.mock.method(workbenchApi, "plan", async id => plan(id));
  context.mock.method(workbenchApi, "quote", async (_id, stage) => quote(stage, overrides));
  context.mock.method(workbenchApi, "shotQuote", async (_id, stage) => quote(stage, overrides));
  context.mock.method(workbenchApi, "messages", async () => [{ task: { candidates: [{ id: 77, title: "已确认的红色产品图片", url: "https://example.test/77.png" }] } }]);
};

test("默认只报价图片，完整方案与镜头可查看，未确认前不会提交", async context => {
  mockReads(context);
  let writes = 0;
  context.mock.method(workbenchApi, "confirm", async () => { writes++; });
  context.mock.method(workbenchApi, "redo", async () => { writes++; });
  const view = await mountComponent(context, ConfirmGenerateDialog, { open: true, planId: 6 });
  assert.match(textOf(view.body), /本次只生成细节图片/);
  for (const text of ["完整口播文案", "轻声旁白", "镜头一的全部画面描述", "镜头文案", "杯子碰撞声", "详细生成提示词"]) assert.ok(textOf(view.body).includes(text));
  assert.equal(workbenchApi.quote.mock.calls[0].arguments[1], "IMAGES");
  assert.ok(workbenchApi.quote.mock.calls[0].arguments[2] instanceof AbortSignal);
  assert.equal(button(view, "确认并生成细节图片").props.disabled, false);
  assert.equal(writes, 0);
});

test("提交期间阻止重复点击和关闭，成功后只触发confirmed事件", async context => {
  mockReads(context);
  let release; const events = [], calls = [];
  context.mock.method(workbenchApi, "confirm", async (...args) => { calls.push(args); await new Promise(resolve => { release = resolve; }); });
  const view = await mountComponent(context, ConfirmGenerateDialog, { open: true, planId: 6, onConfirmed: () => events.push("confirmed"), onClose: () => events.push("close") });
  await click(button(view, "确认并生成细节图片"));
  assert.equal(calls.length, 1);
  assert.equal(await click(button(view, "正在提交…")), false);
  await click(view.nodes().find(node => node.props["aria-label"] === "关闭"));
  assert.deepEqual(events, []);
  release(); await settle();
  assert.deepEqual(events, ["confirmed"]);
  assert.equal(calls[0][3], "IMAGES"); assert.deepEqual(calls[0][4], []);
  assert.equal(calls[0][5].imageModelId, 10);
});

test("网络失败保留弹窗和原始请求键，关闭重开后重试仍是同一次提交", async context => {
  mockReads(context);
  let fail = true; const calls = [], events = [];
  context.mock.method(workbenchApi, "confirm", async (...args) => { calls.push(args); if (fail) throw new Error("连接中断"); });
  const view = await mountComponent(context, ConfirmGenerateDialog, { open: true, planId: 6, onConfirmed: () => events.push("confirmed") });
  await click(button(view, "确认并生成细节图片"));
  assert.match(textOf(view.body), /连接中断/); assert.deepEqual(events, []);
  view.props.value = { ...view.props.value, open: false }; await settle();
  view.props.value = { ...view.props.value, open: true }; await settle();
  fail = false;
  await click(button(view, "确认并生成细节图片"));
  assert.deepEqual(calls[1], calls[0]); assert.deepEqual(events, ["confirmed"]);
});

test("视频确认显示所选图片并按镜头明确提交imageSelections，不自动提交图片任务", async context => {
  mockReads(context);
  const calls = [];
  context.mock.method(workbenchApi, "confirm", async (...args) => { calls.push(args); });
  const view = await mountComponent(context, ConfirmGenerateDialog, { open: true, planId: 6, stage: "VIDEOS" });
  assert.match(textOf(view.body), /已确认的红色产品图片/);
  await click(view.nodes().find(node => node.props["aria-label"] === "查看镜头 1 已选图片"));
  assert.equal(view.nodes().filter(node => node.tag === "img").length, 2);
  await click(button(view, "确认图片并生成视频"));
  assert.equal(calls.length, 1); assert.equal(calls[0][3], "VIDEOS");
  assert.deepEqual(calls[0][4], [{ shotId: 50, candidateId: 77 }]);
  assert.equal(calls[0][5].videoModelId, 10);
  assert.equal(workbenchApi.shotQuote.mock.calls.length, 0);
});

test("切换目标或关闭会取消报价读取，晚到的旧响应不能覆盖新方案", async context => {
  mockReads(context);
  const releases = new Map(), signals = [];
  context.mock.method(workbenchApi, "quote", async (id, stage, signal) => { signals.push(signal); return new Promise(resolve => releases.set(id, () => resolve(quote(stage, { planVersionId: id })))); });
  const view = await mountComponent(context, ConfirmGenerateDialog, { open: true, planId: 6 });
  view.props.value = { ...view.props.value, planId: 9 }; await settle();
  assert.equal(signals[0].aborted, true);
  releases.get(9)(); await settle();
  assert.match(textOf(view.body), /方案 9/);
  releases.get(6)(); await settle();
  assert.match(textOf(view.body), /方案 9/); assert.doesNotMatch(textOf(view.body), /方案 6/);
  view.props.value = { ...view.props.value, open: false }; await settle();
  assert.equal(signals[1].aborted, true);
});

test("镜头图片重做走同一确认链，报价受阻时无法提交", async context => {
  mockReads(context, { blockers: ["请先选择图片模型"] });
  const calls = [];
  context.mock.method(workbenchApi, "redo", async (...args) => { calls.push(args); });
  const view = await mountComponent(context, ConfirmGenerateDialog, { open: true, planId: 6, shotId: 50 });
  assert.equal(workbenchApi.shotQuote.mock.calls[0].arguments[1], "IMAGES");
  assert.match(textOf(view.body), /请先选择图片模型/);
  assert.equal(await click(button(view, "确认并生成细节图片")), false);
  assert.equal(calls.length, 0);
});

test("单镜图片确认后仅报价并重做本镜视频，提交同一shotId的明确图片", async context => {
  mockReads(context);
  const calls = [];
  context.mock.method(workbenchApi, "redo", async (...args) => { calls.push(args); });
  const view = await mountComponent(context, ConfirmGenerateDialog, { open: true, planId: 6, shotId: 50, stage: "VIDEOS" });
  assert.equal(workbenchApi.shotQuote.mock.calls[0].arguments[0], 50);
  assert.equal(workbenchApi.shotQuote.mock.calls[0].arguments[1], "VIDEOS");
  assert.equal(workbenchApi.quote.mock.calls.length, 0);
  await click(button(view, "确认图片并生成本镜视频"));
  assert.equal(calls.length, 1); assert.equal(calls[0][0], 50); assert.equal(calls[0][3], "VIDEOS");
  assert.deepEqual(calls[0][4], [{ shotId: 50, candidateId: 77 }]);
});

test("积分不足显示实际差额，保留报价与刷新入口且不发送无效确认", async context => {
  mockReads(context, { availableMicro: "500000", shortfallMicro: "1500000" });
  let writes = 0;
  context.mock.method(workbenchApi, "confirm", async () => { writes++; });
  const view = await mountComponent(context, ConfirmGenerateDialog, { open: true, planId: 6 });
  assert.match(textOf(view.body), /积分不足，还差 1\.5 积分/);
  assert.equal(await click(button(view, "确认并生成细节图片")), false);
  await click(button(view, "刷新报价"));
  assert.equal(workbenchApi.quote.mock.calls.length, 2); assert.equal(writes, 0);
});

test("明确价格拒绝后保留错误并允许重新报价，旧失败不会冒充提交成功", async context => {
  mockReads(context);
  const calls = [], events = [];
  context.mock.method(workbenchApi, "confirm", async (...args) => { calls.push(args); throw new ApiError("AUTHORIZATION_CHANGED", "报价已变化", 409, null, ""); });
  const view = await mountComponent(context, ConfirmGenerateDialog, { open: true, planId: 6, onConfirmed: () => events.push("confirmed") });
  await click(button(view, "确认并生成细节图片"));
  assert.match(textOf(view.body), /报价已变化/); assert.deepEqual(events, []);
  await click(button(view, "刷新方案与报价"));
  assert.equal(workbenchApi.quote.mock.calls.length, 2);
  assert.equal(calls.length, 1);
});

test("原重复任务弹窗仅解释分阶段流程，没有自动出片开关或保存请求", async context => {
  let writes = 0;
  context.mock.method(workbenchApi, "saveRepeatConfig", async () => { writes++; });
  const view = await mountComponent(context, RepeatConfigDialog, { open: true, project: { title: "当前项目" }, creator: null, ruleName: null, assetNames: [] });
  assert.equal(view.nodes().filter(node => node.props.role === "switch" || node.tag === "input").length, 0);
  assert.match(textOf(view.body), /确认方案/); assert.match(textOf(view.body), /查看并确认图片/); assert.match(textOf(view.body), /确认后生成视频/);
  assert.equal(button(view, "保存配置"), undefined); assert.equal(writes, 0);
});

test("方案编辑页只打开图片确认，由弹窗提交一次，父页成功后返回会话", async context => {
  mockReads(context);
  context.mock.method(assetApi, "list", async () => ({ list: [] }));
  const calls = [], pushed = [];
  context.mock.method(workbenchApi, "confirm", async (...args) => { calls.push(args); });
  setActivePinia(createPinia());
  const route = reactive({ params: { projectId: "8" }, query: { plan: "6" }, path: "/workbench/8/plan", fullPath: "/workbench/8/plan?plan=6" });
  const wrapper = { setup() {
    // 仅补轻量渲染宿主缺少的标准表单DOM属性，让真实v-model指令执行。
    const element = globalThis.HTMLElement.prototype;
    Object.defineProperty(element, "options", { configurable: true, get() { return this.children.filter(child => child.tag === "option"); } });
    Object.defineProperty(element, "value", { configurable: true, get() { return this.props.value; }, set(value) { this.props.value = value; } });
    context.after(() => { delete element.options; delete element.value; });
    provide(routeLocationKey, route); provide(routerKey, { push: async path => pushed.push(path) }); return () => h(PlanEditorPage);
  } };
  const view = await mountComponent(context, wrapper, {});
  await click(view.nodes().filter(node => node.tag === "button" && textOf(node).trim() === "确认并生成细节图片").at(-1));
  assert.equal(calls.length, 0);
  await click(view.nodes().filter(node => node.tag === "button" && textOf(node).trim() === "确认并生成细节图片").at(-1));
  assert.equal(calls.length, 1); assert.equal(calls[0][3], "IMAGES");
  assert.deepEqual(pushed, ["/workbench/8"]);
});
