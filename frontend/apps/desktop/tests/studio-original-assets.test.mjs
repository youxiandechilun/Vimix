import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { defineComponent, h, ref } from "vue";
import { componentServer, mountComponent, settle } from "./helpers/component-host.mjs";

const server = await componentServer(resolve(import.meta.dirname, ".."));
after(() => server.close());
const bridge = await server.ssrLoadModule("/src/creation/studio-original-assets.ts");
const operation = await server.ssrLoadModule("/src/creation/studio-original-operation.ts");
const native = await server.ssrLoadModule("/src/creation/original-asset-extraction.ts");
const { emptyStudio, readStudio } = await server.ssrLoadModule("/src/creation/studio-document.ts");
const { SCRIPT_STYLE_PRESETS } = await server.ssrLoadModule("/src/creation/visual-presets.ts");
const { useStudioSetupFlow } = await server.ssrLoadModule("/src/composables/use-studio-setup-flow.ts");
const { useStudioAi } = await server.ssrLoadModule("/src/composables/use-studio-ai.ts");
const { modelApi } = await server.ssrLoadModule("/src/api/modules.ts");
const { ApiError } = await server.ssrLoadModule("/src/api/http.ts");
const plain = value => JSON.parse(JSON.stringify(value));
const flush = async () => { for (let n = 0; n < 10; n++) await settle(); };
const item = (id, kind, name, extra = {}) => ({ id, kind, name, description: `${name}用户原设定`, ...extra });
function fixture() {
  const document = emptyStudio();
  document.script = "林夏走进客厅。\n林夏：你好。\n陈舟拿起信封。\n陈舟：请坐。";
  document.settings.visualStyle = "真人现代短剧";
  document.assets = [item("actor", "character", "林夏", { imageUrl: "", referenceImages: [], voiceDescription: "" })];
  return document;
}
const response = JSON.stringify({ characters: [
  { name: "林夏", description: "模型旧描述", voiceDescription: "模型女声" },
  { name: "陈舟", description: "年轻男性，现代便服。", voiceDescription: "稳重男声" },
], scenes: [{ name: "客厅", description: "空镜头，现代公寓客厅。" }], props: [{ name: "信封", description: "白色背景，一封信。" }] });
function job(request, extra = {}) {
  return { taskId: 191, projectId: 8, operation: request.operation, sourceRevision: request.expectedRevision,
    sourceScript: request.originalRequest.sourceScript, status: "RUNNING", textModelId: request.textModelId,
    priceVersionId: request.priceVersionId, isDev: false, result: null, errorCode: null, errorMessage: null,
    createdAt: "2026-10-27T12:00:00Z", updatedAt: "2026-10-27T12:01:00Z", clientRequestId: request.clientRequestId,
    originalRequest: plain(request.originalRequest), ...extra };
}
async function setup(context, overrides = {}) {
  const previous = Object.getOwnPropertyDescriptor(globalThis, "localStorage"), storage = new Map([["vimix.token", "original-assets-test"]]);
  Object.defineProperty(globalThis, "localStorage", { configurable: true, value: {
    getItem: key => storage.get(key) ?? null, setItem: (key, value) => storage.set(key, value), removeItem: key => storage.delete(key),
  } });
  context.after(() => { if (previous) Object.defineProperty(globalThis, "localStorage", previous); else delete globalThis.localStorage; });
  context.mock.method(modelApi, "preferences", async () => [{ kind: "TEXT", selectedModelId: 3, reasoningEffort: "medium",
    options: [{ id: 3, code: overrides.modelKey ?? "deepseek-official-v4-pro", kind: "TEXT", displayName: "真实文字模型", isDev: false,
      priceReady: true, priceVersionId: 7, reasoningEfforts: ["medium"] }] }]);
  const ownerId = ref(101), projectId = ref(8), revision = ref(3), document = ref(fixture());
  const calls = { quote: [], run: [], get: [], recent: [], apply: [], save: 0 };
  const transport = {
    async quote(id, input) { calls.quote.push(plain(input)); return { ...input, modelName: "真实文字模型", priceVersionId: 7,
      rateUncachedInput: 2, rateOutput: 8, rateCacheRead: .5, rateCacheWrite: 2.5, isDev: false }; },
    async run(id, input) { calls.run.push(plain(input)); return overrides.run ? overrides.run(input, calls) : job(input); },
    async get(id, taskId) { calls.get.push(taskId); return overrides.get ? overrides.get(calls.run.at(-1)) : job(calls.run.at(-1)); },
    async recent(id) { calls.recent.push(id); return overrides.recent ? overrides.recent() : []; },
  };
  let ai, flow;
  const flowCalls = { images: 0, ready: 0, errors: [] };
  const Harness = defineComponent({ setup() {
    ai = useStudioAi({ ownerId, projectId, revision, document, transport, pollIntervalMs: overrides.pollIntervalMs ?? 0, preferOriginalAssets: true,
      save: async () => { calls.save++; revision.value++; return true; },
      apply: async (application, task) => {
        calls.apply.push({ application: plain(application), task: plain(task) });
        if(overrides.withFlow)document.value={...document.value,assets:application.assets,beats:application.beats,analysedScript:application.sourceScript};
      } });
    if (overrides.withFlow) flow = useStudioSetupFlow({ ownerId, projectId, document, ready: ref(true), ai,
      images: { running: ref(false), hasPending: ref(false), error: ref(""),
        start: async () => {
          flowCalls.images++;
          document.value={...document.value,assets:document.value.assets.map((asset,index)=>({...asset,assetId:1000+index,imageUrl:`/actual-setting-${index}.png`,imageSource:"GENERATED"}))};
          return true;
        }, resume: async () => true, stop() {} },
      onReady: () => flowCalls.ready++, onError: message => flowCalls.errors.push(message) });
    return () => h("div");
  } });
  await mountComponent(context, Harness, {});
  return { ai, flow, flowCalls, ownerId, projectId, revision, document, calls, storage };
}

test("识别桥将全部原风格值还原为原presetId，自定义原文逐字保留", () => {
  for (const style of SCRIPT_STYLE_PRESETS.filter(style => style.key !== "custom")) {
    const document = fixture(); document.settings.visualStyle = style.value;
    const request = bridge.freezeOriginalAssetsRequest(document, 8, 3, "original_assets_001");
    assert.deepEqual(request.input.project.visualStyle, { presetId: style.key, customPrompt: "" });
    assert.deepEqual({ system: request.system, content: request.content, maxOutputTokens: request.maxOutputTokens },
      (({ system, content, maxOutputTokens }) => ({ system, content, maxOutputTokens }))(native.buildOriginalAssetRequest(request.input.project, "")));
  }
  const document = fixture(); document.settings.visualStyle = "  水墨纸张\n保留留白  ";
  const request = bridge.freezeOriginalAssetsRequest(document, 8, 3, "original_assets_002");
  assert.deepEqual(request.input.project.visualStyle, { presetId: "custom", customPrompt: document.settings.visualStyle });
});

test("冻结识别请求深拷贝全资料，并以真实模型code选择原fast分支和输出上限", () => {
  const document = fixture(), before = plain(document);
  const request = bridge.freezeOriginalAssetsRequest(document, 8, 3, "original_assets_003", "deepseek-official-v4-pro");
  document.assets[0].description = "后来设定"; document.settings.visualStyle = "后来风格";
  assert.equal(request.mode, "asset-extraction-fast"); assert.equal(request.maxOutputTokens, 32768);
  assert.deepEqual(request.sourceAssets, before.assets); assert.deepEqual(request.sourceSettings, before.settings);
  assert.equal(request.input.project.characters[0].description, before.assets[0].description);
  bridge.validateFrozenOriginalAssetsRequest(request, { projectId: 8, modelId: 3, requestKey: "original_assets_003", sourceScript: before.script });
  const general = bridge.freezeOriginalAssetsRequest(fixture(), 8, 3, "original_assets_004", "other");
  assert.equal(general.mode, "asset-extraction-single"); assert.equal(general.maxOutputTokens, 8192);
});

test("恢复校验拒绝错项目/模型/key/剧本和被改动的原system/content/modelcode/token/快照", () => {
  const request = bridge.freezeOriginalAssetsRequest(fixture(), 8, 3, "original_assets_005", "other");
  for (const expected of [{ projectId: 9 }, { modelId: 4 }, { requestKey: "different_001" }, { sourceScript: "改稿" }])
    assert.throws(() => bridge.validateFrozenOriginalAssetsRequest(request, expected));
  const edits = [r => r.system += "追加", r => r.content += " ", r => r.maxOutputTokens++, r => r.modelKey = "deepseek-official-v4-pro",
    r => r.sourceAssets[0].description += "篡改", r => r.input.project.characters[0].imageUrl = "/changed.png", r => r.input.project.id = "0"];
  for (const edit of edits) { const changed = plain(request); edit(changed); assert.throws(() => bridge.validateFrozenOriginalAssetsRequest(changed)); }
});

test("实际识别应用以冻结mC规范化和当前su合并，等待期间成品/参考图/锁定/手工新增完整保留", () => {
  const document = fixture(), request = bridge.freezeOriginalAssetsRequest(document, 8, 3, "original_assets_006");
  Object.assign(document.assets[0], { description: "用户等待期间的设定", imageUrl: "/uploaded.png", imageSource: "UPLOAD", assetId: 29,
    referenceImages: ["/library-ref.png"], referenceAssetIds: [30], voiceDescription: "用户已固定声线", identityLocked: true });
  document.assets.push(item("manual-prop", "prop", "用户新增物品", { imageUrl: "/manual.png", imageSource: "LIBRARY", assetId: 31 }));
  document.settings.aspectRatio = "16:9"; document.settings.durationSeconds = 30;
  const before = plain(document), frozen = plain(request), result = bridge.applyOriginalAssetsResponse(document, request, response);
  assert.deepEqual(result.assets.find(asset => asset.id === "actor"), before.assets[0]);
  assert.deepEqual(result.assets.find(asset => asset.id === "manual-prop"), before.assets[1]);
  assert.equal(result.addedAssets, 3); assert.equal(result.updatedAssets, 0); assert.ok(result.beats.length);
  assert.equal(result.assets.find(asset => asset.name === "陈舟").layoutStyle, "三视图");
  readStudio({ ...document, assets: result.assets, beats: result.beats, analysedScript: document.script });
  assert.deepEqual(plain(document), before); assert.deepEqual(request, frozen);
});

test("只有剧本或画面风格变化阻止旧识别应用，非法回包保持原稿和原回包", () => {
  const source = fixture(), request = bridge.freezeOriginalAssetsRequest(source, 8, 3, "original_assets_007");
  for (const edit of [d => d.script += "新台词", d => d.settings.visualStyle = "水墨"]) {
    const document = plain(source); edit(document); const before = plain(document);
    assert.throws(() => bridge.applyOriginalAssetsResponse(document, request, response), /剧本或画面风格已变化/);
    assert.deepEqual(document, before);
  }
  const before = plain(source);
  for (const raw of ["not json", '{"characters":[],"scenes":[],"props":[]}']) assert.throws(() => bridge.applyOriginalAssetsResponse(source, request, raw));
  assert.deepEqual(source, before); assert.equal(request.content, bridge.freezeOriginalAssetsRequest(source, 8, 3, "original_assets_007").content);
});

test("本地姓名占位的空描述由平台AI补全人物场景物品，完整声线同步补入",()=>{
  const document=fixture();document.assets=[item("actor","character","林夏",{description:"",voiceDescription:""}),item("room","scene","客厅",{description:""}),item("letter","prop","信封",{description:""})];
  const request=bridge.freezeOriginalAssetsRequest(document,8,3,"empty_placeholders_001"),before=plain(document);
  const result=bridge.applyOriginalAssetsResponse(document,request,response);
  assert.match(result.assets.find(asset=>asset.id==="actor").description,/模型旧描述/);
  assert.equal(result.assets.find(asset=>asset.id==="actor").voiceDescription,"模型女声");
  assert.match(result.assets.find(asset=>asset.id==="room").description,/现代公寓客厅/);
  assert.match(result.assets.find(asset=>asset.id==="letter").description,/一封信/);
  assert.equal(result.updatedAssets,3);assert.deepEqual(document,before);
});

test("等待期间用户填写的描述和声线及上传锁定图不被空占位修复覆盖",()=>{
  const document=fixture();document.assets[0].description="";document.assets[0].voiceDescription="";
  const request=bridge.freezeOriginalAssetsRequest(document,8,3,"empty_placeholders_002");
  Object.assign(document.assets[0],{description:"用户自己指定的蓝色外套",voiceDescription:"用户选择的声线",imageSource:"UPLOAD",imageUrl:"/user.png",assetId:41,identityLocked:true});
  const current=plain(document.assets[0]),result=bridge.applyOriginalAssetsResponse(document,request,response);
  assert.deepEqual(result.assets.find(asset=>asset.id==="actor"),current);
});

test("旧空占位自动生成的图在AI描述补齐后失效，原候选保留并由正常队列重新制作",()=>{
  const document=fixture();Object.assign(document.assets[0],{description:"",voiceDescription:"",imageSource:"GENERATED",imageUrl:"/old-auto.png",assetId:42,imageCandidateId:142,identityLocked:true});
  const request=bridge.freezeOriginalAssetsRequest(document,8,3,"empty_placeholders_003"),before=plain(document);
  const result=bridge.applyOriginalAssetsResponse(document,request,response),asset=result.assets.find(asset=>asset.id==="actor");
  assert.match(asset.description,/模型旧描述/);assert.equal(asset.voiceDescription,"模型女声");
  for(const field of["assetId","imageUrl","imageCandidateId","imageSource","identityLocked"])assert.equal(asset[field],undefined,field);
  assert.deepEqual(document,before,"原文件和候选不由合并函数删除");
});

test("原operation桥实际应用ASSETS原解析，不把模型回复改写成自创识别schema", async () => {
  const document = fixture(), request = bridge.freezeOriginalAssetsRequest(document, 8, 3, "original_assets_008");
  const raw = `说明\n\`\`\`json\n${response}\n\`\`\``, task = job({ operation: "ORIGINAL_ASSETS", expectedRevision: 3, textModelId: 3, priceVersionId: 7,
    clientRequestId: request.singleRequestKey, originalRequest: request }, { status: "SUCCEEDED", result: { originalResponse: raw } });
  const application = await operation.originalStudioApplication(document, task);
  assert.equal(application.operation, "ORIGINAL_ASSETS"); assert.equal(application.sourceScript, document.script);
  assert.ok(application.assets.some(asset => asset.name === "陈舟")); assert.equal(task.result.originalResponse, raw);
  const changed = plain(task); changed.originalRequest.system += "偷偷改写";
  await assert.rejects(operation.originalStudioApplication(document, changed), /消息已改变/);
});

test("preferOriginalAssets实际启动原识别，原请求冻结且只应用一次，不再发新任务", async context => {
  const state = await setup(context, { run: input => job(input, { status: "SUCCEEDED", result: { originalResponse: response } }) });
  await state.ai.show("ASSETS"); assert.equal(state.ai.operation.value, "ORIGINAL_ASSETS");
  await state.ai.start(); await flush();
  assert.equal(state.calls.run.length, 1); const request = state.calls.run[0];
  assert.equal(request.operation, "ORIGINAL_ASSETS"); assert.equal(request.originalRequest.mode, "asset-extraction-fast");
  assert.equal(request.originalRequest.maxOutputTokens, 32768); assert.equal(request.originalRequest.singleRequestKey, request.clientRequestId);
  assert.ok(state.ai.canApply.value, state.ai.resultError.value); assert.equal(await state.ai.applyResult(), true);
  assert.equal(await state.ai.applyResult(), false); assert.equal(state.calls.apply.length, 1); assert.equal(state.calls.run.length, 1);
});

test("真实轮询完成后能合并等待期间上传/锁定/新增，改风格则保留回包不可覆盖", async context => {
  const state = await setup(context, { get: input => job(input, { status: "SUCCEEDED", result: { originalResponse: response } }) });
  await state.ai.show("ASSETS"); await state.ai.start();
  Object.assign(state.document.value.assets[0], { imageUrl: "/just-uploaded.png", assetId: 18, identityLocked: true, voiceDescription: "固定声线" });
  state.document.value.assets.push(item("new-prop", "prop", "自己上传的手表", { imageUrl: "/watch.png", imageSource: "LIBRARY" }));
  await state.ai.resume(191); await flush();
  assert.ok(state.ai.canApply.value, state.ai.resultError.value);
  const originalStyle = state.document.value.settings.visualStyle;
  state.document.value.settings.visualStyle = "改为水墨"; await flush();
  assert.equal(state.ai.canApply.value, false); assert.match(state.ai.resultError.value, /剧本或画面风格已变化/);
  assert.equal(await state.ai.applyResult(), false); assert.equal(state.calls.apply.length, 0); assert.equal(state.calls.run.length, 1);
  assert.equal(state.ai.activeJob.value.result.originalResponse, response);
  state.document.value.settings.visualStyle = originalStyle; await flush();
  assert.ok(state.ai.canApply.value, state.ai.resultError.value); assert.equal(await state.ai.applyResult(), true);
  const application = state.calls.apply[0].application;
  assert.deepEqual(application.assets.find(asset => asset.id === "actor"), plain(state.document.value.assets[0]));
  assert.deepEqual(application.assets.find(asset => asset.id === "new-prop"), plain(state.document.value.assets[1]));
  assert.equal(state.calls.run.length, 1);
  state.document.value.settings.visualStyle = "应用后继续改为水墨"; await flush();
  assert.equal(state.ai.resultError.value, ""); assert.equal(state.ai.canApply.value, false);
  assert.equal(await state.ai.applyResult(), false); assert.equal(state.calls.apply.length, 1); assert.equal(state.calls.run.length, 1);
  assert.equal(state.ai.activeJob.value.result.originalResponse, response);
});

test("识别提交断线后只恢复同一冻结key，后来的资产变化不会触发重复付费", async context => {
  const state = await setup(context, { run: (input, calls) => {
    if (calls.run.length === 1) throw new ApiError("NETWORK", "断线", 0, null, "");
    return job(input, { status: "SUCCEEDED", result: { originalResponse: response } });
  } });
  await state.ai.show("ASSETS"); await state.ai.start(); assert.equal(state.ai.uncertain.value, true);
  const first = plain(state.calls.run[0]); state.document.value.assets[0].imageUrl = "/later.png";
  await state.ai.recover(); await flush(); assert.equal(state.calls.run.length, 2);
  assert.deepEqual(state.calls.run[1], first); assert.ok(state.ai.canApply.value, state.ai.resultError.value);
});

test("真实AI控制器和一键流程等待原回包校验，成功后自动应用并进入图片队列", async context => {
  const state = await setup(context, { withFlow: true,
    run: input => job(input, { status: "SUCCEEDED", result: { originalResponse: response } }) });
  await state.flow.start(); await flush();
  assert.deepEqual(state.flowCalls.errors, []); assert.equal(state.flow.error.value, "");
  assert.equal(state.ai.open.value,false,"一键制作不自动打开任务弹窗");
  assert.equal(state.calls.run.length, 1); assert.equal(state.calls.run[0].operation, "ORIGINAL_ASSETS");
  assert.equal(state.calls.apply.length, 1); assert.equal(state.ai.preparingResult.value, false);
  assert.equal(state.flowCalls.images, 1); assert.equal(state.flowCalls.ready, 1);
  assert.equal(state.flow.running.value, false); assert.equal(state.flow.pending.value, false);
});

test("关闭任务窗口后继续只读轮询，后台完成可直接应用且不重复生成",async context=>{
  const state=await setup(context,{pollIntervalMs:5,get:input=>job(input,{status:"SUCCEEDED",result:{originalResponse:response}})});
  await state.ai.show("ASSETS",undefined,{background:true});await state.ai.start();
  assert.equal(state.ai.open.value,false);state.ai.reveal();state.ai.close();
  const deadline=Date.now()+2000;
  while(state.ai.activeJob.value?.status!=="SUCCEEDED"&&Date.now()<deadline)await new Promise(resolve=>setTimeout(resolve,10));
  await flush();assert.equal(state.ai.activeJob.value.status,"SUCCEEDED");assert.equal(state.ai.open.value,false);
  assert.equal(state.calls.run.length,1);assert.ok(state.calls.get.length>=1);
  assert.equal(await state.ai.applyResult(),true);assert.equal(state.calls.apply.length,1);
});

test("再次打开同一描述目标免费恢复已完成结果，不创建第二次请求",async context=>{
  let latest;
  const state=await setup(context,{recent:()=>latest?[latest]:[],run:input=>{
    const target=input.originalRequest.input.target;
    latest=job(input,{status:"SUCCEEDED",result:{originalResponse:JSON.stringify({characters:[{name:target.name,description:"青年女性，身形纤细，圆脸，平直眉毛，深色杏眼，鼻梁小巧；黑色齐肩短发，穿浅灰色长袖上衣、深蓝长裤与黑色平底鞋。单人完整全身，自然站姿，清晰五官和服装材质，真实摄影质感。"}],scenes:[],props:[]})},
      targetAsset:{id:target.id,kind:"character",name:target.name,description:target.description}});
    return latest;
  }});
  await state.ai.show("ASSET_DESCRIPTION","actor",{background:true});await state.ai.start();await flush();
  assert.equal(state.calls.run.length,1);assert.equal(state.ai.canApply.value,true,state.ai.resultError.value || state.ai.error.value);state.ai.close();
  await state.ai.show("ASSET_DESCRIPTION","actor",{background:true});await flush();
  assert.equal(state.ai.activeJob.value.taskId,latest.taskId);assert.equal(state.ai.canStart.value,false);
  assert.equal(state.calls.run.length,1);assert.equal(state.ai.open.value,false);
});
