import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { effectScope, nextTick, ref } from "vue";
import { createServer } from "vite";

const root = resolve(import.meta.dirname, "..");
const server = await createServer({ root, configFile: false, appType: "custom", logLevel: "silent",
  resolve: { alias: { "@": resolve(root, "src") } }, server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true } });
after(() => server.close());
const { useMediaStudio, readMediaDraft, mediaStudioApi, migrateNewMediaDrafts } = await server.ssrLoadModule("/src/components/studio/use-media-studio.ts");
const { assetApi, modelApi, workApi, workbenchApi } = await server.ssrLoadModule("/src/api/modules.ts");
const { creativeApi } = await server.ssrLoadModule("/src/api/creative.ts");
const { ApiError } = await server.ssrLoadModule("/src/api/http.ts");
const settle = async () => { await nextTick(); await new Promise(resolve => setImmediate(resolve)); };
const deferred = () => { let resolve; const promise = new Promise(yes => { resolve = yes; }); return { promise, resolve }; };
const preferences = () => ["IMAGE", "VIDEO"].map((kind, i) => ({ kind, selectedModelId: i + 1, status: "OK", effective: { id: i + 1, priceReady: true, maxDurationSeconds: 10, videoInputCapabilities: { firstFrame: true, maxReferenceImages: 7, referenceImagesWithFirstFrame: true, referenceImagesWithoutFirstFrame: true, referenceImagesReady: true, unavailableReason: null }, inputTypes: ["text", "image"] }, options: [] }));
const plan = (id = 5, projectId = 8, status = "DRAFT") => ({ plan: { id, projectId, status, outputKind: "IMAGE", aspectRatio: "1:1" }, shots: [{ id: 1, prompt: "原图描述", durationMs: 5000 }], shotAssets: { 1: [] } });
const estimate = (id, stage, overrides = {}) => ({ planVersionId: id, stage, totalMicro: "1000000", shortfallMicro: "0", availableMicro: "9000000", blockers: [],
  lines: [{ kind: stage === "IMAGES" ? "IMAGE" : "VIDEO", modelId: stage === "IMAGES" ? 1 : 2, modelName: "内存测试模型", units: 1, unitPriceMicro: "1000000", subtotalMicro: "1000000" }],
  units: [{ stepNo: 1, stepType: stage === "IMAGES" ? "IMAGE" : "VIDEO", shotId: 1, shotNo: 1, method: stage === "IMAGES" ? "TEXT_TO_IMAGE" : "TEXT_TO_VIDEO", inputCandidateId: null, inputAssetId: null, referenceAssetIds: [] }], ...overrides });
let userSequence = 30000;

async function setup(context, options = {}) {
  const values = new Map([["vimix.token", "media-studio-test"]]);
  const previous = Object.getOwnPropertyDescriptor(globalThis, "localStorage");
  Object.defineProperty(globalThis, "localStorage", { configurable: true, value: { getItem: key => values.get(key) ?? null, setItem: (key, value) => values.set(key, value) } });
  context.after(() => { if (previous) Object.defineProperty(globalThis, "localStorage", previous); else delete globalThis.localStorage; });
  context.mock.method(modelApi, "preferences", async () => preferences());
  context.mock.method(creativeApi, "studioHistory", async () => ({ candidates: [], total: 0 }));
  let completed = null;
  context.mock.method(workbenchApi, "studioMessages", async () => completed ? [{ createdAt: new Date().toISOString(), task: { id: 60000 + completed.planId,
    status: "SUCCEEDED", generationStage: completed.stage, planVersionId: completed.planId, candidates: [{ id: 70000 + completed.planId,
      kind: completed.stage === "IMAGES" ? "IMAGE" : "VIDEO", title: "内存生成结果", status: "AVAILABLE", planVersionId: completed.planId,
      shotId: 1, shotNo: 1, url: "/memory-result", isDev: false }] } }] : []);
  context.mock.method(workbenchApi, "quote", async (id, stage) => estimate(id, stage));
  context.mock.method(workbenchApi, "confirm", async (planId, _key, _total, stage) => { completed = { planId, stage }; return { id: 60000 + planId, status: "SUCCEEDED" }; });
  context.mock.method(workbenchApi, "plan", async id => plan(id));
  context.mock.method(assetApi, "get", async id => ({ asset: { id, name: `图片${id}`, assetType: "IMAGE", url: `/asset-${id}` } }));
  const ownerId = ref(++userSequence), projectId = ref(options.projectId === undefined ? 8 : options.projectId), mode = ref(options.mode ?? "image");
  const scope = effectScope();
  const state = scope.run(() => useMediaStudio({ ownerId, projectId, mode }));
  context.after(() => scope.stop());
  await settle();
  return { ...state, scope, ownerId, projectId, mode, values };
}

test("损坏草稿采用安全缺省，参考图删除或重加后连续编号", async context => {
  assert.equal(readMediaDraft("broken", "image").aspectRatio, "1:1");
  const bad = readMediaDraft(JSON.stringify({ referenceAssetIds: [5, 5, -1, 6, "7"], referenceLabels: { 5: "图片2", 6: "图片2" }, durationSeconds: -3 }), "video");
  assert.deepEqual(bad.referenceAssetIds, [5, 6]);
  assert.deepEqual(Object.values(bad.referenceLabels), ["图片1", "图片2"]);
  const state = await setup(context);
  state.setReferences([11, 12]); state.setReferences([12]); state.setReferences([12, 13]);
  assert.equal(state.draft.value.referenceLabels[12], "图片1");
  assert.equal(state.draft.value.referenceLabels[13], "图片2");
  state.setReferences([]); state.setReferences([14]);
  assert.equal(state.draft.value.referenceLabels[14], "图片1");
});

test("调整参考图时引用随原素材重编号，删除后失效标记不能误指新图并可保存恢复", async context => {
  const calls = [];
  context.mock.method(mediaStudioApi, "prepare", async (...args) => { calls.push(args); return plan(); });
  const state = await setup(context);
  state.setReferences([11, 12, 13]);
  state.draft.value.description = "@图片1牵着@图片2，在@图片3前转身";
  state.setReferences([13, 12, 11]);
  assert.equal(state.draft.value.description, "@图片3牵着@图片2，在@图片1前转身");
  state.setReferences([13, 11]);
  assert.equal(state.draft.value.description, "@图片2牵着@失效2，在@图片1前转身");
  state.setReferences([13, 11, 14]);
  assert.equal(state.draft.value.description, "@图片2牵着@失效2，在@图片1前转身");
  await settle();
  assert.equal(await state.prepare(), false);
  assert.match(state.error.value, /已移除/);
  assert.equal(calls.length, 0);
  const saved = readMediaDraft(JSON.stringify(state.draft.value), "image");
  assert.equal(saved.description, state.draft.value.description);
  assert.deepEqual(saved.referenceAssetIds.map(id => saved.referenceLabels[id]), ["图片1", "图片2", "图片3"]);
  state.draft.value.description = "@图片2牵着@图片3，在@图片1前转身";
  assert.equal(state.error.value, "");
  assert.equal(await state.prepare(), true);
  assert.deepEqual(calls[0][1].referenceAssetIds, [13, 11, 14]);
  assert.match(calls[0][1].prompt, /图2牵着图3，在图1前转身/);
});

test("历史稀疏编号重排时保留原素材指向，歧义编号不会静默指向新图", () => {
  const old = readMediaDraft(JSON.stringify({ description: "@图片3 和 @图片7", referenceAssetIds: [11, 12], referenceLabels: { 11: "图片3", 12: "图片7" } }), "video");
  assert.equal(old.description, "@图片1 和 @图片2");
  const ambiguous = readMediaDraft(JSON.stringify({ description: "@图片2", referenceAssetIds: [11, 12], referenceLabels: { 11: "图片2", 12: "图片2" } }), "video");
  assert.equal(ambiguous.description, "@失效2");
});

test("新项目迁移两个非活跃媒体草稿，保留原稿/既有目标，移除旧方案身份并报告存储失败", () => {
  const source = JSON.stringify({ description: "原图片稿", preparedPlanId: 91, preparedSignature: "old-plan" });
  const values = new Map([["vimix.studio.media.v1:1:new:image", source], ["vimix.studio.media.v1:1:new:video", JSON.stringify({ description: "视频原稿" })]]);
  const storage = { getItem: key => values.get(key) ?? null, setItem: (key, value) => { if (key.endsWith(":video")) throw Error("quota"); values.set(key, value); } };
  const result = migrateNewMediaDrafts(1, 10, storage);
  assert.deepEqual(result, { copied: ["image"], failed: ["video"] });
  assert.equal(values.get("vimix.studio.media.v1:1:new:image"), source);
  const target = JSON.parse(values.get("vimix.studio.media.v1:1:10:image"));
  assert.equal(target.description, "原图片稿");
  assert.equal(target.preparedPlanId, null);
  assert.equal(target.preparedSignature, "");
  values.set("vimix.studio.media.v1:1:20:image", "既有目标草稿");
  migrateNewMediaDrafts(1, 20, storage);
  assert.equal(values.get("vimix.studio.media.v1:1:20:image"), "既有目标草稿");
  migrateNewMediaDrafts(2, 10, storage);
  assert.equal(values.has("vimix.studio.media.v1:2:10:image"), false);
});

test("草稿按用户项目模式隔离；新建项目携带未提交描述和引用", async context => {
  const state = await setup(context, { projectId: null });
  state.draft.value.description = "尚未发送的画面"; state.setReferences([11]);
  state.projectId.value = 8;
  assert.equal(state.draft.value.description, "尚未发送的画面");
  assert.deepEqual(state.draft.value.referenceAssetIds, [11]);
  state.mode.value = "video";
  assert.equal(state.draft.value.description, "");
  state.draft.value.description = "视频的描述";
  state.mode.value = "image";
  assert.equal(state.draft.value.description, "尚未发送的画面");
  const first = state.ownerId.value;
  state.ownerId.value = ++userSequence;
  assert.equal(state.draft.value.description, "");
  state.ownerId.value = first;
  assert.equal(state.draft.value.description, "尚未发送的画面");
});

test("视频输入方式兼容旧稿，有图才可准备参考图方案，删除最后一张不伪切文字模式", async context => {
  assert.equal(readMediaDraft(JSON.stringify({ referenceAssetIds: [11] }), "video").firstFrameAssetId, 11);
  assert.deepEqual(readMediaDraft(JSON.stringify({ referenceAssetIds: [11] }), "video").referenceAssetIds, []);
  assert.equal(readMediaDraft(JSON.stringify({ videoInputVersion: 2, referenceAssetIds: [11] }), "video").inputMode, "reference");
  assert.equal(readMediaDraft(JSON.stringify({ inputMode: "text", referenceAssetIds: [11] }), "video").inputMode, "text");
  const inactive = readMediaDraft(JSON.stringify({ inputMode: "text", referenceAssetIds: [11], description: "保留@图片1作为草稿" }), "video");
  assert.equal(inactive.firstFrameAssetId, null);
  assert.deepEqual(inactive.referenceAssetIds, [11]);
  assert.equal(inactive.description, "保留@图片1作为草稿");
  const state = await setup(context, { mode: "video" });
  state.draft.value.description = "人物缓慢转头";
  state.setInputMode("reference");
  assert.equal(state.referenceRequired.value, true);
  assert.equal(state.canPrepare.value, false);
  assert.equal(await state.prepare(), false);
  assert.match(state.error.value, /至少一张参考图/);
  state.setReferences([11]);
  assert.equal(state.draft.value.inputMode, "reference");
  assert.equal(state.referenceRequired.value, false);
  assert.equal(state.canPrepare.value, false);
  await settle();
  assert.equal(state.canPrepare.value, true);
  state.setReferences([]);
  assert.equal(state.draft.value.inputMode, "reference");
  assert.equal(state.canPrepare.value, false);
  state.setInputMode("text");
  assert.equal(state.canPrepare.value, true);
  state.mode.value = "image"; state.mode.value = "video";
  assert.equal(state.draft.value.inputMode, "text");
});

test("复用旧单图视频保持首帧语义，新版独立首帧和辅助参考分别恢复", async context => {
  let source = { ...plan(), shots: [{ id: 1, prompt: "人物转身", durationMs: 5000, generationMethod: "IMAGE_TO_VIDEO" }], shotAssets: { 1: [11] } };
  const state = await setup(context, { mode: "video" });
  workbenchApi.plan.mock.mockImplementation(async () => source);
  await state.reuseResult({ planVersionId: 5, shotId: 1 });
  assert.equal(state.draft.value.firstFrameAssetId, 11);
  assert.deepEqual(state.draft.value.referenceAssetIds, []);
  assert.equal(state.draft.value.inputMode, "text");
  await settle();
  source = { ...source, firstFrameAssets: { 1: 12 }, shotAssets: { 1: [13] } };
  await state.reuseResult({ planVersionId: 5, shotId: 1 });
  assert.equal(state.draft.value.firstFrameAssetId, 12);
  assert.deepEqual(state.draft.value.referenceAssetIds, [13]);
  assert.equal(state.draft.value.inputMode, "reference");
});

test("文字创作保留图片草稿但不提交图片，图片提及需显式切参考方式", async context => {
  const calls = [];
  context.mock.method(mediaStudioApi, "prepare", async (projectId, body) => { calls.push(body); return plan(5, projectId); });
  const state = await setup(context, { mode: "video" });
  state.setReferences([11]); state.draft.value.description = "保持主体外观，镜头缓慢向前";
  state.setInputMode("text");
  assert.equal(await state.prepare(), true);
  assert.deepEqual(calls[0].referenceAssetIds, []);
  assert.deepEqual(state.draft.value.referenceAssetIds, [11]);
  state.draft.value.description = "@图片1 缓慢转头";
  assert.equal(await state.prepare(), false);
  assert.match(state.error.value, /文字创作不使用参考图/);
  assert.equal(calls.length, 1);
  state.setInputMode("reference");
  assert.equal(await state.prepare(), true);
  assert.deepEqual(calls[1].referenceAssetIds, [11]);
  assert.match(calls[1].prompt, /图1/);
  const owner = state.ownerId.value;
  state.ownerId.value = ++userSequence;
  assert.equal(state.draft.value.inputMode, "text");
  state.ownerId.value = owner;
  assert.equal(state.draft.value.inputMode, "reference");
});

test("点击生成图片编译引用和风格后直接按当前报价提交，不暴露旧确认入口", async context => {
  const calls = [];
  context.mock.method(mediaStudioApi, "prepare", async (...args) => { calls.push(args); return plan(); });
  const state = await setup(context);
  state.setReferences([11, 12]); state.setReferences([12]);
  state.draft.value.description = "@图片1 站在窗边";
  state.draft.value.style = "水彩质感"; state.draft.value.count = 2;
  await settle();
  assert.equal(await state.prepare(), true);
  assert.equal(calls.length, 1);
  assert.equal(calls[0][0], 8);
  assert.equal(calls[0][1].kind, "IMAGE");
  assert.equal(calls[0][1].count, 2);
  assert.ok(calls[0][1].prompt.includes("图1 站在窗边"));
  assert.ok(calls[0][1].prompt.includes("水彩质感"));
  assert.equal(state.confirmOpen, undefined);
  assert.equal(state.preparedPlanId, undefined);
  assert.equal(state.confirmed, undefined);
  assert.equal(workbenchApi.confirm.mock.calls.length, 1);
  const submitted = workbenchApi.confirm.mock.calls[0].arguments;
  assert.equal(submitted[0], 5); assert.equal(submitted[2], "1000000"); assert.equal(submitted[3], "IMAGES");
  assert.deepEqual(submitted[4], []); assert.deepEqual(submitted[5], { imageModelId: 1 });
});

test("视频直传只需支持图片的视频模型，旧方案方法或画幅不匹配时重新准备", async context => {
  const state = await setup(context, { mode: "video" });
  state.preferences.value = [
    { kind: "IMAGE", selectedModelId: null, effective: null, options: [] },
    { kind: "VIDEO", selectedModelId: 2, effective: { id: 2, priceReady: true, maxDurationSeconds: 10, videoInputCapabilities: { firstFrame: true, maxReferenceImages: 7, referenceImagesWithFirstFrame: true, referenceImagesWithoutFirstFrame: true, referenceImagesReady: true, unavailableReason: null }, inputTypes: ["text", "image"] }, options: [] },
  ];
  state.setReferences([11]); state.draft.value.description = "起身跳舞"; state.draft.value.aspectRatio = "16:9";
  await settle();
  assert.equal(state.modelBlocked.value, false);
  assert.equal(state.canPrepare.value, true);
  const calls=[];
  context.mock.method(mediaStudioApi,"prepare",async (_id,body)=>{calls.push(body);return {plan:{id:51,projectId:8,status:"DRAFT",outputKind:"VIDEO",aspectRatio:"16:9"},shots:[{id:1,generationMethod:"IMAGE_TO_VIDEO"}],shotAssets:{1:[11]}};});
  context.mock.method(workbenchApi,"plan",async()=>({plan:{id:50,projectId:8,status:"DRAFT",outputKind:"VIDEO",aspectRatio:"9:16"},shots:[{id:1,generationMethod:"TEXT_TO_VIDEO"}],shotAssets:{1:[11]}}));
  state.draft.value.preparedPlanId=50;
  state.draft.value.preparedSignature=JSON.stringify({...state.draft.value,preparedPlanId:undefined,preparedSignature:undefined,submission:undefined});
  assert.equal(await state.prepare(),true);
  assert.equal(calls.length,1);
  assert.equal(calls[0].aspectRatio,"16:9");
  assert.deepEqual(calls[0].referenceAssetIds,[11]);
  assert.equal(workbenchApi.confirm.mock.calls[0].arguments[0],51);
  assert.equal(workbenchApi.confirm.mock.calls[0].arguments[3],"DIRECT_VIDEO");
  state.preferences.value[1].effective.inputTypes=["text"];
  assert.equal(state.modelBlocked.value,true);
});

test("参考图按当前协议上限校验，超限保留草稿直到用户调整", async context => {
  const state=await setup(context,{mode:"video"});
  state.preferences.value[1].effective.videoInputCapabilities.maxReferenceImages = 1;
  state.setReferences([11,12]); state.draft.value.description="人物转身";
  await settle();
  assert.equal(state.canPrepare.value,false);
  assert.match(state.referenceBlocker.value,/最多支持 1 张/);
  assert.equal(await state.prepare(),false);
  state.setReferences([12]); await settle();
  assert.equal(state.canPrepare.value,true);
});

test("首帧和七张辅助参考独立保存与提交，文字模式仍提交首帧但保留辅助图", async context => {
  const state = await setup(context, { mode: "video" });
  const calls = [];
  context.mock.method(mediaStudioApi, "prepare", async (_id, body) => { calls.push(body); return plan(); });
  state.preferences.value[0].effective = null;
  state.draft.value.description = "人物起身跳舞";
  state.setFirstFrame(11); await settle();
  assert.equal(state.draft.value.inputMode, "text");
  assert.equal(state.canPrepare.value, true);
  assert.equal(await state.prepare(), true);
  assert.equal(calls[0].firstFrameAssetId, 11);
  assert.deepEqual(calls[0].referenceAssetIds, []);
  state.setReferences([12, 13, 14, 15, 16, 17, 18]); await settle();
  assert.equal(state.canPrepare.value, true);
  assert.equal(await state.prepare(), true);
  assert.equal(calls[1].firstFrameAssetId, 11);
  assert.deepEqual(calls[1].referenceAssetIds, [12, 13, 14, 15, 16, 17, 18]);
  state.setInputMode("text");
  assert.equal(await state.prepare(), true);
  assert.equal(calls[2].firstFrameAssetId, 11); assert.deepEqual(calls[2].referenceAssetIds, []);
  const restored = readMediaDraft(JSON.stringify(state.draft.value), "video");
  assert.equal(restored.firstFrameAssetId, 11); assert.equal(restored.referenceAssetIds.length, 7);
  state.setFirstFrame(null); assert.equal(state.draft.value.referenceAssetIds.length, 7);
});

test("能力和实际传输限制分别阻止不支持的参考图组合，不静默删除所选图片", async context => {
  const state = await setup(context, { mode: "video" });
  state.draft.value.description = "人物转身";
  state.setFirstFrame(11); state.setReferences([12]); await settle();
  const cap = state.preferences.value[1].effective.videoInputCapabilities;
  cap.referenceImagesWithFirstFrame = false;
  assert.match(state.referenceBlocker.value, /不支持首帧图和参考图同时/);
  assert.equal(await state.prepare(), false);
  state.setFirstFrame(null); cap.referenceImagesWithoutFirstFrame = false;
  assert.match(state.referenceBlocker.value, /还需指定首帧图/);
  cap.referenceImagesWithoutFirstFrame = true; cap.referenceImagesReady = false; cap.unavailableReason = "当前协议需要公网可访问的参考图地址";
  assert.match(state.referenceBlocker.value, /公网可访问/);
  assert.deepEqual(state.draft.value.referenceAssetIds, [12]);
  cap.referenceImagesReady = true; state.setFirstFrame(12);
  assert.match(state.referenceBlocker.value, /无需重复添加/);
  state.setInputMode("text"); await settle();
  assert.equal(state.canPrepare.value, true);
  assert.deepEqual(state.draft.value.referenceAssetIds, [12]);
});

test("参考图读取中不误报失效，失败阻止提交，重试成功后才允许带图准备", async context => {
  const state = await setup(context, { mode: "video" });
  const reply = deferred(), calls = [];
  let failed = true;
  context.mock.method(assetApi, "get", async id => {
    await reply.promise;
    if (failed) throw Error("素材已删除或暂时离线");
    return { asset: { id, assetType: "IMAGE", name: "参考图", url: "/reference.png" } };
  });
  context.mock.method(mediaStudioApi, "prepare", async (projectId, body) => { calls.push(body); return plan(5, projectId); });
  state.draft.value.description = "人物缓慢转头"; state.setReferences([11]);
  assert.equal(state.referenceLoading.value, true);
  assert.equal(state.referenceInvalid.value, false);
  assert.deepEqual(state.referenceErrors.value, {});
  assert.equal(await state.prepare(), false);
  assert.match(state.error.value, /正在读取/);
  await settle();
  assert.equal(state.referenceInvalid.value, false);
  reply.resolve(); await settle();
  assert.equal(state.referenceLoading.value, false);
  assert.equal(state.referenceInvalid.value, true);
  assert.equal(state.canPrepare.value, false);
  assert.equal(await state.prepare(), false);
  assert.match(state.error.value, /读取失败或已失效/);
  assert.equal(calls.length, 0);
  failed = false; await state.loadReferences();
  assert.equal(state.referenceInvalid.value, false);
  assert.equal(state.error.value, "");
  assert.equal(state.canPrepare.value, true);
  assert.equal(await state.prepare(), true);
  assert.deepEqual(calls[0].referenceAssetIds, [11]);
});

test("失效图片只阻止实际带图的请求，移除或切文字模式可继续且迟到失败不跨账号", async context => {
  const state = await setup(context, { mode: "video" });
  const calls = [];
  context.mock.method(assetApi, "get", async () => { throw Error("图片不存在"); });
  context.mock.method(mediaStudioApi, "prepare", async (projectId, body) => { calls.push(body); return plan(5, projectId); });
  state.draft.value.description = "一个连续镜头"; state.setReferences([11]); await settle();
  assert.equal(state.referenceInvalid.value, true);
  state.setInputMode("text");
  assert.equal(state.referenceInvalid.value, false);
  assert.equal(state.canPrepare.value, true);
  assert.equal(await state.prepare(), true);
  assert.deepEqual(calls[0].referenceAssetIds, []);
  state.setInputMode("reference");
  assert.equal(state.referenceInvalid.value, true);
  state.setReferences([]);
  assert.equal(state.referenceInvalid.value, false);
  assert.equal(state.referenceRequired.value, true);
  const reply = deferred();
  context.mock.method(assetApi, "get", async () => { await reply.promise; throw Error("迟到失败"); });
  state.setReferences([12]);
  state.ownerId.value = ++userSequence; await settle();
  reply.resolve(); await settle();
  assert.deepEqual(state.referenceErrors.value, {});
  assert.equal(state.referenceLoading.value, false);
  assert.equal(state.referenceInvalid.value, false);
  assert.deepEqual(state.draft.value.referenceAssetIds, []);
});

test("已删除参考图的文字标记与超模型时长均在提交前阻止", async context => {
  const calls = [];
  context.mock.method(mediaStudioApi, "prepare", async (...args) => { calls.push(args); return plan(); });
  const state = await setup(context);
  state.setReferences([11]); state.draft.value.description = "@图片1 的人物"; state.setReferences([]);
  assert.equal(await state.prepare(), false);
  assert.equal(calls.length, 0);
  assert.match(state.error.value, /图片1|引用/);
  state.mode.value = "video"; await settle();
  state.draft.value.description = "一个连续镜头"; state.draft.value.durationSeconds = 11;
  assert.equal(await state.prepare(), false);
  assert.match(state.error.value, /1–10/);
  assert.equal(calls.length, 0);
});

test("方案请求期间切项目后忽略旧结果，不弹出旧方案确认", async context => {
  const reply = deferred();
  context.mock.method(mediaStudioApi, "prepare", () => reply.promise);
  const state = await setup(context); state.draft.value.description = "旧项目描述";
  const running = state.prepare(); await settle();
  state.projectId.value = 9; await settle();
  reply.resolve(plan()); await running;
  assert.equal(workbenchApi.confirm.mock.calls.length, 0);
  assert.equal(state.draft.value.preparedPlanId, null);
  assert.equal(state.draft.value.description, "");
});

test("同项目准备期间更新输入，不自动打开与新输入不符的旧方案", async context => {
  const reply = deferred();
  context.mock.method(mediaStudioApi, "prepare", () => reply.promise);
  const state = await setup(context); state.draft.value.description = "第一次描述";
  const running = state.prepare(); await settle();
  state.draft.value.description = "新设定图要求";
  reply.resolve(plan()); await running;
  assert.equal(workbenchApi.confirm.mock.calls.length, 0);
  assert.equal(state.draft.value.description, "新设定图要求");
  assert.match(state.error.value, /输入已更新/);
});

test("提交前重新检查服务器任务，未知结果只引导原任务，不新建方案", async context => {
  const state = await setup(context); state.draft.value.description = "用户画面";
  context.mock.method(workbenchApi, "studioMessages", async () => [{ task: { id: 71, status: "UNKNOWN", candidates: [], generationStage: "IMAGES" } }]);
  const calls = [];
  context.mock.method(mediaStudioApi, "prepare", async (...args) => { calls.push(args); return plan(); });
  assert.equal(await state.prepare(), false);
  assert.equal(state.pendingTask.value.id, 71);
  assert.match(state.error.value, /核实/);
  assert.equal(calls.length, 0);
});

test("任务状态读取失败阻止开始；迟到历史不跨账号显示", async context => {
  const state = await setup(context); state.draft.value.description = "画面描述";
  context.mock.method(workbenchApi, "studioMessages", async () => { throw new Error("离线"); });
  await state.reloadResults();
  assert.equal(state.tasksReady.value, false);
  assert.equal(state.canPrepare.value, false);
  const reply = deferred();
  let first = true;
  context.mock.method(creativeApi, "studioHistory", () => { if (first) { first = false; return reply.promise; } return Promise.resolve({ candidates: [], total: 0 }); });
  const loading = state.reloadResults(); await settle();
  state.ownerId.value = ++userSequence;
  reply.resolve({ candidates: [{ candidateId: 90, kind: "IMAGE", title: "旧账号图片", status: "AVAILABLE" }], total: 1 });
  await loading; await settle();
  assert.equal(state.historyReady.value, true);
  assert.equal(state.results.value.length, 0);
});

test("显式设为角色图完整复用保存作品到素材库链，成功后才返回资产", async context => {
  const state = await setup(context); const calls = [];
  context.mock.method(workbenchApi, "saveCandidate", async id => { calls.push(["save", id]); return { id: 50 }; });
  context.mock.method(workApi, "move", async id => { calls.push(["move", id]); return { id: 70 }; });
  context.mock.method(assetApi, "get", async id => { calls.push(["get", id]); return { asset: { id, name: "角色设定", assetType: "IMAGE", url: "/cast.png" } }; });
  const result = await state.useResult({ candidateId: 19, kind: "IMAGE", status: "AVAILABLE" });
  assert.deepEqual(calls, [["save", 19], ["move", 50], ["get", 70]]);
  assert.equal(result.id, 70);
  assert.equal(workbenchApi.confirm.mock.calls.length, 0);
});


test("2:1人物设定画幅可恢复与复用，视频草稿不能继承该图片画幅", () => {
  assert.equal(readMediaDraft(JSON.stringify({aspectRatio:"2:1"}),"image").aspectRatio,"2:1");
  assert.equal(readMediaDraft(JSON.stringify({aspectRatio:"2:1"}),"video").aspectRatio,"9:16");
});

test("图片和视频任务等待后自动展示新结果，手动选择历史结果不会被覆盖", async context => {
  const state = await setup(context);
  let nextPlanId = 5;
  context.mock.method(mediaStudioApi, "prepare", async () => plan(nextPlanId));
  workbenchApi.confirm.mock.mockImplementation(async () => ({ id: 3, status: "RUNNING" }));
  state.draft.value.description = "图片任务";
  const candidate = (id, kind, planVersionId) => ({ candidateId: id, kind, title: `结果${id}`, status: "AVAILABLE", taskStatus: "SUCCEEDED", planVersionId, shotId: 1, shotNo: 1, previewUrl: `/result-${id}`, thumbnailUrl: `/result-${id}`, textContent: null, generatedAt: "2026-01-01T00:00:00Z", expiresAt: "2027-01-01T00:00:00Z", selectedForCompose: false, selectedForVideo: false, canRestore: false, restoreUnavailableReason: null, isDev: false });
  let rows = [candidate(1, "IMAGE", 1)], task = null;
  context.mock.method(creativeApi, "studioHistory", async () => ({ candidates: rows, total: rows.length }));
  context.mock.method(workbenchApi, "studioMessages", async () => task ? [{ task, createdAt: "2026-01-01T00:00:00Z" }] : []);
  await state.reloadResults(); state.selectResult(1);
  assert.equal(await state.prepare(), true); await settle();
  assert.equal(state.generationWaiting.value, true);
  task = { id: 3, planVersionId: 5, status: "RUNNING", generationStage: "IMAGES", candidates: [] };
  await state.reloadResults();
  rows = [candidate(2, "IMAGE", 5), ...rows]; task = { ...task, status: "SUCCEEDED" };
  await state.reloadResults();
  assert.equal(state.selected.value.candidateId, 2);
  assert.equal(state.generationWaiting.value, false);
  nextPlanId = 6; assert.equal(await state.prepare(), true); await settle(); state.selectResult(1);
  rows = [candidate(3, "IMAGE", 6), ...rows]; task = { ...task, planVersionId: 6, status: "SUCCEEDED" };
  await state.reloadResults();
  assert.equal(state.selected.value.candidateId, 1);
  state.mode.value = "video"; await settle();
  state.draft.value.description = "视频任务";
  rows = [candidate(10, "VIDEO", 10)]; task = null; await state.reloadResults(); state.selectResult(10);
  nextPlanId = 11; assert.equal(await state.prepare(), true); await settle();
  rows = [candidate(11, "VIDEO", 11), ...rows]; task = { id: 4, planVersionId: 11, status: "SUCCEEDED", generationStage: "SMART", candidates: [] };
  await state.reloadResults();
  assert.equal(state.selected.value.candidateId, 11);
  assert.equal(state.generationWaiting.value, false);
});

test("生成状态读取失败后保持等待，切换项目不接受旧响应", async context => {
  const state = await setup(context);
  state.draft.value.description = "待生成画面";
  context.mock.method(mediaStudioApi, "prepare", async () => plan());
  workbenchApi.confirm.mock.mockImplementation(async () => ({ id: 3, status: "RUNNING" }));
  assert.equal(await state.prepare(), true); await settle();
  const pending = deferred();
  context.mock.method(creativeApi, "studioHistory", () => pending.promise);
  context.mock.method(workbenchApi, "studioMessages", async () => { throw Error("网络断开"); });
  const loading = state.reloadResults();
  assert.equal(state.generationWaiting.value, true);
  state.projectId.value = 9;
  pending.resolve({ candidates: [], total: 0 }); await loading; await settle();
  assert.equal(state.generationWaiting.value, false);
  assert.equal(state.selected.value, null);
});

test("任务成功但结果暂未到达时持续读取，恢复时按任务创建时间显示等待", async context => {
  const state = await setup(context);
  let rows = [], status = "RUNNING";
  const createdAt = new Date(Date.now() - 12000).toISOString();
  context.mock.method(creativeApi, "studioHistory", async () => ({ candidates: rows, total: rows.length }));
  context.mock.method(workbenchApi, "studioMessages", async () => [{ task: { id: 9, planVersionId: 20, status, generationStage: "IMAGES", candidates: [] }, createdAt }]);
  await state.reloadResults();
  assert.equal(state.generationWaiting.value, true);
  assert.ok(state.elapsedSeconds.value >= 12);
  status = "SUCCEEDED"; await state.reloadResults();
  assert.equal(state.resultPending.value, true);
  assert.equal(state.generationWaiting.value, true);
  rows = [{ candidateId: 20, kind: "IMAGE", title: "结果", status: "AVAILABLE", planVersionId: 20, previewUrl: "/result", generatedAt: createdAt }];
  await state.reloadResults();
  assert.equal(state.selected.value.candidateId, 20);
  assert.equal(state.generationWaiting.value, false);
});

test("提交后状态请求失败继续保留等待并可重试显示结果", async context => {
  const state = await setup(context);
  let failed = true, submitted = false;
  state.draft.value.description = "生成画面";
  context.mock.method(mediaStudioApi, "prepare", async () => plan(21));
  workbenchApi.confirm.mock.mockImplementation(async () => { submitted = true; return { id: 9, status: "RUNNING" }; });
  context.mock.method(creativeApi, "studioHistory", async () => ({ candidates: failed ? [] : [{ candidateId: 21, kind: "IMAGE", title: "结果", status: "AVAILABLE", planVersionId: 21, previewUrl: "/21", generatedAt: "2026-01-01T00:00:00Z" }], total: failed ? 0 : 1 }));
  context.mock.method(workbenchApi, "studioMessages", async () => {
    if (failed && submitted) throw Error("网络断开");
    if (!submitted) return [];
    return [{ task: { id: 9, planVersionId: 21, status: "SUCCEEDED", generationStage: "IMAGES", candidates: [] }, createdAt: new Date().toISOString() }];
  });
  assert.equal(await state.prepare(), true); await settle();
  assert.equal(state.generationWaiting.value, true);
  assert.match(state.historyError.value, /网络断开/);
  failed = false; await state.reloadResults();
  assert.equal(state.generationWaiting.value, false);
  assert.equal(state.selected.value.candidateId, 21);
});

test("生成点击在准备和提交期间均防重，只提交一次当前模型和固定费用", async context => {
  const state = await setup(context);
  state.draft.value.description = "人物站在窗边";
  const prepared = deferred(), submitted = deferred();
  context.mock.method(mediaStudioApi, "prepare", async () => prepared.promise);
  workbenchApi.confirm.mock.mockImplementation(async () => submitted.promise);
  const first = state.prepare(); await settle();
  assert.equal(state.preparing.value, true);
  assert.equal(state.canPrepare.value, false);
  assert.equal(await state.prepare(), false);
  assert.equal(mediaStudioApi.prepare.mock.calls.length, 1);
  prepared.resolve(plan()); await settle();
  assert.equal(workbenchApi.confirm.mock.calls.length, 1);
  assert.equal(await state.prepare(), false);
  submitted.resolve({ id: 66, status: "RUNNING" });
  assert.equal(await first, true);
  assert.equal(workbenchApi.quote.mock.calls.length, 1);
  assert.equal(workbenchApi.confirm.mock.calls.length, 1);
  assert.equal(state.draft.value.submission, null);
});

test("报价读取期间输入变化时不提交旧方案，保留新输入等待下一次点击", async context => {
  const state = await setup(context);
  state.draft.value.description = "原先的画面";
  context.mock.method(mediaStudioApi, "prepare", async () => plan());
  const pending = deferred();
  workbenchApi.quote.mock.mockImplementation(async () => pending.promise);
  const first = state.prepare(); await settle();
  assert.equal(workbenchApi.quote.mock.calls.length, 1);
  state.draft.value.description = "新的画面";
  pending.resolve(estimate(5, "IMAGES"));
  assert.equal(await first, false);
  assert.equal(workbenchApi.confirm.mock.calls.length, 0);
  assert.equal(state.draft.value.submission, null);
  assert.equal(state.draft.value.description, "新的画面");
  assert.match(state.error.value, /输入已更新/);
});

test("报价实际模型与当前选择不符时不提交并刷新模型", async context => {
  const state = await setup(context);
  state.draft.value.description = "生成产品图";
  context.mock.method(mediaStudioApi, "prepare", async () => plan());
  workbenchApi.quote.mock.mockImplementation(async (id, stage) => estimate(id, stage, { lines: [{ kind: "IMAGE", modelId: 99 }] }));
  assert.equal(await state.prepare(), false);
  assert.equal(workbenchApi.confirm.mock.calls.length, 0);
  assert.match(state.error.value, /模型已变化/);
  assert.ok(modelApi.preferences.mock.calls.length >= 2);
});

test("提交超时后保留原 key 和费用模型，修改输入和重建组件后仍只重放同一请求", async context => {
  const state = await setup(context);
  state.draft.value.description = "第一次生成的画面";
  context.mock.method(mediaStudioApi, "prepare", async () => plan());
  const requests = []; let failed = true;
  workbenchApi.confirm.mock.mockImplementation(async (...args) => {
    requests.push(JSON.parse(JSON.stringify(args)));
    if (failed) throw new ApiError("TIMEOUT", "提交超时", 408, null, "test");
    return { id: 66, status: "RUNNING" };
  });
  assert.equal(await state.prepare(), false);
  assert.match(state.error.value, /待确认/);
  const original = JSON.parse(JSON.stringify(state.draft.value.submission));
  assert.ok(original.key);
  const storageKey = `vimix.studio.media.v1:${state.ownerId.value}:8:image`;
  assert.deepEqual(JSON.parse(state.values.get(storageKey)).submission, original);
  state.draft.value.description = "之后修改的输入不能改动待确认请求";
  state.preferences.value[0].effective = null;
  assert.equal(state.canPrepare.value, true);
  assert.equal(await state.prepare(), false);
  assert.deepEqual(requests[1], requests[0]);
  state.scope.stop();
  const scope = effectScope();
  const restored = scope.run(() => useMediaStudio({ ownerId: state.ownerId, projectId: state.projectId, mode: state.mode }));
  context.after(() => scope.stop()); await settle();
  assert.deepEqual(restored.draft.value.submission, original);
  failed = false;
  assert.equal(await restored.prepare(), true);
  assert.deepEqual(requests[2], requests[0]);
  assert.equal(mediaStudioApi.prepare.mock.calls.length, 1);
  assert.equal(workbenchApi.quote.mock.calls.length, 1);
  assert.equal(restored.draft.value.submission, null);
  assert.equal(JSON.parse(state.values.get(storageKey)).submission, null);
});

test("积分不足在提交前显示错误且不调用生成", async context => {
  const state = await setup(context);
  state.draft.value.description = "生成画面";
  context.mock.method(mediaStudioApi, "prepare", async () => plan());
  workbenchApi.quote.mock.mockImplementation(async (id, stage) => estimate(id, stage, { shortfallMicro: "1" }));
  assert.equal(await state.prepare(), false);
  assert.equal(workbenchApi.confirm.mock.calls.length, 0);
  assert.equal(state.draft.value.submission, null);
  assert.match(state.error.value, /积分不足/);
});

test("轮询先找到已受理任务时，迟到的提交超时不会重新报未知或保留重提记录", async context => {
  const state = await setup(context), gate = deferred();
  state.draft.value.description = "生成画面";
  context.mock.method(mediaStudioApi, "prepare", async () => plan());
  workbenchApi.confirm.mock.mockImplementation(async () => {
    await gate.promise;
    throw new ApiError("TIMEOUT", "迟到的响应超时", 408, null, "test");
  });
  const running = state.prepare(); await settle();
  assert.ok(state.draft.value.submission);
  workbenchApi.studioMessages.mock.mockImplementation(async () => [{ createdAt: new Date().toISOString(), task: {
    id: 80, planVersionId: 5, generationStage: "IMAGES", status: "SUCCEEDED", candidates: [{
      id: 81, planVersionId: 5, kind: "IMAGE", status: "AVAILABLE", title: "已完成图片", url: "/81", shotId: 1,
    }],
  } }]);
  await state.reloadResults();
  assert.equal(state.draft.value.submission, null);
  gate.resolve();
  assert.equal(await running, true);
  assert.equal(state.error.value, "");
  assert.equal(workbenchApi.confirm.mock.calls.length, 1);
  await settle();
  assert.equal(state.selected.value.candidateId, 81);
  assert.equal(state.generationWaiting.value, false);
});

test("待提交记录写入失败不调用生成，存储恢复后使用原待提交记录", async context => {
  const state = await setup(context);
  state.draft.value.description = "生成画面";
  context.mock.method(mediaStudioApi, "prepare", async () => plan());
  let fail = true;
  const originalSet = globalThis.localStorage.setItem;
  context.mock.method(globalThis.localStorage, "setItem", (key, value) => {
    if (fail && key.startsWith("vimix.studio.media.") && JSON.parse(value).submission) throw Error("quota");
    originalSet(key, value);
  });
  assert.equal(await state.prepare(), false);
  assert.equal(workbenchApi.confirm.mock.calls.length, 0);
  assert.match(state.error.value, /保存失败/);
  const key = state.draft.value.submission.key;
  fail = false;
  assert.equal(await state.prepare(), true);
  assert.equal(workbenchApi.confirm.mock.calls[0].arguments[1], key);
  assert.equal(workbenchApi.quote.mock.calls.length, 1);
});

test("非空提交记录损坏时保留原日志并阻止创建另一份收费请求", async context => {
  const state = await setup(context);
  const key = `vimix.studio.media.v1:${state.ownerId.value}:8:image`;
  const original = JSON.stringify({ description: "原请求", submission: { planId: 51, key: null, stage: "IMAGES" } });
  state.values.set(key, original);
  state.mode.value = "video"; state.mode.value = "image"; await settle();
  assert.equal(state.draft.value.submissionInvalid, true);
  assert.equal(state.canPrepare.value, false);
  assert.equal(await state.prepare(), false);
  assert.equal(workbenchApi.confirm.mock.calls.length, 0);
  assert.equal(state.values.get(key), original);
  assert.match(state.storageError.value, /核实原任务/);
  state.draft.value.description = "新的描述";
  assert.equal(state.values.get(key), original);
});

for (const task of [
  { status: "PARTIAL", recoveredResultCount: 1, canRecoverResult: false, expected: true },
  { status: "FAILED", recoveredResultCount: 1, canRecoverResult: false, expected: true },
  { status: "PARTIAL", recoveredResultCount: 1, canRecoverResult: true, expected: false },
  { status: "PARTIAL", recoveredResultCount: 1, canRecoverResult: false, recoveryInProgress: true, expected: false },
  { status: "UNKNOWN", recoveredResultCount: 1, canRecoverResult: false, expected: false },
]) test(`旧自动任务 ${task.status} 已取回${task.canRecoverResult ? "但仍有待取回" : task.recoveryInProgress ? "但仍在核实" : ""}的生成阻塞与服务端保持一致`, async context => {
  const state = await setup(context, { mode: "video" });
  state.draft.value.description = "新的视频";
  context.mock.method(mediaStudioApi, "prepare", async () => plan());
  workbenchApi.studioMessages.mock.mockImplementation(async () => [{ task: { id: 9, planVersionId: 20, generationStage: "SMART", outputKind: "VIDEO", candidates: [], ...task } }]);
  await state.reloadResults();
  assert.equal(state.canPrepare.value, task.expected);
  assert.equal(await state.prepare(), task.expected);
  assert.equal(workbenchApi.confirm.mock.calls.length, task.expected ? 1 : 0);
});
