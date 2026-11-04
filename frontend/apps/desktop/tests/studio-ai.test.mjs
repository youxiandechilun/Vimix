import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { defineComponent, h, ref } from "vue";
import { componentServer, mountComponent, click, textOf, settle } from "./helpers/component-host.mjs";
const server = await componentServer(resolve(import.meta.dirname, ".."), { hoistStatic: false });
after(() => server.close());
const { useStudioAi } = await server.ssrLoadModule("/src/composables/use-studio-ai.ts");
const StudioAiPanel = (await server.ssrLoadModule("/src/components/studio/StudioAiPanel.vue")).default;
const StudioTaskProgress = (await server.ssrLoadModule("/src/components/studio/StudioTaskProgress.vue")).default;
const CastStudio = (await server.ssrLoadModule("/src/components/studio/CastStudio.vue")).default;
const { modelApi } = await server.ssrLoadModule("/src/api/modules.ts");
const { ApiError } = await server.ssrLoadModule("/src/api/http.ts");
const {prepareStudioAiApplication,recoveredStudioAiValidationJob,appliedStudioAiStoryboardMatches}=await server.ssrLoadModule("/src/creation/studio-ai-result.ts");
const { emptyStudio } = await server.ssrLoadModule("/src/creation/studio-document.ts");
const { parseScreenplay, buildStoryboards } = await server.ssrLoadModule("/src/creation/algorithms.ts");
const button = (view, label) => view.nodes().find(node => node.tag === "button" && textOf(node).trim() === label);
const labelled = (view, label) => view.nodes().find(node => node.props["aria-label"] === label);
const flush = async () => { for (let i = 0; i < 5; i++) await settle(); };
const deferred = () => { let resolve; const promise = new Promise(yes => { resolve = yes; }); return { promise, resolve }; };
const script = "场景：咖啡店\n林夏：我们出发。";
const model = (id, extra = {}) => ({ id, kind: "TEXT", displayName: "文字模型" + id, isDev: false, priceReady: true, priceVersionId: 7, reasoningEfforts: ["medium", "high"], ...extra });
const quote = input => ({ ...input, modelName: "文字模型" + input.textModelId, priceVersionId: 7, rateUncachedInput: 2, rateOutput: 8, rateCacheRead: .5, rateCacheWrite: 2.5, isDev: false });
const job = (request, extra = {}) => ({ taskId: 90, projectId: 8, operation: request.operation, sourceRevision: request.expectedRevision, sourceScript: script, status: "RUNNING", textModelId: request.textModelId, priceVersionId: request.priceVersionId, isDev: false, result: null, errorCode: null, errorMessage: null, createdAt: "2026-10-27T12:00:00Z", updatedAt: "2026-10-27T12:00:00Z", clientRequestId: request.clientRequestId, ...extra });
const assetResult = { assets: [{ kind: "character", name: "林夏", description: "短发青年", sourceText: "林夏" }], warnings: [] };
const until = async condition => { for (let i = 0; i < 100 && !condition(); i++) await new Promise(resolve => setTimeout(resolve, 2)); assert.ok(condition()); };
const screenplayBrief = () => ({idea:"两个人在深夜车站归还一把伞",characterCount:2,sceneCount:1,durationSeconds:60,genre:"温暖",characters:"",scenes:"车站",props:"雨伞",dialogueStyle:"自然简短"});

async function setup(context, overrides = {}) {
  const previous = Object.getOwnPropertyDescriptor(globalThis, "localStorage"), storage = new Map([["vimix.token", "studio-ai-test"]]);
  for (const [key, value] of overrides.initialStorage || []) storage.set(key, value);
  Object.defineProperty(globalThis, "localStorage", { configurable: true, value: { getItem: key => storage.get(key) ?? null, setItem: (key, value) => storage.set(key, value), removeItem: key => storage.delete(key) } });
  context.after(() => { if (previous) Object.defineProperty(globalThis, "localStorage", previous); else delete globalThis.localStorage; });
  context.mock.method(modelApi, "preferences", async () => [{ kind: "TEXT", selectedModelId: 3, reasoningEffort: "medium", options: [model(1, { isDev: true }), model(2, { priceReady: false }), model(3), model(4)] }]);
  const ownerId = ref(101), projectId = ref(8), revision = ref(3), parsed = parseScreenplay(script);
  const document = ref({ ...emptyStudio(), script, analysedScript: script, beats: parsed.beats, assets: [{ id: "old", kind: "prop", name: "用户杯子", description: "原设定", assetId: 18, imageUrl: "/user.png" }] });
  const calls = { quote: [], run: [], get: [], recent: [], save: 0, apply: [] };
  const transport = {
    async quote(id, input, signal) { calls.quote.push({ id, input: structuredClone(input), signal }); return overrides.quote ? overrides.quote(id, input, signal, calls) : quote(input); },
    async run(id, input, signal) { calls.run.push({ id, input: structuredClone(input), signal }); return overrides.run ? overrides.run(id, input, signal, calls) : job(input); },
    async get(id, taskId, signal) { calls.get.push({ id, taskId, signal }); return overrides.get ? overrides.get(id, taskId, signal, calls) : job(calls.run.at(-1).input); },
    async recent(id, signal) { calls.recent.push({ id, signal }); return overrides.recent ? overrides.recent(id, signal, calls) : []; },
  };
  let ai;
  const Harness = defineComponent({ setup() {
    ai = useStudioAi({ ownerId, projectId, revision, document, transport, pollIntervalMs: overrides.pollIntervalMs ?? 0, ...overrides.options,
      save: async () => { calls.save++; if (overrides.save) return overrides.save({ revision, document }); revision.value++; return true; },
      apply: async (application, task) => { calls.apply.push({ application, task }); if (overrides.apply) await overrides.apply(application, task); },
    });
    return () => overrides.withProgress?h("div",[h(StudioTaskProgress,{ai,pipelineRunning:false,pipelineStatus:"",flowStatus:"",activity:[{id:"setting",kind:"scene",name:"已完成设定",description:"保留的场景",state:"DONE"}]}),h(StudioAiPanel,{controller:ai})]):h(StudioAiPanel, { controller: ai });
  } });
  const view = await mountComponent(context, Harness, {});
  return { view, ai, ownerId, projectId, revision, document, calls, storage };
}

test("实际模式为缺失私有服务提供已授权兼容分镜入口，打开本身不生成或收费", async context => {
  const state = await setup(context, { options: { originalWorkflowOnly: true, preferOriginalAssets: true } });
  for (const template of ["短剧专用15秒分镜", "短剧专用30秒分镜", "智能导演分镜"]) {
    state.document.value.settings.inference = { template, preferredDuration: 15 };
    for (const operation of ["STORYBOARD", "STORYBOARD_REGENERATE", "STORYBOARD_SPLIT", "STORYBOARD_DETAIL", "STORYBOARD_REFINE"]) {
      await state.ai.show(operation, []);
      assert.equal(state.ai.operation.value,operation);
      assert.equal(state.ai.canStart.value, true);
      assert.equal(state.ai.canQuote.value, true);
      assert.equal(state.ai.unavailableOperation.value,false);
      assert.equal(state.ai.error.value,"");
    }
  }
  assert.equal(state.calls.quote.length, 15);
  assert.equal(state.calls.run.length, 0);
  assert.equal(state.calls.save, 0);
  await state.ai.show("ASSETS");
  assert.equal(state.ai.operation.value, "ORIGINAL_ASSETS");
  assert.equal(state.ai.canStart.value, true);
  assert.equal(state.calls.quote.length, 16);
});

test("严格模式仍恢复此前已发送的未知通用请求，保持原body和key", async context => {
  const first = { operation: "STORYBOARD", textModelId: 3, reasoningEffort: "medium", maxPoints: 50,
    expectedRevision: 4, clientRequestId: "previous_unknown_request", priceVersionId: 7 };
  // Existing funding must be verified using its own operation/body/key, even
  // when the user opens a different compatible operation or native template.
  const restored = await setup(context, { initialStorage: [["vimix.studio.ai.v1:101:8", JSON.stringify({ request: first, quote: quote(first), sourceScript: script })]], options: { originalWorkflowOnly: true },
    run: async (_id, input) => job(input) });
  await restored.ai.show("STORYBOARD_DETAIL"); await restored.ai.recover();
  assert.equal(restored.ai.unavailableOperation.value, false);
  assert.equal(restored.ai.canQuote.value, false);
  assert.equal(restored.calls.run.length, 1);
  assert.deepEqual(restored.calls.run[0].input, first);
  assert.equal(restored.calls.quote.length, 0);
});

test("AI窗口不展示报价步骤，模型与积分上限变更后点击开始直接提交", async context => {
  const state = await setup(context, { run: async (id, input) => job(input, { status: "SUCCEEDED", result: assetResult }) });
  const { ai, view, calls, document } = state;
  const before = JSON.stringify(document.value);
  await ai.show("ASSETS"); await flush();
  assert.deepEqual(ai.models.value.map(model => model.id), [3, 4]); assert.equal(ai.modelId.value, 3);
  assert.equal(ai.reasoningEffort.value, "medium"); assert.equal(calls.run.length, 0); assert.equal(calls.save, 0);
  assert.doesNotMatch(textOf(view.host), /价格版本|百万 Token|获取当前报价|这是最多可使用的积分/);
  ai.setMaxPoints(0); await settle(); assert.equal(ai.canConfirm.value, false); await ai.confirm(); assert.equal(calls.run.length, 0);
  ai.setMaxPoints(25); ai.selectModel(4); await flush();
  assert.equal(ai.quote.value, null); assert.equal(ai.canStart.value, true);
  await click(button(view, "开始识别")); await flush();
  assert.equal(calls.run.length, 1); assert.equal(calls.run[0].input.expectedRevision, 4);
  assert.equal(calls.run[0].input.maxPoints, 25); assert.equal(calls.run[0].input.priceVersionId, 7); assert.equal(calls.run[0].input.textModelId, 4);
  assert.equal(calls.apply.length, 0); assert.equal(JSON.stringify(document.value), before);
  assert.match(textOf(view.host), /结果已就绪，等待应用/);
  await click(button(view, "应用到当前草稿")); await flush();
  assert.equal(calls.apply.length, 1); assert.equal(calls.apply[0].application.assets.some(asset => asset.id === "old" && asset.assetId === 18), true);
  assert.equal(JSON.stringify(document.value), before); // Only the caller's explicit apply callback may write its document.
  assert.equal(await ai.applyResult(), false); assert.equal(calls.apply.length, 1);
});

test("报价参数变化立即失效，保存期间编辑剧本不得按旧报价提交", async context => {
  const gate = deferred();
  const { ai, document, calls, revision } = await setup(context, { save: async () => gate.promise });
  await ai.show("ASSETS"); ai.selectModel(4); assert.equal(ai.quote.value, null); assert.equal(ai.canConfirm.value, false);
  await ai.refreshQuote(); const confirming = ai.confirm(); await settle();
  document.value.script += "新动作"; revision.value++; gate.resolve(true); await confirming;
  assert.equal(calls.run.length, 0); assert.match(ai.error.value, /保存期间剧本或报价已变化/);
});

test("网络未知提交先核实列表，再以同一请求标识和原完整参数恢复，不另授权", async context => {
  const { ai, calls, storage } = await setup(context, { run: async (id, input, signal, calls) => {
    if (calls.run.length === 1) throw new ApiError("NETWORK", "断线", 0, null, "");
    return job(input);
  } });
  await ai.show("ASSETS"); await ai.confirm();
  assert.equal(ai.uncertain.value, true); assert.equal(calls.run.length, 1);
  const first = structuredClone(calls.run[0].input);
  const saved = JSON.parse(storage.get("vimix.studio.ai.v1:101:8")); assert.equal(saved.request.clientRequestId, first.clientRequestId);
  ai.setMaxPoints(500); ai.selectModel(4); assert.equal(ai.maxPoints.value, first.maxPoints); assert.equal(ai.modelId.value, first.textModelId);
  const recentCount = calls.recent.length;
  await ai.recover();
  assert.equal(calls.recent.length, recentCount + 1); assert.deepEqual(calls.run[1].input, first);
  assert.equal(calls.save, 1); assert.equal(ai.activeJob.value.taskId, 90); assert.equal(ai.uncertain.value, false);
  await ai.recover(); assert.equal(calls.run.length, 2); assert.equal(calls.get.length, 1);
});

test("重新打开按列表的clientRequestId恢复原任务，不把同版本其他任务冒充本次请求", async context => {
  const { ai, calls } = await setup(context, { run: async () => { throw new ApiError("NETWORK", "断线", 0, null, ""); },
    recent: async (id, signal, calls) => calls.run.length ? [job(calls.run[0].input, { taskId: 88, clientRequestId: "another_request" }), job(calls.run[0].input)] : [] });
  await ai.show("ASSETS"); await ai.confirm(); ai.close();
  await ai.show("STORYBOARD");
  assert.equal(ai.operation.value, "ASSETS"); assert.equal(ai.activeJob.value.taskId, 90);
  assert.equal(calls.run.length, 1); assert.equal(ai.uncertain.value, false);
});

test("不同原文的成功结果只展示待核实信息，不调用应用回调或覆盖草稿", async context => {
  const { ai, document, calls, view } = await setup(context, { run: async (id, input) => job(input, { status: "SUCCEEDED", result: assetResult }) });
  await ai.show("ASSETS"); await ai.confirm(); document.value.script += "\n用户新写的动作"; await flush();
  assert.equal(ai.canApply.value, false); assert.equal(ai.application.value, null); assert.match(ai.resultError.value, /原文不同/);
  assert.ok(labelled(view, "AI任务原文快照")); assert.equal(await ai.applyResult(), false); assert.equal(calls.apply.length, 0);
});

test("账号项目切换取消报价与任务读取，迟到响应不得进入新草稿", async context => {
  const quoteGate = deferred(), getGate = deferred(); let delayed = true;
  const state = await setup(context, { quote: async (id, input) => delayed ? quoteGate.promise : quote(input), get: async () => getGate.promise });
  const loading = state.ai.show("ASSETS"); await flush(); assert.equal(state.calls.quote.length, 1);
  state.projectId.value = 9; await flush(); assert.equal(state.calls.quote[0].signal.aborted, true);
  quoteGate.resolve(quote(state.calls.quote[0].input)); await loading;
  assert.equal(state.ai.quote.value, null); assert.equal(state.ai.open.value, false);
  state.projectId.value = 8; await flush(); delayed = false;
  await state.ai.show("ASSETS"); await state.ai.confirm();
  const reading = state.ai.resume(90); await settle(); state.ownerId.value = 202; await flush();
  assert.equal(state.calls.get[0].signal.aborted, true);
  getGate.resolve(job(state.calls.run[0].input, { status: "SUCCEEDED", result: assetResult })); await reading;
  assert.equal(state.ai.activeJob.value, null); assert.equal(state.ai.application.value, null); assert.equal(state.calls.apply.length, 0);
});

test("恢复期间切项目后不重放旧请求，也不以新项目上下文提交", async context => {
  const gate = deferred(); let blockHistory = false;
  const { ai, calls, projectId } = await setup(context, {
    run: async () => { throw new ApiError("NETWORK", "断线", 0, null, ""); },
    recent: async () => blockHistory ? gate.promise : [],
  });
  await ai.show("ASSETS"); await ai.confirm(); blockHistory = true;
  const recovering = ai.recover(); await settle(); projectId.value = 9; await flush(); gate.resolve([]); await recovering;
  assert.equal(calls.run.length, 1); assert.equal(calls.run[0].id, 8); assert.equal(ai.open.value, false);
});

test("无法读取的请求记录保留且阻止新提交，已知业务拒绝不会伪装成未知扣费", async context => {
  const state = await setup(context, { run: async () => { throw new ApiError("AUTHORIZATION_CHANGED", "价格已变化", 409, null, ""); } });
  state.storage.set("vimix.studio.ai.v1:101:8", "broken receipt");
  await state.ai.show("ASSETS"); assert.equal(state.ai.receiptBlocked.value, true); assert.equal(state.ai.canConfirm.value, false);
  assert.equal(state.storage.get("vimix.studio.ai.v1:101:8"), "broken receipt");
  state.storage.delete("vimix.studio.ai.v1:101:8"); await state.ai.show("ASSETS"); await state.ai.confirm();
  assert.equal(state.ai.uncertain.value, false); assert.match(state.ai.error.value, /价格已变化/);
  assert.equal(state.storage.has("vimix.studio.ai.v1:101:8"), false); assert.equal(state.ai.quote.value, null);
});

test("没有有效默认模型时保持未选择，不自动改用第一个可用模型", async context => {
  const state = await setup(context);
  modelApi.preferences.mock.mockImplementation(async () => [{ kind: "TEXT", selectedModelId: 1, reasoningEffort: "high", options: [model(1, { isDev: true }), model(3)] }]);
  await state.ai.show("ASSETS");
  assert.equal(state.ai.modelId.value, null); assert.equal(state.ai.canConfirm.value, false); assert.equal(state.calls.quote.length, 0);
  state.ai.selectModel(3); await state.ai.refreshQuote(); assert.equal(state.ai.canConfirm.value, true);
});

test("进行中任务自动轮询为待应用结果，完成后不自动改稿或再提交", async context => {
  const gate = deferred();
  const state = await setup(context, { pollIntervalMs: 5, get: async (id, taskId, signal, calls) => { await gate.promise; return job(calls.run[0].input, { status: "SUCCEEDED", result: assetResult }); } });
  await state.ai.show("ASSETS"); await state.ai.confirm();
  await flush();
  assert.match(textOf(state.view.host), /已等待 .*正在处理/);
  gate.resolve();
  for (let attempt = 0; attempt < 50 && state.ai.activeJob.value?.status !== "SUCCEEDED"; attempt++) await new Promise(resolve => setTimeout(resolve, 2));
  await flush();
  assert.equal(state.ai.activeJob.value.status, "SUCCEEDED"); assert.ok(state.calls.get.length >= 1);
  assert.equal(state.calls.run.length, 1); assert.equal(state.calls.apply.length, 0); assert.equal(state.ai.canApply.value, true);
  assert.match(textOf(state.view.host), /结果已就绪，等待应用/);
});

test("返回其他请求任务不能认领已授权请求或清除恢复记录", async context => {
  const state = await setup(context, { run: async (id, input) => job(input, { clientRequestId: "different_request", status: "SUCCEEDED", result: assetResult }) });
  await state.ai.show("ASSETS"); await state.ai.confirm();
  assert.equal(state.ai.activeJob.value, null); assert.equal(state.ai.canApply.value, false); assert.equal(state.ai.uncertain.value, true);
  const receipt = JSON.parse(state.storage.get("vimix.studio.ai.v1:101:8"));
  assert.equal(receipt.request.clientRequestId, state.calls.run[0].input.clientRequestId);
  assert.equal(state.calls.apply.length, 0);
});

test("价格未完整返回时阻止确认，不以零价或估计值代替实际费率", async context => {
  const state = await setup(context, { quote: async (id, input) => ({ ...quote(input), rateOutput: null }) });
  await state.ai.show("ASSETS");
  assert.equal(state.ai.quote.value, null); assert.equal(state.ai.canConfirm.value, false);
  assert.match(state.ai.error.value, /价格未完整配置/); await state.ai.confirm(); assert.equal(state.calls.run.length, 0);
});

test("一键开始在后台读取参数期间锁住重复点击、模型、预算与关闭", async context => {
  const gate = deferred(); let delayed = false;
  const state = await setup(context, { quote: async (_id, input) => delayed ? gate.promise : quote(input) });
  await state.ai.show("ASSETS"); state.ai.setMaxPoints(30); delayed = true;
  const starting = state.ai.start(); await flush();
  assert.equal(state.ai.launching.value, true); assert.equal(state.ai.canStart.value, false);
  assert.equal(labelled(state.view, "AI创作文字模型").props.disabled, true);
  assert.equal(labelled(state.view, "AI创作授权上限").props.disabled, true);
  state.ai.selectModel(4); state.ai.setMaxPoints(500); state.ai.close();
  assert.equal(state.ai.modelId.value, 3); assert.equal(state.ai.maxPoints.value, 30); assert.equal(state.ai.open.value, true);
  await state.ai.start(); assert.equal(state.calls.quote.length, 2); assert.equal(state.calls.run.length, 0);
  gate.resolve(quote(state.calls.quote.at(-1).input)); await starting;
  assert.equal(state.calls.run.length, 1); assert.equal(state.calls.run[0].input.maxPoints, 30);
  assert.equal(state.ai.launching.value, false);
});

test("一键开始读取参数期间草稿发生变化，不提交旧输入", async context => {
  const gate = deferred(); let delayed = false;
  const state = await setup(context, { quote: async (_id, input) => delayed ? gate.promise : quote(input) });
  await state.ai.show("ASSETS"); state.ai.setMaxPoints(30); delayed = true;
  const starting = state.ai.start(); await flush();
  state.document.value.assets[0].description = "已更新设定";
  gate.resolve(quote(state.calls.quote.at(-1).input)); await starting;
  assert.equal(state.calls.run.length, 0); assert.equal(state.calls.save, 0);
  assert.match(state.ai.error.value, /内容或模型已变化/);
});

test("一键开始读取参数期间账号切换，迟到参数不能发起旧项目请求", async context => {
  const gate = deferred(); let delayed = false;
  const state = await setup(context, { quote: async (_id, input) => delayed ? gate.promise : quote(input) });
  await state.ai.show("STORYBOARD"); state.ai.setMaxPoints(30); delayed = true;
  const starting = state.ai.start(); await flush();
  const request = state.calls.quote.at(-1); state.ownerId.value = 202; await flush();
  assert.equal(request.signal.aborted, true);
  gate.resolve(quote(request.input)); await starting;
  assert.equal(state.calls.run.length, 0); assert.equal(state.calls.save, 0);
  assert.equal(state.ai.open.value, false); assert.equal(state.ai.launching.value, false);
});

test("AI分镜按钮直接启动且结果仍由用户应用", async context => {
  const state = await setup(context);
  await state.ai.show("STORYBOARD"); await flush();
  assert.ok(button(state.view, "生成分镜")); assert.equal(state.calls.run.length, 0);
  await click(button(state.view, "生成分镜")); await flush();
  assert.equal(state.calls.run.length, 1); assert.equal(state.calls.run[0].input.operation, "STORYBOARD");
  assert.equal(state.calls.apply.length, 0);
});

test("单项AI优化使用选中设定直接提交，结果预览后才应用", async context => {
  const target = { id: "old", kind: "prop", name: "用户杯子", description: "原设定" };
  const state = await setup(context, { run: async (_id, input) => job(input, { targetAsset: target, status: "SUCCEEDED", result: { assetDescription: { ...target, description: "杯子的静态外形" } } }) });
  await state.ai.show("ASSET_DESCRIPTION", "old"); await flush();
  assert.equal(state.calls.run.length, 0); assert.ok(button(state.view, "优化描述"));
  await click(button(state.view, "优化描述")); await flush();
  assert.equal(state.calls.run.length, 1); assert.equal(state.calls.run[0].input.targetAssetId, "old");
  assert.equal(state.calls.run[0].input.operation, "ASSET_DESCRIPTION"); assert.equal(state.calls.apply.length, 0);
  assert.equal(labelled(state.view, "优化后的描述").props.value, "杯子的静态外形");
  assert.equal(state.document.value.assets[0].description, "原设定");
  await state.ai.applyResult(); assert.equal(state.calls.apply.length, 1);
  assert.equal(state.calls.apply[0].application.assets[0].assetId, 18);
});

test("角色场景物品均有AI优化入口，本地整理仍独立且不自动生成图片", async context => {
  const assets = ["character", "scene", "prop"].map((kind, index) => ({ id: String(index), kind, name: "设定" + index, description: "原描述" }));
  const optimized = [], updated = [], generated = [];
  const view = await mountComponent(context, CastStudio, { modelValue: assets, visualStyle: "水彩", identificationEnabled: true,
    "onOptimize-description": asset => optimized.push(asset), "onUpdate:modelValue": value => updated.push(value), onGenerate: asset => generated.push(asset) });
  for (const [index, category] of ["角色", "场景", "物品"].entries()) {
    const categoryButton = view.nodes().find(node => node.tag === "button" && /^asset-categories$/.test(String(node.parent?.props?.class || "")) && textOf(node).startsWith(category));
    // The category button includes its count; identify it through the visible label.
    await click(categoryButton || view.nodes().find(node => node.tag === "button" && textOf(node).replace(/\s/g, "") === category + "1"));
    await click(button(view, "AI优化描述")); assert.equal(optimized.at(-1).id, String(index));
    assert.ok(button(view, "本地整理描述"));
  }
  assert.deepEqual(updated, []); assert.deepEqual(generated, []);
});

test("AI优化提交前目标改动被阻止，未知提交只重放包含原目标的授权", async context => {
  const target = { id: "old", kind: "prop", name: "用户杯子", description: "原设定" };
  const state = await setup(context, { run: async (_id, input, _signal, calls) => {
    if (calls.run.length === 1) throw new ApiError("NETWORK", "网络中断", 0, null, "");
    return job(input, { targetAsset: target });
  } });
  await state.ai.show("ASSET_DESCRIPTION", "old"); state.document.value.assets[0].description = "编辑期间变化";
  await state.ai.start(); assert.equal(state.calls.run.length, 0); assert.match(state.ai.error.value, /目标设定已变化/);
  state.document.value.assets[0].description = "原设定"; await state.ai.start();
  assert.equal(state.ai.uncertain.value, true); const original = structuredClone(state.calls.run[0].input);
  state.document.value.assets[0].description = "响应不明后继续编辑";
  await state.ai.recover(); assert.deepEqual(state.calls.run[1].input, original);
  assert.equal(state.calls.save, 1); assert.equal(state.calls.quote.length, 1);
});

for (const status of [408, 425, 429]) test(`一键开始遇到HTTP ${status}保留原请求，核实只重放固定授权`, async context => {
  const state = await setup(context, { run: async (_id, input, _signal, calls) => {
    if (calls.run.length === 1) throw new ApiError("HTTP_ERROR", "响应暂未确认", status, null, "");
    return job(input);
  } });
  await state.ai.show("ASSETS"); await state.ai.start();
  assert.equal(state.ai.uncertain.value, true);
  const first = structuredClone(state.calls.run[0].input);
  assert.deepEqual(JSON.parse(state.storage.get("vimix.studio.ai.v1:101:8")).request, first);
  await state.ai.recover();
  assert.deepEqual(state.calls.run[1].input, first);
  assert.equal(state.calls.quote.length, 1); assert.equal(state.calls.save, 1);
});

function twoShotFixture(state) {
  const original = buildStoryboards(state.document.value.beats, { targetDurationSeconds: 5 })[0], beat = state.document.value.beats[0];
  state.document.value.storyboardSourceScript = state.document.value.script;
  state.document.value.shots = [[0, 2], [2, beat.text.length]].map(([start, end], index) => ({ ...original,
    id: index === 0 ? "first-shot" : "second-shot", order: index + 1, durationSeconds: 3, title: "原镜头" + (index + 1), transition: "rebuild",
    prompt: "用户手写要求" + (index + 1), linkedAssetIds: ["old"], excludedAssetIds: [],
    timeline: [{ ...original.timeline[0], sourceStart: start, sourceEnd: end, startSeconds: 0, endSeconds: 3, dialogue: beat.text.slice(start, end) }],
    dialogue: `${beat.speaker}：${beat.text.slice(start, end)}`,
  }));
  return state.document.value.shots;
}
const frozenShots = state => JSON.parse(JSON.stringify(state.document.value.shots));
const refinedResult = shots => ({ shots: shots.map(shot => ({ id: shot.id, title: shot.title, scene: shot.sceneName,
  visual: "细化后的画面与动作", durationSeconds: shot.durationSeconds, characters: shot.characters, startState: shot.startState, endState: shot.endState,
  transition: "rebuild", camera: "缓慢推近", sources: shot.timeline.map(beat => ({ beatId: beat.sourceBeatId, start: beat.sourceStart,
    end: beat.sourceEnd, startSeconds: beat.startSeconds, endSeconds: beat.endSeconds })) })), warnings: [] });

test("AI补全入口展示新增和修正预览，应用保持原图和辅助参考且打开本身不启动", async context => {
  let state;
  state = await setup(context, { run: async (_id, input) => job(input, { status: "SUCCEEDED", sourceAssets: JSON.parse(JSON.stringify(state.document.value.assets)), result: {
    additions: [{ kind: "character", name: "林夏", description: "原文人物的静态描述", sourceQuote: "林夏：我们出发。", sourceText: "林夏：我们出发。" }],
    corrections: [{ id: "old", kind: "prop", name: "用户杯子", originalDescription: "原设定", description: "补全的物品描述", sourceQuote: "林夏：我们出发。" }],
    coverage: [{ sourceId: 1, assets: [] }, { sourceId: 2, assets: [{ kind: "character", name: "林夏" }] }],
    propChecks: [{ id: "old", name: "用户杯子", fitsAllUses: true, uses: [], changeNames: [] }], warnings: [],
  } }) });
  state.document.value.assets[0].referenceAssetIds = [31]; state.document.value.assets[0].referenceImages = ["/user-ref.png"];
  const before = JSON.stringify(state.document.value);
  await state.ai.show("ASSET_AUDIT"); await flush();
  assert.ok(button(state.view, "开始补全")); assert.equal(state.calls.run.length, 0);
  await click(button(state.view, "开始补全")); await flush();
  assert.equal(state.calls.run.length, 1); assert.equal(state.calls.run[0].input.operation, "ASSET_AUDIT");
  assert.equal(state.ai.canApply.value, true); assert.equal(state.calls.apply.length, 0);
  assert.match(textOf(state.view.host), /新增 1 个设定，补充 1 个已有设定/);
  assert.equal(await state.ai.applyResult(), true); assert.equal(state.calls.apply.length, 1);
  const original = state.calls.apply[0].application.assets.find(asset => asset.id === "old");
  assert.equal(original.description, "补全的物品描述"); assert.equal(original.assetId, 18); assert.equal(original.imageUrl, "/user.png");
  assert.deepEqual(original.referenceAssetIds, [31]); assert.deepEqual(original.referenceImages, ["/user-ref.png"]);
  assert.equal(JSON.stringify(state.document.value), before);
});

test("补全成功后用户改变目标描述会禁用应用，不覆盖用户编辑", async context => {
  let state;
  state = await setup(context, { run: async (_id, input) => job(input, { status: "SUCCEEDED", sourceAssets: JSON.parse(JSON.stringify(state.document.value.assets)), result: {
    additions: [], corrections: [{ id: "old", kind: "prop", name: "用户杯子", originalDescription: "原设定", description: "AI补全描述", sourceQuote: "林夏：我们出发。" }],
    coverage: [{ sourceId: 1, assets: [] }, { sourceId: 2, assets: [] }], propChecks: [{ id: "old", name: "用户杯子", fitsAllUses: true, uses: [], changeNames: [] }], warnings: [],
  } }) });
  await state.ai.show("ASSET_AUDIT"); await state.ai.start(); assert.equal(state.ai.canApply.value, true);
  state.document.value.assets[0].description = "用户最新的物品描述"; await flush();
  assert.equal(state.ai.canApply.value, false); assert.match(state.ai.resultError.value, /已变化/);
  assert.equal(await state.ai.applyResult(), false); assert.equal(state.calls.apply.length, 0);
  assert.equal(state.document.value.assets[0].description, "用户最新的物品描述");
});

test("旧识别请求不引入null或新增目标字段", async context => {
  const legacy = await setup(context); await legacy.ai.show("ASSETS"); await legacy.ai.start();
  assert.deepEqual(Object.keys(legacy.calls.run[0].input).sort(), ["operation", "textModelId", "priceVersionId", "reasoningEffort", "maxPoints", "expectedRevision", "clientRequestId"].sort());
  assert.equal(JSON.stringify(legacy.calls.run[0].input).includes("targetShotIds"), false);
});

test("逐镜细化默认全部且不发送后台禁止的targets", async context => {
  let state;
  state = await setup(context, { run: async (_id, input) => job(input, { targetShots: frozenShots(state) }) });
  twoShotFixture(state); await state.ai.show("STORYBOARD_DETAIL"); await state.ai.start();
  assert.equal(state.calls.run.length, 1); assert.equal(state.calls.run[0].input.operation, "STORYBOARD_DETAIL");
  assert.equal(Object.hasOwn(state.calls.run[0].input, "targetShotIds"), false); assert.equal(Object.hasOwn(state.calls.run[0].input, "targetAssetId"), false);
  assert.equal(state.ai.uncertain.value, false); assert.equal(state.ai.activeJob.value.operation, "STORYBOARD_DETAIL");
});

test("选中分镜按文档顺序冻结目标，细化结果保留手写要求并等待用户应用", async context => {
  let state;
  state = await setup(context, { run: async (_id, input) => {
    const targets = frozenShots(state).filter(shot => input.targetShotIds.includes(shot.id));
    return job(input, { status: "SUCCEEDED", targetShots: targets, result: refinedResult(targets) });
  } });
  const [one, two] = twoShotFixture(state), before = JSON.stringify(state.document.value);
  await state.ai.show("STORYBOARD_REFINE", [two.id, one.id]); await state.ai.start();
  assert.deepEqual(state.calls.run[0].input.targetShotIds, [one.id, two.id]);
  assert.equal(state.ai.uncertain.value, false); assert.equal(state.ai.canApply.value, true); assert.equal(state.calls.apply.length, 0);
  assert.equal(await state.ai.applyResult(), true); assert.equal(state.calls.apply.length, 1);
  const prepared = state.calls.apply[0].application;
  assert.deepEqual(prepared.shots.map(shot => shot.id), [one.id, two.id]); assert.equal(prepared.shots[0].prompt, "用户手写要求1");
  assert.deepEqual(prepared.shots[0].linkedAssetIds, ["old"]); assert.equal(prepared.shots[0].durationSeconds, one.durationSeconds);
  assert.equal(JSON.stringify(state.document.value), before);
});

test("选中分镜未知提交恢复原targets和全部授权参数，期间编辑不创建新任务", async context => {
  let state, targets;
  state = await setup(context, { run: async (_id, input, _signal, calls) => {
    if (calls.run.length === 1) throw new ApiError("NETWORK", "断线", 0, null, "");
    return job(input, { targetShots: targets });
  } });
  const shots = twoShotFixture(state); targets = frozenShots(state).slice(0, 1);
  await state.ai.show("STORYBOARD_REFINE", [shots[0].id]); await state.ai.start();
  assert.equal(state.ai.uncertain.value, true); const original = JSON.parse(JSON.stringify(state.calls.run[0].input));
  assert.deepEqual(JSON.parse(state.storage.get("vimix.studio.ai.v1:101:8")).request.targetShotIds, [shots[0].id]);
  state.document.value.shots[0].prompt = "断线后用户修改"; state.ai.close();
  await state.ai.show("ASSETS"); assert.equal(state.ai.operation.value, "STORYBOARD_REFINE"); assert.equal(state.ai.uncertain.value, true);
  await state.ai.recover();
  assert.deepEqual(state.calls.run[1].input, original); assert.equal(state.calls.run.length, 2); assert.equal(state.calls.save, 1);
  assert.equal(state.calls.quote.length, 1); assert.equal(state.ai.activeJob.value.taskId, 90);
});

test("优化没有有效目标或保存期间目标发生变化时在授权提交前阻止", async context => {
  const gate = deferred(), state = await setup(context, { save: async () => gate.promise });
  const [one] = twoShotFixture(state);
  await state.ai.show("STORYBOARD_REFINE", ["missing-shot"]); await state.ai.start();
  assert.equal(state.calls.run.length, 0); assert.equal(state.calls.save, 0); assert.match(state.ai.error.value, /有效镜头/);
  await state.ai.show("STORYBOARD_REFINE", [one.id]); const starting = state.ai.start(); await flush();
  assert.equal(state.calls.save, 1); state.document.value.shots[0].prompt = "保存期间的新要求"; gate.resolve(true); await starting;
  assert.equal(state.calls.run.length, 0); assert.match(state.ai.error.value, /保存期间/);
});

test("缺少范围或未知操作的恢复记录保留原文并阻止重放", async context => {
  const state = await setup(context, { run: async () => { throw new ApiError("NETWORK", "断线", 0, null, ""); } });
  const [one] = twoShotFixture(state); await state.ai.show("STORYBOARD_REFINE", [one.id]); await state.ai.start();
  const original = JSON.parse(state.storage.get("vimix.studio.ai.v1:101:8")); state.ai.close();
  for (const mutate of [value => { delete value.request.targetShotIds; }, value => { value.request.targetShotIds = []; }, value => { value.request.operation = "UNKNOWN_OPERATION"; value.quote.operation = "UNKNOWN_OPERATION"; }]) {
    const corrupt = structuredClone(original); mutate(corrupt); const raw = JSON.stringify(corrupt);
    state.storage.set("vimix.studio.ai.v1:101:8", raw); await state.ai.show("ASSETS");
    assert.equal(state.ai.receiptBlocked.value, true); assert.equal(state.ai.canStart.value, false); assert.equal(state.storage.get("vimix.studio.ai.v1:101:8"), raw);
    await state.ai.recover(); assert.equal(state.calls.run.length, 1);
  }
});

for(const seconds of [15,30])test(`实际${seconds}秒兼容编排直接提交一次已有文字服务，保留费用与显式应用`,async context=>{
  let state;
  state=await setup(context,{options:{originalWorkflowOnly:true,preferOriginalAssets:true},run:async(_id,input)=>job(input,{status:"SUCCEEDED",result:{shots:state.document.value.beats.map(beat=>({
    title:"按原文编排",scene:beat.sceneName||"咖啡店",visual:"人物在原场景完成对白与动作",durationSeconds:seconds,characters:[],startState:"延续已确认状态",endState:"保持当前状态",transition:"rebuild",
    sources:[{beatId:beat.id,start:0,end:beat.text.length,startSeconds:0,endSeconds:seconds}]})),warnings:[]}})});
  state.document.value.settings.inference={template:seconds===30?"短剧专用30秒分镜":"短剧专用15秒分镜",preferredDuration:seconds,stateReviewMode:"fast"};
  state.document.value.settings.durationSeconds=seconds;await state.ai.show("STORYBOARD");assert.equal(state.ai.operation.value,"STORYBOARD");assert.equal(state.ai.unavailableOperation.value,false);assert.equal(state.calls.run.length,0);
  await state.ai.start();await flush();assert.equal(state.calls.run.length,1);const request=state.calls.run[0].input;assert.equal(request.operation,"STORYBOARD");assert.equal(request.textModelId,3);assert.equal(request.priceVersionId,7);assert.equal(request.maxPoints,50);assert.equal(request.expectedRevision,4);assert.equal(Object.hasOwn(request,"originalRequest"),false);assert.equal(state.calls.apply.length,0);assert.equal(state.ai.canApply.value,true);
  assert.equal(await state.ai.applyResult(),true);assert.equal(state.calls.apply.length,1);assert.ok(state.calls.apply[0].application.shots.every(shot=>shot.durationSeconds===seconds));assert.equal(state.calls.run.length,1);
});

test("原生来源标记决定REFINE路由，兼容快照保真实targets，真原快照继续R5",async context=>{
  const {makeStudioCalibrationFixture}=await import("./fixtures/studio-calibration-cases.mjs");
  const {projectOriginalShots}=await server.ssrLoadModule("/src/creation/studio-original-director.ts");
  const {originalEditorFingerprint}=await server.ssrLoadModule("/src/creation/original-storyboard-state.ts");
  for(const provenance of["VIMIX_COMPAT","LAOMA_ORIGINAL",undefined])await context.test(String(provenance),async context=>{
    const state=await setup(context,{options:{originalWorkflowOnly:true}});state.document.value=makeStudioCalibrationFixture({emptyStudio,parseScreenplay,projectOriginalShots,originalEditorFingerprint});
    if(provenance)state.document.value.originalStoryboard.provenance=provenance;
    const id=state.document.value.shots[0].id;await state.ai.show("STORYBOARD_REFINE",["missing",id,id]);
    assert.equal(state.ai.operation.value,provenance==="VIMIX_COMPAT"?"STORYBOARD_REFINE":"ORIGINAL_STORYBOARD_REORDER");assert.deepEqual(state.ai.targetShotIds.value,[id]);assert.equal(state.ai.canStart.value,true);assert.equal(state.calls.run.length,0);
    await state.ai.show("STORYBOARD");assert.equal(state.ai.operation.value,provenance==="VIMIX_COMPAT"?"STORYBOARD":"ORIGINAL_STORYBOARD");
    assert.equal(state.calls.run.length,0);
  });
});

test("兼容模型失败原回包保留在任务数据，普通页不转储JSON且不自动纠错收费",async context=>{
  const raw="  上游非法JSON {shots:[ \n完整诊断留存  ",state=await setup(context,{options:{originalWorkflowOnly:true},run:async(_id,input)=>job(input,{status:"FAILED",result:{modelResponse:raw,modelResponseTruncated:true},errorCode:"MODEL_VALIDATION",errorMessage:"分镜结果未通过来源检查"})});
  await state.ai.show("STORYBOARD_SPLIT");await state.ai.start();await flush();assert.equal(state.ai.canApply.value,false);assert.equal(state.calls.run.length,1);assert.equal(state.calls.apply.length,0);assert.equal(state.ai.activeJob.value.result.modelResponse,raw);assert.equal(labelled(state.view,"原始模型回复"),undefined);assert.doesNotMatch(textOf(state.view.host),/上游非法JSON|原始回复/);await click(button(state.view,"查看原因"));assert.match(textOf(state.view.host),/分镜结果未通过来源检查/);assert.equal(state.ai.canResumeContinuation.value,false);
});

function compatibleJob(state,input){
  const document=JSON.parse(JSON.stringify(state.document.value));
  return job(input,{status:"SUCCEEDED",result:{warnings:[],shots:document.beats.map(beat=>({
    title:"当前剧本的镜头",scene:beat.sceneName||"咖啡店",visual:beat.text,durationSeconds:6,characters:[],
    startState:"人物在场景中",endState:"对白完成",transition:"rebuild",sources:[{beatId:beat.id,start:0,end:beat.text.length,startSeconds:0,endSeconds:6}]})),
    compatibility:{version:1,origin:"VIMIX_COMPAT",operation:input.operation,stage:"DIRECT",planningDurationSeconds:15,maxShotDurationSeconds:6,videoCapabilityKnown:true,
      sourceScope:{assets:document.assets,settings:document.settings,shots:document.shots}}}});
}

function retainedCandidate(state,taskId=90){
 const request={operation:"STORYBOARD",expectedRevision:3,textModelId:3,priceVersionId:7,clientRequestId:"retained_original_request"},successful=compatibleJob(state,request);
 return{...successful,taskId,status:"FAILED",errorCode:"STUDIO_RESULT_INVALID",errorMessage:"原结果未通过当时的结构校验，原稿未修改",result:{modelResponse:"原始回复与历史尾注保持不变",validatedRecoveredResult:successful.result,
   recoveryCandidate:{kind:"legacy-single-json-v1",taskId,sourceRevision:3,sourceFingerprint:"a".repeat(64),modelResponseSha256:"b".repeat(64),message:"可预览后手动应用"}}};
}

test("失败任务原结果候选只读预览不收费，独立手动应用保留FAILED并防止重复应用",async context=>{
 let state,answer;state=await setup(context,{get:async()=>answer,apply:async(application,task)=>{
  assert.equal(task.status,"FAILED");state.document.value={...state.document.value,assets:application.assets,beats:application.beats,shots:application.shots,originalStoryboard:application.originalStoryboard,storyboardGroups:application.storyboardGroups,storyboardSourceScript:application.sourceScript,
    calibrationRecords:[{taskId:task.taskId,operation:task.operation,sourceScript:task.sourceScript,createdAt:task.updatedAt,warnings:[],applicationSource:"RECOVERED_RESULT"}]};
 }});answer=retainedCandidate(state);const raw=JSON.stringify(answer),before=JSON.stringify(state.document.value);
 await state.ai.resume(90,{history:true});assert.equal(state.ai.hasRecoveredResult.value,true);assert.equal(state.ai.application.value,null);assert.equal(state.ai.canApply.value,false);
 assert.equal(await state.ai.applyRecoveredResult(),false);assert.equal(state.calls.apply.length,0);
 state.ai.previewRecoveredResult();await flush();assert.equal(JSON.stringify(state.document.value),before);assert.equal(state.ai.canApplyRecovered.value,true);
 assert.equal(await state.ai.applyRecoveredResult(),true);assert.equal(state.ai.activeJob.value.status,"FAILED");assert.equal(JSON.stringify(answer),raw);
 assert.equal(state.document.value.calibrationRecords[0].applicationSource,"RECOVERED_RESULT");assert.equal(await state.ai.applyRecoveredResult(),false);
 assert.equal(state.calls.apply.length,1);assert.equal(state.calls.run.length,0);assert.equal(state.calls.quote.length,0);assert.equal(state.calls.save,0);
 const reopened=await setup(context,{get:async()=>answer});reopened.document.value=JSON.parse(JSON.stringify(state.document.value));await reopened.ai.resume(90);
 assert.equal(reopened.ai.appliedTaskIds.value.has(90),true);assert.equal(reopened.ai.activeJob.value.status,"FAILED");assert.equal(reopened.ai.canApplyRecovered.value,false);
});

test("旧候选来源零镜而当前已有分镜时仍可预览，应用被来源保护禁用且文档不变",async context=>{
 let answer;const state=await setup(context,{get:async()=>answer});answer=retainedCandidate(state);
 state.document.value.shots=buildStoryboards(state.document.value.beats,{targetDurationSeconds:6});const before=JSON.stringify(state.document.value);
 await state.ai.resume(90,{history:true});state.ai.previewRecoveredResult();await flush();assert.ok(state.ai.recoveredResult.value.shots.length);
 assert.match(state.ai.recoveredResultError.value,/已变化/);assert.equal(state.ai.canApplyRecovered.value,false);assert.equal(await state.ai.applyRecoveredResult(),false);
 assert.equal(JSON.stringify(state.document.value),before);assert.equal(state.calls.apply.length,0);assert.equal(state.calls.run.length,0);assert.equal(state.calls.quote.length,0);
 state.ai.close();assert.equal(state.ai.recoveredPreviewOpen.value,false);
});

test("已查看的过期候选且没有当前成功证明时仍能手动新授权重试，双击只产生一次新键",async context=>{
 let answer;const state=await setup(context,{get:async()=>answer,run:async(_id,input)=>({...job(input),taskId:91})});answer=retainedCandidate(state);const retained=JSON.stringify(answer);
 state.document.value.shots=buildStoryboards(state.document.value.beats,{targetDurationSeconds:6});const before=JSON.stringify(state.document.value);
 await state.ai.resume(90,{history:true});state.ai.previewRecoveredResult();await flush();assert.equal(state.ai.canApplyRecovered.value,false);
 const retry=button(state.view,"按当前草稿重试");assert.ok(retry);assert.ok(button(state.view,"调整设置"));retry.props.onClick();retry.props.onClick();
 await until(()=>state.calls.run.length===1);assert.notEqual(state.calls.run[0].input.clientRequestId,answer.clientRequestId);assert.equal(state.ai.activeJob.value.taskId,91);
 assert.equal(JSON.stringify(answer),retained);assert.equal(JSON.stringify(state.document.value),before);assert.equal(state.calls.apply.length,0);
});

test("候选身份、版本与hash严格绑定，数组或带额外前后缀的hash不能冒充可用结果",async context=>{
 const state=await setup(context),original=retainedCandidate(state);assert.ok(recoveredStudioAiValidationJob(original));
 for(const patch of [{taskId:91},{sourceRevision:4},{kind:"other"},{sourceFingerprint:"x"+"a".repeat(64)},{modelResponseSha256:"b".repeat(64)+"x"},{sourceFingerprint:["a".repeat(64)]},{modelResponseSha256:null}]){
  const changed=JSON.parse(JSON.stringify(original));Object.assign(changed.result.recoveryCandidate,patch);assert.equal(recoveredStudioAiValidationJob(changed),null);
 }
 assert.equal(recoveredStudioAiValidationJob({...original,status:"RUNNING"}),null);assert.equal(recoveredStudioAiValidationJob({...original,errorCode:"UPSTREAM_UNAVAILABLE"}),null);
});

test("历史失败与严格已应用当前分镜隔离，只读核实不切历史；查看当前仅切视图",async context=>{
 let old,current,viewed=0;const state=await setup(context,{get:async(_id,id)=>id===159?old:current,options:{viewCurrentStoryboard:()=>viewed++}});
 old=retainedCandidate(state,159);current={...compatibleJob(state,{operation:"STORYBOARD",expectedRevision:3,textModelId:3,priceVersionId:7}),taskId:160};
 const source=JSON.parse(JSON.stringify(state.document.value)),applied=prepareStudioAiApplication(current,source);
 state.document.value={...source,assets:applied.assets,beats:applied.beats,shots:applied.shots,originalStoryboard:applied.originalStoryboard,storyboardGroups:applied.storyboardGroups,storyboardSourceScript:source.script,
  calibrationRecords:[{taskId:160,operation:"STORYBOARD",sourceScript:source.script,createdAt:current.updatedAt,warnings:[]}]};
 const before=JSON.stringify(state.document.value);await state.ai.resume(159,{history:true});state.ai.reveal();await flush();assert.equal(state.ai.activeJob.value.taskId,159);assert.equal(state.ai.currentAppliedStoryboard.value.taskId,160);
 assert.equal(JSON.stringify(state.document.value),before);assert.ok(button(state.view,"查看当前分镜"));assert.equal(button(state.view,"按当前草稿重试"),undefined);
 assert.equal(state.ai.error.value,old.errorMessage);state.ai.connectionMessage.value="旧任务连接中断";
 await click(button(state.view,"查看当前分镜"));assert.equal(viewed,1);assert.equal(state.ai.activeJob.value.taskId,160);assert.equal(JSON.stringify(state.document.value),before);
 assert.equal(state.ai.error.value,"");assert.equal(state.ai.connectionMessage.value,"");state.ai.reveal();await flush();
 assert.match(textOf(state.view.host),/已应用/);assert.doesNotMatch(textOf(state.view.host),/原结果未通过当时的结构校验|旧任务连接中断/);
 await state.ai.resume(159,{history:true});state.ai.error.value="另一个新操作的错误";state.ai.viewCurrentStoryboard();await flush();
 assert.equal(state.ai.error.value,"另一个新操作的错误","切当前只清旧任务自己的失败说明");assert.equal(JSON.stringify(state.document.value),before);
 const urls=JSON.parse(before);urls.assets[0].imageUrl="/new-signed-address";assert.equal(appliedStudioAiStoryboardMatches(current,urls),true);
 for(const mutate of [doc=>doc.shots[0].visual+="用户改写",doc=>doc.shots[0].timeline[0].endSeconds+=1,doc=>doc.assets[0].description+="改变",doc=>doc.settings.visualStyle="新风格",doc=>doc.script+="新原文",doc=>doc.calibrationRecords=[]]){
  const changed=JSON.parse(before);mutate(changed);assert.equal(appliedStudioAiStoryboardMatches(current,changed),false);
 }
 const wrong=await state.ai.inspectJob(999);assert.equal(wrong,null,"同项目其它task也不能冒充请求的ID");assert.equal(state.calls.run.length,0);assert.equal(state.calls.quote.length,0);
});

for(const action of["newRequest","show"])test(`旧只读证明GET晚到遇到${action}新意图时作废，不恢复旧证据`,async context=>{
 const gate=deferred();let answer;const state=await setup(context,{get:async()=>gate.promise});answer=compatibleJob(state,{operation:"STORYBOARD",expectedRevision:3,textModelId:3,priceVersionId:7});answer.taskId=160;
 const source=JSON.parse(JSON.stringify(state.document.value)),applied=prepareStudioAiApplication(answer,source);
 state.document.value={...source,assets:applied.assets,beats:applied.beats,shots:applied.shots,originalStoryboard:applied.originalStoryboard,storyboardSourceScript:source.script,calibrationRecords:[{taskId:160,operation:"STORYBOARD",sourceScript:source.script,createdAt:answer.updatedAt,warnings:[]}]};
 const checking=state.ai.inspectAppliedStoryboard(160);await flush();if(action==="newRequest")state.ai.newRequest();else await state.ai.show("STORYBOARD");
 gate.resolve(answer);assert.equal(await checking,null);assert.equal(state.ai.currentAppliedStoryboard.value,null);assert.equal(state.calls.run.length,0);
});

test("兼容分镜成功应用自身新镜头后不再将原快照不同误报为生成失败",async context=>{
  let state;state=await setup(context,{run:async(_id,input)=>compatibleJob(state,input),apply:async application=>{
    state.document.value={...state.document.value,assets:application.assets,beats:application.beats,shots:application.shots,
      storyboardSourceScript:application.sourceScript,originalStoryboard:application.originalStoryboard,storyboardGroups:application.storyboardGroups};
  }});
  await state.ai.show("STORYBOARD");await state.ai.start();assert.equal(state.ai.canApply.value,true);
  assert.equal(await state.ai.applyResult(),true);await flush();
  assert.ok(state.document.value.shots.length);assert.equal(state.ai.appliedTaskIds.value.has(90),true);
  assert.equal(state.ai.resultError.value,"");assert.equal(state.ai.resultSourceChanged.value,false);assert.equal(state.ai.canApply.value,false);
  assert.doesNotMatch(textOf(state.view.host),/分镜生成期间.*已变化/);
  state.document.value.shots[0].title="应用后继续手动编辑";await flush();
  await state.ai.resume(90);assert.equal(state.ai.resultError.value,"");assert.equal(state.calls.apply.length,1);
});

test("当前草稿的持久应用记录恢复已应用状态，未应用旧结果仍阻止覆盖本地镜头",async context=>{
  let state;state=await setup(context,{run:async(_id,input)=>compatibleJob(state,input)});
  await state.ai.show("STORYBOARD");await state.ai.start();
  const retained=JSON.parse(JSON.stringify(state.ai.activeJob.value));state.document.value.shots=buildStoryboards(state.document.value.beats,{targetDurationSeconds:6});await flush();
  assert.equal(state.ai.canApply.value,false);assert.equal(state.ai.resultSourceChanged.value,true);assert.match(state.ai.resultError.value,/已变化/);
  assert.equal(await state.ai.applyResult(),false);assert.equal(state.calls.apply.length,0);
  state.document.value.calibrationRecords=[{taskId:90,operation:"ASSET_AUDIT",sourceScript:script,createdAt:retained.updatedAt,warnings:[]}];await flush();
  assert.equal(state.ai.appliedTaskIds.value.has(90),false);assert.equal(state.ai.resultSourceChanged.value,true);
  state.document.value.calibrationRecords[0].operation="STORYBOARD";await flush();
  assert.equal(state.ai.appliedTaskIds.value.has(90),true);assert.equal(state.ai.resultError.value,"");assert.equal(state.ai.canApply.value,false);
  assert.equal(state.calls.apply.length,0);assert.equal(state.calls.run.length,1);
});

test("无效来源快照仍是当前结果错误，不归类为已保留的旧版冲突",async context=>{
  let state;state=await setup(context,{run:async(_id,input)=>{
    const value=compatibleJob(state,input);value.result.compatibility.version=2;return value;
  }});
  await state.ai.show("STORYBOARD");await state.ai.start();await flush();
  assert.equal(state.ai.canApply.value,false);assert.equal(state.ai.resultSourceChanged.value,false);
  assert.match(state.ai.resultError.value,/来源快照无效/);assert.equal(state.calls.apply.length,0);
});


test("创作剧本可从空剧本发起正式文字任务，冻结创作要求并只准备可编辑剧本",async context=>{
  const brief=screenplayBrief(),screenplay="【场景：深夜车站】\n林夏：你的伞。\n陈默：谢谢，我一直记得。";
  const state=await setup(context,{options:{originalWorkflowOnly:true},run:async(_id,input)=>job(input,{sourceScript:"",scriptBrief:brief,sourceScriptDraft:"",status:"SUCCEEDED",result:{screenplay,warnings:[]}})});
  state.document.value={...state.document.value,script:"",analysedScript:"",beats:[],scriptBrief:brief,scriptDraft:""};
  const assets=JSON.stringify(state.document.value.assets);
  await state.ai.show("SCRIPT_CREATE",undefined,{background:true});assert.equal(state.ai.canStart.value,true);assert.equal(state.ai.unavailableOperation.value,false);
  await state.ai.start();assert.equal(state.calls.run.length,1);assert.equal(state.calls.run[0].input.operation,"SCRIPT_CREATE");assert.equal(state.calls.run[0].input.originalRequest,undefined);
  assert.equal(state.ai.canApply.value,true);assert.equal(state.ai.application.value.screenplay,screenplay);assert.equal(state.document.value.script,"");assert.equal(JSON.stringify(state.document.value.assets),assets);
  assert.equal(await state.ai.applyResult(),true);assert.equal(state.calls.apply[0].application.screenplay,screenplay);
});

test("剧本创作要求或草稿被用户编辑后保留AI结果且阻止覆盖",async context=>{
  const brief=screenplayBrief(),screenplay="【场景：车站】\n林夏：谢谢。";
  const state=await setup(context,{run:async(_id,input)=>job(input,{scriptBrief:brief,sourceScriptDraft:"初稿",status:"SUCCEEDED",result:{screenplay}})});
  state.document.value={...state.document.value,scriptBrief:brief,scriptDraft:"初稿"};
  await state.ai.show("SCRIPT_CREATE");await state.ai.start();assert.equal(state.ai.canApply.value,true);
  state.document.value.scriptDraft="我自己正在写的新内容";await flush();assert.equal(state.ai.canApply.value,false);assert.match(state.ai.resultError.value,/草稿已变化/);assert.equal(await state.ai.applyResult(),false);
  state.document.value.scriptDraft="初稿";state.document.value.scriptBrief={...brief,idea:"新故事"};await flush();assert.equal(state.ai.canApply.value,false);assert.equal(state.calls.apply.length,0);assert.equal(state.ai.activeJob.value.result.screenplay,screenplay);
});

test("空故事要求不报价或提交，非文本或空白剧本结果不能应用",async context=>{
  const state=await setup(context,{run:async(_id,input)=>job(input,{scriptBrief:screenplayBrief(),sourceScriptDraft:"",status:"SUCCEEDED",result:{screenplay:"   "}})});
  state.document.value={...state.document.value,scriptBrief:{...screenplayBrief(),idea:""},scriptDraft:""};
  await state.ai.show("SCRIPT_CREATE");assert.equal(state.ai.canStart.value,false);assert.equal(state.calls.quote.length,0);await state.ai.start();assert.equal(state.calls.run.length,0);
  state.document.value.scriptBrief=screenplayBrief();await state.ai.start();assert.equal(state.calls.run.length,1);assert.equal(state.ai.canApply.value,false);assert.match(state.ai.resultError.value,/剧本为空/);
});

test("返回其他创作要求的任务不会冒充本次剧本结果",async context=>{
  const state=await setup(context,{run:async(_id,input)=>job(input,{scriptBrief:{...screenplayBrief(),characterCount:3},sourceScriptDraft:"",status:"SUCCEEDED",result:{screenplay:"【场景：车站】\n甲：好。"}})});
  state.document.value={...state.document.value,scriptBrief:screenplayBrief(),scriptDraft:""};
  await state.ai.show("SCRIPT_CREATE");await state.ai.start();assert.equal(state.calls.run.length,1);assert.equal(state.ai.activeJob.value,null);assert.equal(state.ai.uncertain.value,true);assert.equal(state.calls.apply.length,0);
});


test("一句想法先生成可编辑推荐，未确认前不生成最终剧本或修改现有素材",async context=>{
  const brief={...screenplayBrief(),characters:"",scenes:"",props:"",dialogueStyle:""};
  const recommendation={...brief,characterCount:3,sceneCount:2,durationSeconds:90,characters:"林夏、陈默和站务员",scenes:"站台切换到车站出口",props:"旧雨伞",dialogueStyle:"简短自然，结尾留白"};
  const state=await setup(context,{options:{originalWorkflowOnly:true},run:async(_id,input)=>job(input,{sourceScript:"",scriptBrief:brief,sourceScriptDraft:"",status:"SUCCEEDED",result:{scriptRecommendation:recommendation,warnings:[]}})});
  state.document.value={...state.document.value,script:"",analysedScript:"",scriptBrief:brief,scriptDraft:""};const assets=JSON.stringify(state.document.value.assets);
  await state.ai.show("SCRIPT_RECOMMEND",undefined,{background:true});assert.equal(state.ai.canStart.value,true);await state.ai.start();
  assert.equal(state.calls.run.length,1);assert.equal(state.calls.run[0].input.operation,"SCRIPT_RECOMMEND");assert.deepEqual({...state.ai.application.value.scriptRecommendation},recommendation);
  assert.equal(state.ai.application.value.screenplay,undefined);assert.equal(state.document.value.scriptDraft,"");assert.equal(JSON.stringify(state.document.value.assets),assets);assert.equal(await state.ai.applyResult(),true);assert.equal(state.calls.apply[0].application.screenplay,undefined);
});

test("推荐结果保留原故事想法并验证人数时长，用户编辑后不能被旧推荐覆盖",async context=>{
  const brief=screenplayBrief(),recommendation={...brief,characters:"林夏与陈默",scenes:"同一车站",props:"雨伞",dialogueStyle:"自然简短"};
  const state=await setup(context,{run:async(_id,input)=>job(input,{scriptBrief:brief,sourceScriptDraft:"",status:"SUCCEEDED",result:{scriptRecommendation:recommendation}})});
  state.document.value={...state.document.value,scriptBrief:brief,scriptDraft:""};await state.ai.show("SCRIPT_RECOMMEND");await state.ai.start();assert.equal(state.ai.canApply.value,true);
  state.ai.activeJob.value={...state.ai.activeJob.value,result:{scriptRecommendation:{...recommendation,idea:"模型擅自换成其他故事"}}};await flush();assert.equal(state.ai.canApply.value,false);assert.match(state.ai.resultError.value,/改变了原故事想法/);
  state.ai.activeJob.value={...state.ai.activeJob.value,result:{scriptRecommendation:{...recommendation,characterCount:0}}};await flush();assert.equal(state.ai.canApply.value,false);assert.match(state.ai.resultError.value,/角色数量/);
  state.ai.activeJob.value={...state.ai.activeJob.value,result:{scriptRecommendation:recommendation}};state.document.value.scriptBrief={...brief,props:"新增用户指定物品"};await flush();assert.equal(state.ai.canApply.value,false);assert.match(state.ai.resultError.value,/创作要求/);assert.equal(state.calls.apply.length,0);
});

test("推荐后用户修改设定，显式创作才按新设定生成剧本",async context=>{
  const brief=screenplayBrief(),recommendation={...brief,characterCount:3,characters:"林夏、陈默、站务员"};let state;
  state=await setup(context,{run:async(_id,input)=>{
    const frozen=JSON.parse(JSON.stringify(state.document.value.scriptBrief));
    return job(input,{taskId:input.operation==="SCRIPT_RECOMMEND"?90:91,scriptBrief:frozen,sourceScriptDraft:"",status:"SUCCEEDED",result:input.operation==="SCRIPT_RECOMMEND"?{scriptRecommendation:recommendation}:{screenplay:"【场景：车站】\n林夏：给你。\n陈默：谢谢。"}});
  },apply:async application=>{if(application.scriptRecommendation)state.document.value.scriptBrief={...application.scriptRecommendation};}});
  state.document.value={...state.document.value,scriptBrief:brief,scriptDraft:""};await state.ai.show("SCRIPT_RECOMMEND");await state.ai.start();assert.equal(await state.ai.applyResult(),true);
  assert.equal(state.calls.run.length,1);state.document.value.scriptBrief={...state.document.value.scriptBrief,characterCount:2,characters:"只保留林夏与陈默"};
  await state.ai.show("SCRIPT_CREATE");await state.ai.start();assert.deepEqual(state.calls.run.map(call=>call.input.operation),["SCRIPT_RECOMMEND","SCRIPT_CREATE"]);assert.equal(state.ai.activeJob.value.scriptBrief.characterCount,2);assert.equal(state.ai.activeJob.value.scriptBrief.characters,"只保留林夏与陈默");assert.ok(state.ai.application.value.screenplay);
});


test("只读恢复任务面板只查询模型和历史，不为导航准备新报价或提交任务",async context=>{
 const state=await setup(context);await state.ai.show("STORYBOARD",undefined,{background:true,readOnly:true});
 assert.equal(state.calls.recent.length,1);assert.equal(state.calls.quote.length,0);assert.equal(state.calls.run.length,0);
 assert.equal(state.ai.open.value,false);assert.equal(state.ai.canStart.value,true);
});

test("刷新后的任务设置与历史入口只读加载真实模型和最近任务，双击与重开不报价或提交",async context=>{
 const history=job({operation:"STORYBOARD",expectedRevision:2,textModelId:3,priceVersionId:7},{taskId:89,status:"FAILED",errorMessage:"历史失败保留"});
 const state=await setup(context,{withProgress:true,recent:async()=>[history]}),before=JSON.stringify(state.document.value);
 const entry=button(state.view,"任务设置与历史");assert.ok(entry);entry.props.onClick();entry.props.onClick();await until(()=>state.ai.models.value.length>0);await flush();
 assert.deepEqual(state.ai.models.value.map(item=>item.id),[3,4]);assert.equal(state.calls.recent.length,1);assert.equal(state.ai.recentJobs.value[0].taskId,89);
 assert.doesNotMatch(textOf(state.view.host),/暂无可用文字模型/);assert.match(textOf(state.view.host),/最近任务|文字模型3/);assert.equal(state.ai.activeJob.value,null);
 state.ai.close();state.ai.reveal();await flush();assert.equal(state.calls.recent.length,1);assert.equal(state.calls.quote.length,0);assert.equal(state.calls.run.length,0);assert.equal(state.calls.save,0);
 assert.equal(JSON.stringify(state.document.value),before);
});

test("只读展开不会重置已选择的历史任务或错误，切项目后重新加载各自列表",async context=>{
 let answer;const state=await setup(context,{get:async()=>answer,recent:async id=>[job({operation:"STORYBOARD",expectedRevision:2,textModelId:3,priceVersionId:7},{taskId:88,projectId:id,status:"SUCCEEDED"})]});
 answer=retainedCandidate(state);await state.ai.resume(90,{history:true});const selected=state.ai.activeJob.value,previousError=state.ai.error.value;
 state.ai.reveal();await flush();assert.equal(state.ai.activeJob.value,selected);assert.equal(state.ai.isHistoricalJob.value,true);assert.equal(state.ai.error.value,previousError);assert.equal(state.calls.recent.length,0);
 state.projectId.value=9;await flush();state.ai.reveal();await until(()=>state.ai.models.value.length>0);await flush();
 assert.equal(state.calls.recent.length,1);assert.equal(state.calls.recent[0].id,9);assert.equal(state.ai.recentJobs.value[0].projectId,9);assert.equal(state.ai.activeJob.value,null);
 assert.equal(state.calls.quote.length,0);assert.equal(state.calls.run.length,0);
});

test("只读初次加载中收起再打开会重新查询，不受已取消请求影响且不新建授权",async context=>{
 const pending=deferred();let reads=0;const state=await setup(context,{recent:async()=>++reads===1?pending.promise:[]});
 state.ai.reveal();await until(()=>state.calls.recent.length===1);state.ai.close();pending.resolve([]);await flush();
 assert.equal(state.ai.open.value,false);state.ai.reveal();await until(()=>state.calls.recent.length===2);await flush();
 assert.equal(state.ai.models.value.length,2);assert.equal(state.ai.open.value,true);assert.equal(state.calls.quote.length,0);assert.equal(state.calls.run.length,0);
});

test("提交超时保留原收据并在后台使用同一请求键恢复，不重复保存或授权", async context => {
  const state = await setup(context, { pollIntervalMs: 3, run: async (_id, input, _signal, calls) => {
    if (calls.run.length === 1) throw new ApiError("TIMEOUT", "响应超时", 0, null, "");
    return job(input, { status: "SUCCEEDED", result: assetResult });
  } });
  await state.ai.show("ASSETS"); await state.ai.confirm();
  assert.equal(state.ai.uncertain.value, true); assert.equal(state.ai.error.value, "");
  assert.match(state.ai.connectionMessage.value, /后台核实/);
  const original = structuredClone(state.calls.run[0].input);
  state.ai.close();
  await until(() => state.ai.activeJob.value?.status === "SUCCEEDED");
  assert.equal(state.calls.run.length, 2); assert.deepEqual(state.calls.run[1].input, original);
  assert.equal(state.calls.save, 1); assert.equal(state.ai.open.value, false);
  assert.equal(state.ai.connectionMessage.value, ""); assert.equal(state.calls.apply.length, 0);
});

test("恢复任务GET暂时失败后继续后台轮询，中性重连提示不冒充任务失败", async context => {
  const state = await setup(context, { pollIntervalMs: 3, get: async (_id, _task, _signal, calls) => {
    if (calls.get.length < 3) throw new ApiError("NETWORK", "连接中断", 0, null, "");
    return job(calls.run[0].input, { status: "SUCCEEDED", result: assetResult });
  } });
  await state.ai.show("ASSETS"); await state.ai.confirm();
  await state.ai.resume(90);
  assert.equal(state.ai.error.value, ""); assert.match(state.ai.connectionMessage.value, /连接暂时中断/);
  assert.equal(state.view.nodes().some(node => node.props.role === "alert"), false);
  await until(() => state.ai.activeJob.value?.status === "SUCCEEDED");
  assert.equal(state.calls.run.length, 1); assert.equal(state.calls.get.length, 3);
});

test("鉴权和参数拒绝真实保留且不自动重连，未知任务不能新建收费重试", async context => {
  const state = await setup(context, { pollIntervalMs: 3, get: async () => { throw new ApiError("FORBIDDEN", "当前账号无权访问", 403, null, ""); } });
  await state.ai.show("ASSETS"); await state.ai.confirm(); await state.ai.resume(90);
  assert.equal(state.ai.error.value, "当前账号无权访问"); assert.equal(state.ai.connectionMessage.value, "");
  const reads = state.calls.get.length; await new Promise(resolve => setTimeout(resolve, 25));
  assert.equal(state.calls.get.length, reads); assert.equal(state.ai.canRetryFailed.value, false);
  await state.ai.retryFailed(); assert.equal(state.calls.run.length, 1);
});

test("设定识别等终态失败可按当前草稿显式重试，新键与新授权保留原任务历史", async context => {
  const state = await setup(context, { run: async (_id, input, _signal, calls) => job(input, calls.run.length === 1
    ? { status: "FAILED", errorCode: "STUDIO_MODEL_TIMEOUT", errorMessage: "上游中断" }
    : { taskId: 91, status: "SUCCEEDED", result: assetResult }) });
  await state.ai.show("ASSETS"); await state.ai.confirm();
  const original = state.calls.run[0].input;
  assert.equal(state.ai.canRetryFailed.value, true); assert.ok(button(state.view, "按当前草稿重试"));
  await state.ai.retryFailed();
  assert.equal(state.calls.run.length, 2); assert.notEqual(state.calls.run[1].input.clientRequestId, original.clientRequestId);
  assert.equal(state.calls.save, 2); assert.equal(state.ai.activeJob.value.taskId, 91); assert.equal(state.calls.apply.length, 0);
});


function videoPromptJob(state,input,{status="SUCCEEDED",ids=input.targetShotIds}={}) {
  const snapshot=JSON.parse(JSON.stringify(state.document.value));
  return job(input,{status,targetShots:snapshot.shots.filter(shot=>ids.includes(shot.id)),
    result:status==="SUCCEEDED"?{shots:snapshot.shots.filter(shot=>ids.includes(shot.id)).map(shot=>({id:shot.id,videoPrompt:`  ${shot.title}的AI视频提示词正文\n逐字保存。  `})),warnings:[],
      compatibility:{version:1,origin:"VIMIX_COMPAT",operation:"VIDEO_PROMPT",stage:"VIDEO_PROMPT",videoPromptVersion:1,
        planningDurationSeconds:15,maxShotDurationSeconds:30,videoCapabilityKnown:false,sourceScope:{assets:snapshot.assets,settings:snapshot.settings,shots:snapshot.shots}}}:null});
}

test("独立视频提示词允许原生已完成分镜，按文档顺序冻结目标并在页内显示正文",async context=>{
  let state;state=await setup(context,{options:{originalWorkflowOnly:true},run:async(_id,input)=>videoPromptJob(state,input)});
  twoShotFixture(state);state.document.value.analysedScript="";
  state.document.value.originalStoryboard={provenance:"ORIGINAL",rawResponse:"保留的原版文本"};
  const before=JSON.stringify(state.document.value);
  await state.ai.show("VIDEO_PROMPT",["second-shot","first-shot"]);await flush();
  assert.equal(state.ai.operation.value,"VIDEO_PROMPT");assert.equal(state.ai.unavailableOperation.value,false);
  assert.ok(button(state.view,"生成视频提示词"));assert.equal(state.calls.run.length,0);
  await state.ai.start();await flush();
  assert.deepEqual(state.calls.run[0].input.targetShotIds,["first-shot","second-shot"]);
  assert.equal(state.calls.run[0].input.originalRequest,undefined);assert.equal(state.ai.canApply.value,true);
  assert.equal(state.ai.application.value.shots,undefined);assert.equal(state.ai.application.value.originalStoryboard,undefined);
  assert.equal(state.ai.application.value.videoPrompts.length,2);assert.equal(JSON.stringify(state.document.value),before);
  assert.ok(labelled(state.view,"AI生成的视频提示词"));assert.equal(labelled(state.view,"第1镜视频提示词正文").props.value,"  原镜头1的AI视频提示词正文\n逐字保存。  ");
  assert.doesNotMatch(textOf(state.view.host),/应用将替换当前分镜/);
  assert.equal(await state.ai.applyResult(),true);assert.equal(await state.ai.applyResult(),false);assert.equal(state.calls.apply.length,1);
});

test("视频提示词要求显式有效且不重复的镜头，保存时变更目标不提交旧授权",async context=>{
  const gate=deferred();let savingDelayed=false;
  const state=await setup(context,{save:async()=>savingDelayed?gate.promise:true});twoShotFixture(state);
  for(const ids of [undefined,[],["unknown"],["first-shot","first-shot"],["first-shot","unknown"]]){
    await state.ai.show("VIDEO_PROMPT",ids);await state.ai.start();
    assert.equal(state.calls.run.length,0);assert.equal(state.calls.save,0);
  }
  savingDelayed=true;await state.ai.show("VIDEO_PROMPT",["first-shot"]);const starting=state.ai.start();await settle();
  state.document.value.shots[0].visual="保存时新的作者动作";gate.resolve(true);await starting;
  assert.equal(state.calls.run.length,0);assert.match(state.ai.error.value,/保存期间/);
});

test("视频提示词未知提交只恢复原targets和请求键，历史查看保持只读",async context=>{
  let state;state=await setup(context,{run:async(_id,input,_signal,calls)=>{
    if(calls.run.length===1)throw new ApiError("NETWORK","断线",0,null,"");return videoPromptJob(state,input);
  }});twoShotFixture(state);
  await state.ai.show("VIDEO_PROMPT",["second-shot"]);await state.ai.start();
  assert.equal(state.ai.uncertain.value,true);const first=structuredClone(state.calls.run[0].input);
  state.document.value.shots[0].visual="无关镜头新动作";
  await state.ai.show("ASSETS");assert.equal(state.ai.operation.value,"VIDEO_PROMPT");await state.ai.recover();
  assert.deepEqual(state.calls.run[1].input,first);assert.deepEqual(first.targetShotIds,["second-shot"]);
  assert.equal(state.calls.quote.length,1);assert.equal(state.calls.save,1);assert.equal(state.calls.apply.length,0);
  await state.ai.resume(90,{history:true});assert.equal(state.calls.apply.length,0);
});

test("视频提示词应用收据跨刷新识别已应用，正文历史预览继续保留",async context=>{
  let retained,state;state=await setup(context,{run:async(_id,input)=>retained=videoPromptJob(state,input),get:async()=>retained});twoShotFixture(state);
  await state.ai.show("VIDEO_PROMPT",["first-shot"]);await state.ai.start();
  const application=state.ai.application.value,updates=new Map(application.videoPrompts.map(row=>[row.id,row]));
  state.document.value={...state.document.value,shots:state.document.value.shots.map(shot=>updates.has(shot.id)?{...shot,...updates.get(shot.id)}:shot),
    calibrationRecords:[{taskId:90,operation:"VIDEO_PROMPT",sourceScript:script,createdAt:retained.updatedAt,warnings:[]}]};
  await state.ai.resume(90,{history:true});await flush();
  assert.equal(state.ai.appliedTaskIds.value.has(90),true);assert.equal(state.ai.canApply.value,false);assert.equal(await state.ai.applyResult(),false);
  assert.equal(state.calls.apply.length,0);assert.ok(labelled(state.view,"第1镜视频提示词正文"));
});
