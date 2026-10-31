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

test("完整媒体报价一次披露最多两轮原上限内AI修复，不增加另一层确认或长期授权",async context=>{
  mockReads(context);const calls=[];context.mock.method(workbenchApi,'confirm',async(...args)=>{calls.push(args);});
  const view=await mountComponent(context,ConfirmGenerateDialog,{open:true,planId:6,stage:'SMART'});
  assert.match(textOf(view.body),/AI最多自动修复2轮/);assert.match(textOf(view.body),/文字规划、重生成、复检和已发生费用合计不超过本次确认上限/);
  assert.match(textOf(view.body),/参考复刻内容验收失败且修复条件满足时/);
  assert.match(textOf(view.body),/设定、模型、价格变化或额度不足时暂停/);assert.equal(calls.length,0);
  assert.equal(view.nodes().filter(node=>node.tag==='input'&&node.props.type==='checkbox').length,0);
  await click(button(view,'确认费用并自动成片'));assert.equal(calls.length,1);assert.equal(calls[0][2],'2000000');
});

for (const speechMode of ['VIDEO_NATIVE', 'SILENT']) test(`独立音轨为空的${speechMode}方案按实际报价确认成片，不强制独立配音`, async context => {
  mockReads(context);
  context.mock.method(workbenchApi, 'plan', async id => {
    const value = plan(id);
    value.plan.outputKind = 'VIDEO'; value.plan.voicePlan = speechMode === 'VIDEO_NATIVE' ? '视频原生对白' : '无声过渡';
    value.audioTimeline = { segments: [] };
    value.shots[0].executionJson = JSON.stringify({ transition: 'REBUILD', speech: speechMode === 'VIDEO_NATIVE'
      ? [{ kind: 'DIALOGUE', source: 'VIDEO_NATIVE', speaker: '男友', text: '你来了', startMs: 0, endMs: 1500 }] : [], effects: [], acceptance: [] });
    return value;
  });
  const calls = [];
  context.mock.method(workbenchApi, 'confirm', async (...args) => { calls.push(args); });
  const view = await mountComponent(context, ConfirmGenerateDialog, { open: true, planId: 6, stage: 'SMART' });
  const generate = button(view, '确认费用并自动成片');
  assert.equal(generate.props.disabled, false);
  assert.doesNotMatch(textOf(view.body), /口播配音模型/);
  assert.equal(calls.length, 0);
  await click(generate);
  assert.equal(calls.length, 1);
  assert.equal(calls[0][0], 6);
  assert.equal(calls[0][2], '2000000');
});

test("独立视频确认按实际首帧与辅助图区分输入，纯文字不冒称图生视频或报价图片", async context => {
  mockReads(context);
  let withImages = true;
  workbenchApi.quote.mock.mockImplementation(async (_id, stage) => quote(stage, { units: [{ stepNo: 1, stepType: "VIDEO", shotNo: 1,
    shotId: 50, method: withImages ? "IMAGE_TO_VIDEO" : "TEXT_TO_VIDEO", inputCandidateId: null,
    inputAssetId: withImages ? 11 : null, referenceAssetIds: withImages ? [12, 13] : [] }] }));
  context.mock.method(workbenchApi, "plan", async id => {
    const value = plan(id); value.plan.outputKind = "VIDEO";
    value.firstFrameAssets = withImages ? { 50: 11 } : {};
    value.shotAssets = withImages ? { 50: [12, 13] } : {};
    value.shots[0].generationMethod = withImages ? "IMAGE_TO_VIDEO" : "TEXT_TO_VIDEO";
    return value;
  });
  const view = await mountComponent(context, ConfirmGenerateDialog, { open: true, planId: 6, stage: "DIRECT_VIDEO" });
  assert.match(textOf(view.body), /确认并生成视频/);
  assert.match(textOf(view.body), /指定首帧图 1 张/);
  assert.match(textOf(view.body), /辅助参考图 2 张/);
  assert.match(textOf(view.body), /仅调用视频模型/);
  assert.equal(view.nodes().filter(node => node.tag === "select").length, 1);
  withImages = false; view.props.value = { ...view.props.value, planId: 7 }; await settle();
  assert.match(textOf(view.body), /未指定首帧图/);
  assert.match(textOf(view.body), /未使用辅助参考图/);
  assert.match(textOf(view.body), /计划生成方式：文生视频/);
  assert.doesNotMatch(textOf(view.body), /确认图片并生成视频/);
});

test("旧单 INPUT 工坊视频按报价实际首帧展示，不能按方案旧角色误称辅助参考图", async context => {
  mockReads(context);
  workbenchApi.plan.mock.mockImplementation(async id => ({ ...plan(id), shotAssets: { 50: [11] } }));
  workbenchApi.quote.mock.mockImplementation(async (_id, stage) => quote(stage, { units: [{ stepNo: 1, stepType: "VIDEO", shotNo: 1,
    shotId: 50, method: "IMAGE_TO_VIDEO", inputCandidateId: null, inputAssetId: 11, referenceAssetIds: [] }] }));
  const view = await mountComponent(context, ConfirmGenerateDialog, { open: true, planId: 6, stage: "DIRECT_VIDEO" });
  assert.match(textOf(view.body), /指定首帧图 1 张/);
  assert.match(textOf(view.body), /未使用辅助参考图/);
  assert.doesNotMatch(textOf(view.body), /辅助参考图 1 张/);
});

test('继续原任务只读取缺失报价，固定原模型与方式，确认前不提交并保留网络重试键', async context => {
  mockReads(context); let fail = true; const calls = [], events = [];
  context.mock.method(workbenchApi, 'generationResumeQuote', async () => quote('CONTINUOUS'));
  context.mock.method(workbenchApi, 'generationResume', async (...args) => { calls.push(args); if (fail) throw new Error('连接中断'); return { id: 12 }; });
  context.mock.method(workbenchApi, 'confirm', async () => assert.fail('续跑不能重新确认整条方案'));
  const view = await mountComponent(context, ConfirmGenerateDialog, { open: true, planId: 6, stage: 'CONTINUOUS', resumeTaskId: 7, onConfirmed: () => events.push('confirmed') });
  assert.equal(workbenchApi.generationResumeQuote.mock.calls[0].arguments[0], 7);
  assert.equal(workbenchApi.quote.mock.calls.length, 0); assert.equal(modelApi.preferences.mock.calls.length, 0);
  assert.equal(view.nodes().filter(node => node.tag === 'select').length, 0);
  assert.match(textOf(view.body), /保留已交付结果/); assert.match(textOf(view.body), /本次补齐：视频片段/);
  assert.equal(calls.length, 0);
  await click(button(view, '确认费用并继续生成')); assert.match(textOf(view.body), /连接中断/);
  view.props.value = { ...view.props.value, open: false }; await settle();
  view.props.value = { ...view.props.value, open: true }; await settle(); fail = false;
  await click(button(view, '确认费用并继续生成'));
  assert.deepEqual(calls[1], calls[0]); assert.equal(calls[0][0], 7); assert.equal(calls[0][2], '2000000'); assert.deepEqual(events, ['confirmed']);
});

test('全部素材已交付时零积分重新合成仍可确认，普通空方案不因此放开', async context => {
  mockReads(context); const calls = [];
  context.mock.method(workbenchApi, 'generationResumeQuote', async () => quote('AUTO', { units: [], lines: [], totalMicro: '0' }));
  context.mock.method(workbenchApi, 'generationResume', async (...args) => calls.push(args));
  const view = await mountComponent(context, ConfirmGenerateDialog, { open: true, planId: 6, stage: 'AUTO', resumeTaskId: 7 });
  assert.match(textOf(view.body), /不调用生成模型/); assert.match(textOf(view.body), /本次预占\s*0 积分/);
  await click(button(view, '确认重新合成'));
  assert.equal(calls.length, 1); assert.equal(calls[0][2], '0');
  context.mock.method(workbenchApi, 'quote', async () => quote('AUTO', { units: [], lines: [], totalMicro: '0' }));
  view.props.value = { ...view.props.value, resumeTaskId: null }; await settle();
  assert.equal(button(view, '确认费用并自动成片').props.disabled, true);
});

test('原任务不允许继续时显示真实阻塞原因且不创建后继任务', async context => {
  mockReads(context); let writes = 0;
  context.mock.method(workbenchApi, 'generationResumeQuote', async () => quote('CONTINUOUS', { blockers: ['原视频结果正在核实，暂不能继续'] }));
  context.mock.method(workbenchApi, 'generationResume', async () => { writes++; });
  const view = await mountComponent(context, ConfirmGenerateDialog, { open: true, planId: 6, stage: 'CONTINUOUS', resumeTaskId: 7 });
  assert.match(textOf(view.body), /原视频结果正在核实/);
  assert.equal(await click(button(view, '确认费用并继续生成')), false); assert.equal(writes, 0);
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
  assert.match(textOf(view.nodes().find(node => node.tag === "footer")), /还差 1\.5 积分/);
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

test("流程弹窗说明单次确认自动成片，不建立长期自动付费配置", async context => {
  let writes = 0;
  context.mock.method(workbenchApi, "saveRepeatConfig", async () => { writes++; });
  const view = await mountComponent(context, RepeatConfigDialog, { open: true, project: { title: "当前项目" }, creator: null, ruleName: null, assetNames: [] });
  assert.equal(view.nodes().filter(node => node.props.role === "switch" || node.tag === "input").length, 0);
  assert.match(textOf(view.body), /说出创作想法/); assert.match(textOf(view.body), /先审阅，再确认模型与费用/); assert.match(textOf(view.body), /自动生成并拼接/);
  assert.equal(button(view, "保存配置"), undefined); assert.equal(writes, 0);
});

test("方案编辑页默认打开连续成片确认，由弹窗提交一次，父页成功后返回会话", async context => {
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
  await click(button(view, "生成完整视频"));
  assert.equal(calls.length, 0);
  await click(button(view, "确认费用并自动成片"));
  assert.equal(calls.length, 1); assert.equal(calls[0][3], "SMART");
  assert.deepEqual(pushed, ["/workbench/8"]);
});

const automaticQuote = (stage, price = "7000000") => quote(stage, { totalMicro: price,
  lines: [
    { kind: "IMAGE", modelId: 10, modelName: "首帧图片模型", unitPriceMicro: "1000000", units: stage === "CONTINUOUS" ? 1 : 2, subtotalMicro: "1000000", isDev: false },
    { kind: "VIDEO", modelId: 20, modelName: "分段视频模型", unitPriceMicro: "3000000", units: 2, subtotalMicro: "6000000", isDev: false },
  ], units: [
    { stepNo: 1, stepType: "IMAGE", shotNo: 1, shotId: 50, method: "TEXT_TO_IMAGE", inputCandidateId: null },
    { stepNo: 2, stepType: "VIDEO", shotNo: 1, shotId: 50, method: "IMAGE_TO_VIDEO", inputCandidateId: null },
    { stepNo: 3, stepType: "VIDEO", shotNo: 2, shotId: 51, method: "IMAGE_TO_VIDEO", inputCandidateId: null },
  ] });
const flowButton = (view, name) => view.nodes().find(node => node.tag === "button" && textOf(node).startsWith(name));

test("连续成片一次展示图片和视频完整报价，显式传两种模型、空人工首帧选择和完整费用", async context => {
  mockReads(context);
  context.mock.method(workbenchApi, "quote", async (_id, stage) => automaticQuote(stage));
  const calls = [];
  context.mock.method(workbenchApi, "confirm", async (...args) => { calls.push(args); });
  const view = await mountComponent(context, ConfirmGenerateDialog, { open: true, planId: 6, stage: "CONTINUOUS" });
  assert.match(textOf(view.body), /同场景动作使用前段末帧续接/);
  assert.match(textOf(view.body), /新增素材或场景、机位变化时重建首帧/);
  assert.match(textOf(view.body), /首帧图片模型/); assert.match(textOf(view.body), /分段视频模型/);
  assert.equal(view.nodes().filter(node => node.tag === "select").length, 2);
  assert.equal(flowButton(view, "连续续接").props["aria-pressed"], true);
  assert.equal(calls.length, 0);
  await click(button(view, "确认费用并自动成片"));
  assert.equal(calls.length, 1); assert.equal(calls[0][2], "7000000"); assert.equal(calls[0][3], "CONTINUOUS");
  assert.deepEqual(calls[0][4], []); assert.deepEqual(calls[0][5], { imageModelId: 10, videoModelId: 20 });
});

test("切换独立分镜先重新报价，提交使用新模式和新费用；可主动选择逐步审核", async context => {
  mockReads(context);
  let release;
  context.mock.method(workbenchApi, "quote", async (_id, stage) => stage === "AUTO"
    ? new Promise(resolve => { release = () => resolve(automaticQuote(stage, "8000000")); }) : stage === "IMAGES" ? quote(stage) : automaticQuote(stage));
  const calls = [];
  context.mock.method(workbenchApi, "confirm", async (...args) => { calls.push(args); });
  const view = await mountComponent(context, ConfirmGenerateDialog, { open: true, planId: 6, stage: "CONTINUOUS" });
  const footer = () => view.nodes().find(node => node.tag === "footer");
  assert.match(textOf(footer()), /本次预占\s*7 积分/);
  assert.match(textOf(footer()), /可用 9 积分/);
  assert.ok(footer().contains(button(view, "确认费用并自动成片")));
  await click(flowButton(view, "独立分镜"));
  assert.equal(button(view, "确认费用并自动成片").props.disabled, true);
  assert.match(textOf(footer()), /正在更新报价/);
  assert.doesNotMatch(textOf(footer()), /7 积分/);
  release(); await settle();
  assert.match(textOf(footer()), /本次预占\s*8 积分/);
  assert.match(textOf(view.body), /为每个镜头生成首帧图片和视频/);
  await click(button(view, "确认费用并自动成片"));
  assert.equal(calls[0][3], "AUTO"); assert.equal(calls[0][2], "8000000");
  await click(flowButton(view, "逐步审核"));
  assert.match(textOf(view.body), /本次只生成细节图片/);
  assert.equal(view.nodes().filter(node => node.tag === "select").length, 1);
});

test("自动成片未知提交结果锁定模式与模型，重开重试仍复用原报价和幂等键", async context => {
  mockReads(context);
  context.mock.method(workbenchApi, "quote", async (_id, stage) => automaticQuote(stage));
  const calls = [];
  context.mock.method(workbenchApi, "confirm", async (...args) => { calls.push(args); if (calls.length === 1) throw new Error("提交连接中断"); });
  const view = await mountComponent(context, ConfirmGenerateDialog, { open: true, planId: 6, stage: "CONTINUOUS" });
  await click(flowButton(view, "独立分镜"));
  await click(button(view, "确认费用并自动成片"));
  await click(flowButton(view, "连续续接"));
  assert.equal(flowButton(view, "独立分镜").props["aria-pressed"], true);
  assert.equal(view.nodes().find(node => node.tag === "fieldset").props.disabled, true);
  assert.ok(view.nodes().filter(node => node.tag === "select").every(node => node.props.disabled));
  view.props.value = { ...view.props.value, open: false }; await settle();
  view.props.value = { ...view.props.value, open: true }; await settle();
  await click(button(view, "确认费用并自动成片"));
  assert.deepEqual(calls[1], calls[0]);
});

test("独立宣传图片仍只生成图片，不显示自动视频方式", async context => {
  mockReads(context);
  context.mock.method(workbenchApi, "plan", async id => ({ ...plan(id), plan: { ...plan(id).plan, outputKind: "POSTER" } }));
  const calls = [];
  context.mock.method(workbenchApi, "confirm", async (...args) => { calls.push(args); });
  const view = await mountComponent(context, ConfirmGenerateDialog, { open: true, planId: 6, stage: "IMAGES" });
  assert.equal(flowButton(view, "连续续接"), undefined);
  await click(button(view, "确认费用并生成图片"));
  assert.equal(calls[0][3], "IMAGES");
});

test("自动成片切换视频模型后刷新全案报价，确认固定新视频模型且保留图片模型", async context => {
  mockReads(context);
  let videoModelId = 20;
  context.mock.method(modelApi, "preferences", async () => [
    { kind: "IMAGE", selectedModelId: 10, options: [{ id: 10, displayName: "首帧图片模型", priceReady: true }] },
    { kind: "VIDEO", selectedModelId: videoModelId, options: [20, 21].map(id => ({ id, displayName: `视频模型${id}`, priceReady: true })) },
  ]);
  context.mock.method(modelApi, "update", async (kind, id) => { assert.equal(kind, "VIDEO"); videoModelId = id; });
  context.mock.method(workbenchApi, "quote", async (_id, stage) => {
    const result = automaticQuote(stage, videoModelId === 20 ? "7000000" : "8000000");
    result.lines[1].modelId = videoModelId;
    return result;
  });
  const calls = [];
  context.mock.method(workbenchApi, "confirm", async (...args) => { calls.push(args); });
  const view = await mountComponent(context, ConfirmGenerateDialog, { open: true, planId: 6, stage: "CONTINUOUS" });
  await view.nodes().filter(node => node.tag === "select")[1].props.onChange({ target: { value: "21" } });
  await settle();
  assert.equal(workbenchApi.quote.mock.calls.length, 2);
  assert.equal(view.nodes().filter(node => node.tag === "select")[0].props.value, 10);
  assert.equal(view.nodes().filter(node => node.tag === "select")[1].props.value, 21);
  await click(button(view, "确认费用并自动成片"));
  assert.equal(calls[0][2], "8000000");
  assert.deepEqual(calls[0][5], { imageModelId: 10, videoModelId: 21 });
});
