import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { defineComponent, h, ref } from "vue";
import { componentServer, mountComponent, settle } from "./helpers/component-host.mjs";
import { project, director15Response, legacyResponse } from "./fixtures/laoma-original-cases.mjs";

const server = await componentServer(resolve(import.meta.dirname, ".."));
after(() => server.close());
const original = await server.ssrLoadModule("/src/creation/studio-original-director.ts");
const { useStudioAi } = await server.ssrLoadModule("/src/composables/use-studio-ai.ts");
const { modelApi } = await server.ssrLoadModule("/src/api/modules.ts");
const { ApiError } = await server.ssrLoadModule("/src/api/http.ts");
const { emptyStudio, readStudio } = await server.ssrLoadModule("/src/creation/studio-document.ts");
const { parseScreenplay } = await server.ssrLoadModule("/src/creation/algorithms.ts");
const {patchOriginalStudioShot,resizeOriginalStudioShot}=await server.ssrLoadModule("/src/creation/original-shot-edit.ts");
const canonical = value => JSON.parse(JSON.stringify(value));
const reverseKeys = value => Array.isArray(value) ? value.map(reverseKeys) : value && typeof value === "object"
  ? Object.fromEntries(Object.entries(value).reverse().map(([key, item]) => [key, reverseKeys(item)])) : value;
const flush = async () => { for (let count = 0; count < 10; count++) await settle(); };
function fixture(template = "标准分镜") {
  const parsed = parseScreenplay(project.scriptText);
  return { ...emptyStudio(), script: project.scriptText, analysedScript: project.scriptText, storyboardSourceScript: project.scriptText,
    beats: parsed.beats, assets: [
      { ...project.characters[0], kind: "character", assetId: 19, imageUrl: "/actual-character.png", referenceAssetIds: [21], referenceImages: ["/actual-reference.png"] },
      { ...project.scenes[0], kind: "scene", assetId: 20, imageUrl: "/actual-scene.png" },
    ], settings: { ...emptyStudio().settings, visualStyle: project.visualStyle,
      inference: { template, preferredDuration: 15, stateReviewMode: "fast" } } };
}
const rates = input => ({ ...input, modelName: "真实文字模型", priceVersionId: 7, rateUncachedInput: 2, rateOutput: 8,
  rateCacheRead: .5, rateCacheWrite: 2.5, isDev: false });
const job = (request, extra = {}) => ({ taskId: 190, projectId: 8, operation: request.operation, sourceRevision: request.expectedRevision,
  sourceScript: project.scriptText, status: "RUNNING", textModelId: request.textModelId, priceVersionId: request.priceVersionId, isDev: false,
  result: null, errorCode: null, errorMessage: null, createdAt: "2026-10-27T12:00:00Z", updatedAt: "2026-10-27T12:01:00Z",
  clientRequestId: request.clientRequestId, originalRequest: canonical(request.originalRequest), ...extra });
async function setup(context, overrides = {}) {
  const previous = Object.getOwnPropertyDescriptor(globalThis, "localStorage"), storage = new Map([["vimix.token", "original-test"]]);
  Object.defineProperty(globalThis, "localStorage", { configurable: true, value: {
    getItem: key => storage.get(key) ?? null, setItem: (key, value) => storage.set(key, value), removeItem: key => storage.delete(key),
  } });
  context.after(() => { if (previous) Object.defineProperty(globalThis, "localStorage", previous); else delete globalThis.localStorage; });
  context.mock.method(modelApi, "preferences", async () => [{ kind: "TEXT", selectedModelId: 3, reasoningEffort: "medium",
    options: [{ id: 3, kind: "TEXT", displayName: "真实文字模型", isDev: false, priceReady: true, priceVersionId: 7, reasoningEfforts: ["medium"] }] }]);
  const ownerId = ref(101), projectId = ref(8), revision = ref(3), document = ref(fixture(overrides.template));
  const calls = { quote: [], run: [], get: [], recent: [], apply: [], save: 0 };
  const transport = {
    async quote(id, input, signal) { calls.quote.push({ id, input: canonical(input), signal }); return rates(input); },
    async run(id, input, signal) { calls.run.push({ id, input: canonical(input), signal }); return overrides.run ? overrides.run(id, input, calls) : job(input); },
    async get(id, taskId, signal) { calls.get.push({ id, taskId, signal }); return overrides.get ? overrides.get(id, taskId, calls) : job(calls.run.at(-1).input); },
    async recent(id) { calls.recent.push(id); return overrides.recent ? overrides.recent(id, calls) : []; },
  };
  let ai;
  const Harness = defineComponent({ setup() {
    ai = useStudioAi({ ownerId, projectId, revision, document, transport, pollIntervalMs: 0,
      save: async () => { calls.save++; revision.value++; return true; },
      apply: async (application, task) => { calls.apply.push({ application: canonical(application), task: canonical(task) }); },
    });
    return () => h("div");
  } });
  await mountComponent(context, Harness, {});
  return { ai, ownerId, projectId, revision, document, calls, storage };
}

test("原请求冻结含完整剧本、原资产/造型/图片和设置；await期间修改不能混进快照", async () => {
  const document = fixture(), before = canonical(document);
  const pending = original.freezeOriginalDirectorRequest(document, 8, 3, "original_request_001");
  document.assets[0].description = "新描述"; document.settings.visualStyle = "新风格";
  const frozen = await pending;
  assert.deepEqual(frozen.sourceAssets, before.assets); assert.deepEqual(frozen.sourceSettings, before.settings);
  assert.equal(frozen.input.project.characters[0].description, before.assets[0].description);
  assert.equal(JSON.parse(frozen.content).script, before.script);
  assert.equal(frozen.singleRequestKey, "original_request_001");
  original.validateFrozenOriginalDirectorRequest(frozen, { projectId: 8, modelId: 3, requestKey: "original_request_001" });
  assert.throws(() => original.validateFrozenOriginalDirectorRequest(frozen, { projectId: 9 }), /不一致/);
});

test("两条原legacy分支解码后保留未改写回包、raw与pack，不自动写当前文档", async () => {
  for (const [template, reply] of [["标准分镜", legacyResponse], ["短剧15秒分镜专用", director15Response]]) {
    const document = fixture(template), before = canonical(document), raw = `\n  ${reply}\n`;
    const frozen = await original.freezeOriginalDirectorRequest(document, 8, 3, "original_request_002");
    const application = await original.applyOriginalDirectorResponse(document, frozen, raw, 190, 4);
    assert.equal(application.originalStoryboard.responseText, raw);
    assert.deepEqual(application.originalStoryboard.rawShots, application.originalStoryboard.packed.rawShots);
    assert.equal(application.originalStoryboard.template, template);
    assert.equal(application.shots[0].shotSize, "中景");
    assert.equal(application.shots.flatMap(shot => shot.timeline).map(beat => beat.dialogue).join(""), "你好。");
    assert.deepEqual(document, before);
    assert.equal(readStudio({ ...document, ...application }).shots.length, application.shots.length);
  }
});

test("原文、原资产、造型、声线、参考图、设置变化都阻止旧回包应用", async () => {
  const source = fixture(), frozen = await original.freezeOriginalDirectorRequest(source, 8, 3, "original_request_003");
  const edits = [document => document.script += "新动作", document => document.assets[0].description += "用户修改",
    document => document.assets[0].voiceDescription = "新声线", document => document.assets[0].referenceImages.push("/new.png"),
    document => document.assets[0].imageUrl = "/replaced.png", document => document.settings.inference.preferredDuration = 30,
    document => document.settings.visualStyle = "水墨", document => document.assets.push({ id: "look", kind: "character", name: "雨衣", description: "雨衣", identityId: "c1" })];
  for (const edit of edits) {
    const document = canonical(source); edit(document); const before = canonical(document);
    await assert.rejects(original.applyOriginalDirectorResponse(document, frozen, legacyResponse, 190, 4), /已变化/);
    assert.deepEqual(document, before);
  }
});

test("原生镜头在冻结sourceShots后编辑标题场景或时长，迟到导演回包不能覆盖新current",async()=>{
  const initial=fixture(),first=await original.freezeOriginalDirectorRequest(initial,8,3,"original_source_shots_1"),applied=await original.applyOriginalDirectorResponse(initial,first,legacyResponse,190,4);
  const document={...initial,...applied},frozen=await original.freezeOriginalDirectorRequest(document,8,3,"original_source_shots_2");
  assert.deepEqual(frozen.sourceShots,document.shots);
  for(const edit of [doc=>patchOriginalStudioShot(doc,doc.shots[0].id,{title:"模型等待时的新标题"}),doc=>patchOriginalStudioShot(doc,doc.shots[0].id,{sceneName:"走廊"}),doc=>resizeOriginalStudioShot(doc,doc.shots[0].id,20)]){
    const source=canonical(document),result=edit(source),changed={...source,shots:result.shots,originalStoryboard:result.originalState},before=canonical(changed);
    await assert.rejects(()=>original.applyOriginalDirectorResponse(changed,frozen,legacyResponse,191,5),/已变化/);assert.deepEqual(changed,before);
  }
  const reordered=reverseKeys(document);assert.equal((await original.applyOriginalDirectorResponse(reordered,frozen,legacyResponse,191,5)).shots.length,1);
});

test("非法回包不产生可应用投影，原冻结请求/原始回复均未改写", async () => {
  const document = fixture(), frozen = await original.freezeOriginalDirectorRequest(document, 8, 3, "original_request_004"), before = canonical(frozen);
  const wrong = JSON.parse(legacyResponse); wrong.shots[0].timeline[0].dialogueIds = [99];
  for (const raw of ["not json", '{"shots":[]}', JSON.stringify(wrong)])
    await assert.rejects(original.applyOriginalDirectorResponse(document, frozen, raw, 190, 4));
  assert.deepEqual(frozen, before); assert.equal(document.shots.length, 0);
});

test("历史legacy设置自动走ORIGINAL_STORYBOARD，真实原kernel结果点击应用一次", async context => {
  const state = await setup(context, { run: async (_id, input) => job(input, { status: "SUCCEEDED", result: { originalResponse: legacyResponse } }) });
  const before = canonical(state.document.value);
  await state.ai.show("STORYBOARD"); assert.equal(state.ai.operation.value, "ORIGINAL_STORYBOARD");
  assert.equal(state.calls.run.length, 0);
  await state.ai.start(); await flush();
  assert.equal(state.calls.run.length, 1); assert.equal(state.calls.run[0].input.operation, "ORIGINAL_STORYBOARD");
  const request = state.calls.run[0].input;
  assert.equal(request.originalRequest.singleRequestKey, request.clientRequestId);
  assert.equal(request.originalRequest.sourceScript, project.scriptText);
  assert.ok(state.ai.canApply.value, state.ai.resultError.value);
  assert.equal(state.calls.apply.length, 0);
  assert.equal(await state.ai.applyResult(), true);
  assert.equal(state.calls.apply.length, 1);
  assert.equal(state.calls.apply[0].application.originalStoryboard.responseText, legacyResponse);
  assert.equal(state.calls.apply[0].application.shots[0].dialogue, "你好。");
  assert.equal(await state.ai.applyResult(), false); assert.equal(state.calls.apply.length, 1);
  assert.deepEqual(canonical(state.document.value), before);
});

test("未知提交只重放冻结原请求同一key；改稿不另建请求，已知任务只读取", async context => {
  const state = await setup(context, { run: async (_id, input, calls) => {
    if (calls.run.length === 1) throw new ApiError("NETWORK", "断线", 0, null, "");
    return job(input, { status: "SUCCEEDED", result: { originalResponse: legacyResponse } });
  } });
  await state.ai.show("STORYBOARD"); await state.ai.start();
  assert.equal(state.ai.uncertain.value, true);
  const first = canonical(state.calls.run[0].input);
  state.document.value.assets[0].description = "已修改";
  await state.ai.recover(); await flush();
  assert.equal(state.calls.run.length, 2); assert.deepEqual(state.calls.run[1].input, first);
  assert.equal(state.calls.save, 1);
  assert.equal(state.ai.canApply.value, false); assert.match(state.ai.resultError.value, /已变化/);
  await state.ai.recover(); assert.equal(state.calls.run.length, 2);
  assert.equal(state.calls.apply.length, 0);
});

test("原结果非法仍留在原任务，禁止应用；再次核实任务不重新run", async context => {
  const bad = '{"shots":[]}';
  const state = await setup(context, { run: async (_id, input) => job(input, { status: "SUCCEEDED", result: { originalResponse: bad } }),
    get: async (_id, _taskId, calls) => job(calls.run[0].input, { status: "SUCCEEDED", result: { originalResponse: bad } }) });
  await state.ai.show("STORYBOARD"); await state.ai.start(); await flush();
  assert.equal(state.ai.activeJob.value.result.originalResponse, bad);
  assert.equal(state.ai.canApply.value, false); assert.ok(state.ai.resultError.value);
  assert.equal(await state.ai.applyResult(), false); assert.equal(state.calls.apply.length, 0);
  await state.ai.resume(190); await flush();
  assert.equal(state.calls.run.length, 1); assert.equal(state.calls.get.length, 1);
  assert.equal(state.ai.activeJob.value.result.originalResponse, bad);
});

test("原冻结请求记录损坏时保留并阻止提交", async context => {
  const state = await setup(context, { run: async () => { throw new ApiError("NETWORK", "断线", 0, null, ""); } });
  await state.ai.show("STORYBOARD"); await state.ai.start();
  const key = "vimix.studio.ai.v1:101:8", broken = JSON.parse(state.storage.get(key));
  delete broken.request.originalRequest.input;
  state.storage.set(key, JSON.stringify(broken)); state.ai.close();
  await state.ai.show("STORYBOARD");
  assert.equal(state.ai.receiptBlocked.value, true); assert.equal(state.ai.canStart.value, false);
  assert.equal(state.calls.run.length, 1); assert.equal(state.storage.get(key), JSON.stringify(broken));
});

test("JSON传输重排对象key仍能应用，但不改数组顺序或原提示词", async context => {
  const state = await setup(context, { run: async (_id, input) => job(input, { status: "SUCCEEDED",
    originalRequest: reverseKeys(input.originalRequest), result: { originalResponse: legacyResponse } }) });
  await state.ai.show("STORYBOARD"); await state.ai.start(); await flush();
  assert.equal(state.ai.uncertain.value, false); assert.equal(state.ai.canApply.value, true, state.ai.resultError.value);
  assert.equal(await state.ai.applyResult(), true);
  assert.equal(state.calls.apply[0].application.originalStoryboard.responseText, legacyResponse);
});

test("服务端替换原冻结提示词不认领或清除原请求标识", async context => {
  const state = await setup(context, { run: async (_id, input) => job(input, { status: "SUCCEEDED",
    originalRequest: { ...canonical(input.originalRequest), system: input.originalRequest.system + "其他任务" }, result: { originalResponse: legacyResponse } }) });
  await state.ai.show("STORYBOARD"); await state.ai.start(); await flush();
  assert.equal(state.ai.activeJob.value, null); assert.equal(state.ai.canApply.value, false); assert.equal(state.ai.uncertain.value, true);
  const receipt = JSON.parse(state.storage.get("vimix.studio.ai.v1:101:8"));
  assert.deepEqual(receipt.request, state.calls.run[0].input); assert.equal(state.calls.apply.length, 0);
});

test("解码/应用准备期间换草稿或项目不会调用写入回调", async context => {
  const state = await setup(context, { run: async (_id, input) => job(input, { status: "SUCCEEDED", result: { originalResponse: legacyResponse } }) });
  await state.ai.show("STORYBOARD"); await state.ai.start(); await flush();
  assert.equal(state.ai.canApply.value, true);
  const applying = state.ai.applyResult();
  state.document.value = { ...canonical(state.document.value), settings: { ...canonical(state.document.value.settings), visualStyle: "用户刚换风格" } };
  assert.equal(await applying, false); assert.equal(state.calls.apply.length, 0);
  assert.match(state.ai.error.value, /草稿已变化/);
});

test("解码/应用准备期间切项目不把迟到结果写到新项目", async context => {
  const state = await setup(context, { run: async (_id, input) => job(input, { status: "SUCCEEDED", result: { originalResponse: legacyResponse } }) });
  await state.ai.show("STORYBOARD"); await state.ai.start(); await flush();
  const applying = state.ai.applyResult(); state.projectId.value = 9;
  assert.equal(await applying, false); assert.equal(state.calls.apply.length, 0); await flush();
  assert.equal(state.ai.activeJob.value, null);
});
