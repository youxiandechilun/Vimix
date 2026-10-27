import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { componentServer } from "./helpers/component-host.mjs";
import * as kernel from "../src/creation/laoma-kernel.js";
import * as engine from "../src/creation/laoma-director-engine.js";
import { rawShot } from "./fixtures/laoma-original-cases.mjs";
import { hasOriginalArtifacts, originalPureHost } from "./helpers/laoma-original-host.mjs";

const server = await componentServer(resolve(import.meta.dirname, ".."));
after(() => server.close());
const repair = await server.ssrLoadModule("/src/creation/original-repair-workflow.ts");
const { projectOriginalShots } = await server.ssrLoadModule("/src/creation/studio-original-director.ts");
const stateApi = await server.ssrLoadModule("/src/creation/original-storyboard-state.ts");
const { emptyStudio, readStudio } = await server.ssrLoadModule("/src/creation/studio-document.ts");
const { parseScreenplay } = await server.ssrLoadModule("/src/creation/algorithms.ts");
const original = await hasOriginalArtifacts() ? await originalPureHost() : undefined;
const canonical = value => JSON.parse(JSON.stringify(value));
const reverseKeys = value => Array.isArray(value) ? value.map(reverseKeys) : value && typeof value === "object"
  ? Object.fromEntries(Object.entries(value).reverse().map(([key, item]) => [key, reverseKeys(item)])) : value;
const options = { projectId: 8, modelId: 3, requestKey: "repair_request_001", shotIds: ["shot-1", "shot-2"] };
const place = "林夏与陈舟在客厅，姿态与持物未知";
function fixture() {
  const script = "林夏：你好。\n陈舟：再见。", parsed = parseScreenplay(script);
  const document = { ...emptyStudio(), script, analysedScript: script, storyboardSourceScript: script, beats: parsed.beats,
    assets: [{ id: "c1", kind: "character", name: "林夏", description: "年轻女性", voiceDescription: "自然女声", assetId: 11, imageUrl: "/c1.png" },
      { id: "c2", kind: "character", name: "陈舟", description: "年轻男性", voiceDescription: "自然男声", assetId: 12, imageUrl: "/c2.png" },
      { id: "s1", kind: "scene", name: "客厅", description: "客厅", assetId: 13, imageUrl: "/s1.png" }],
    settings: { ...emptyStudio().settings, visualStyle: "真人写实", inference: { template: "标准分镜", preferredDuration: 15, stateReviewMode: "fast" } } };
  const shots = [["你好。", "林夏"], ["再见。", "陈舟"]].map(([text, speaker]) => {
    const shot = rawShot(text);
    shot.visual = kernel.ORIGINAL_SHARED.Sn; shot.timeline[0].action = kernel.ORIGINAL_SHARED.Sn;
    shot.timeline[0].speaker = speaker;
    Object.assign(shot.timeline[0].continuityState, { start: place, end: place });
    Object.assign(shot.structuredPrompt, { characters: ["林夏", "陈舟"], voiceBindings: [{ character: "林夏", voice: "自然女声" }, { character: "陈舟", voice: "自然男声" }],
      sceneState: place, continuity: place });
    return shot;
  });
  document.shots = projectOriginalShots(document, shots, ["shot-1", "shot-2"]);
  Object.assign(document.shots[0], { imageUrl: "/actual-first.png", imageCandidateId: 17, videoUrl: "/actual-first.mp4", videoCandidateId: 18,
    firstFrameAssetId: 19, firstFrameUrl: "/controlled.png", firstFrameSignature: "a".repeat(64), linkedAssetIds: ["c1"] });
  Object.assign(document.shots[1], { imageUrl: "/actual-second.png", videoUrl: "/actual-second.mp4", videoCandidateId: 20 });
  document.originalStoryboard = { version: 1, sourceScript: script, sourceRevision: 3, template: "标准分镜", responseText: "原模型原始回包，不因本地修复重写",
    rawShots: canonical(shots), packed: { version: 1, durationSeconds: 15, rawShots: canonical(shots), shots: canonical(shots) },
    shotIds: ["shot-1", "shot-2"], editorFingerprint: stateApi.originalEditorFingerprint(document.shots) };
  return readStudio(document);
}
function reply(shotNumbers = [1, 2], changes = {}) {
  return JSON.stringify({ repairs: shotNumbers.map(number => ({ shot: number, shots: [{ title: `镜头${number}重排`, sceneName: "客厅",
    timeline: [{ nodeId: 1, shotSize: "中景", camera: "固定", continuityState: { start: place, end: place, domain: "客厅|现实|D1" } }],
    structuredPrompt: { characters: ["林夏", "陈舟"], scenes: ["客厅"], props: [] }, ...changes[number] }] })) });
}

test("hC本地修复使用原snapshot、保留model raw/pack/reply，新增native current可持久化", () => {
  const document = fixture(), before = canonical(document);
  const result = repair.repairOriginalStudioDocument(document, 15, () => "local-repair-new");
  assert.equal(result.changed, 1); assert.equal(result.retained, 0);
  assert.equal(result.shots.length, 1); assert.equal(result.shots[0].id, "local-repair-new");
  assert.equal(result.shots[0].videoUrl, undefined); assert.equal(result.shots[0].firstFrameAssetId, undefined);
  assert.deepEqual(result.originalState.rawShots, before.originalStoryboard.rawShots);
  assert.deepEqual(result.originalState.packed, before.originalStoryboard.packed);
  assert.equal(result.originalState.responseText, before.originalStoryboard.responseText);
  assert.deepEqual(result.localMediaAffectedShotIds, ["shot-1", "shot-2"]);
  assert.deepEqual(document, before);
  const saved = readStudio({ ...document, shots: result.shots, originalStoryboard: result.originalState });
  assert.equal(stateApi.originalProjectionCurrent(saved), true);
  assert.equal(stateApi.originalShot(saved.originalStoryboard, "local-repair-new").dialogue, "你好。\n再见。");
});

test("hC不变镜头保留全部本地媒体；promptOverride、手工全文、stale显示不允许猜raw", () => {
  const document = fixture(); document.shots = [document.shots[0]];
  document.originalStoryboard.shotIds = ["shot-1"];
  document.originalStoryboard.rawShots = [document.originalStoryboard.rawShots[0]];
  document.originalStoryboard.packed.rawShots = [document.originalStoryboard.packed.rawShots[0]];
  document.originalStoryboard.packed.shots = [document.originalStoryboard.packed.shots[0]];
  document.originalStoryboard.editorFingerprint = stateApi.originalEditorFingerprint(document.shots);
  document.script = "林夏：你好。"; document.analysedScript = document.script; document.storyboardSourceScript = document.script;
  document.originalStoryboard.sourceScript = document.script;
  const result = repair.repairOriginalStudioDocument(document, 15);
  assert.equal(result.changed, 0); assert.deepEqual(result.shots, document.shots);
  assert.equal(result.originalState.currentShots, undefined);
  for (const edit of [value => { value.shots[0].promptOverride = true; }, value => { value.shots[0].prompt = "手工全文"; },
    value => { value.shots[0].visual = "已经修改"; }]) {
    const changed = canonical(document); edit(changed);
    assert.throws(() => repair.repairOriginalStudioDocument(changed), /变化|覆盖|手工/);
  }
});

test("LC.G按真实prompt前缀保护已有导演设计，不能仅凭当前模板名放行", async () => {
  const legacy = fixture(); legacy.originalStoryboard.template = "短剧15秒分镜专用";
  assert.equal(repair.originalDirectorDesignLocked(repair.originalRepairProject(legacy, 8)), true);
  assert.throws(() => repair.repairOriginalStudioDocument(legacy), /导演设计/);
  await assert.rejects(repair.buildOriginalReorderRequest(legacy, options), /导演设计/);
  const mixed = fixture();
  const raw = mixed.originalStoryboard.packed.shots[0]; raw.prompt = kernel.renderStructuredPrompt(raw, "短剧15秒分镜专用");
  assert.throws(() => repair.repairOriginalStudioDocument(mixed), /导演设计/);
  await assert.rejects(repair.buildOriginalReorderRequest(mixed, options), /导演设计/);
  assert.equal(kernel.hasDirectorDesignPrefix("【出镜角色-物品-场景】"), false);
  assert.equal(kernel.hasDirectorDesignPrefix("[出镜角色-物品-场景]：\n分镜时长：15"), true);
});

test("R5首轮冻结最多8个原镜头，原消息/ID/全输入和真实媒体都可验证", async () => {
  const document = fixture(), before = canonical(document);
  const request = await repair.buildOriginalReorderRequest(document, options);
  assert.equal(request.mode, "original-reorder-v1"); assert.equal(request.attempt, 1);
  assert.equal(request.template, document.originalStoryboard.template);
  const native = repair.originalRepairProject(document, 8), expected = engine.buildReorderPrompt(native, [0, 1]);
  assert.equal(request.system, expected.system); assert.equal(request.content, expected.content);
  assert.equal(request.input.project.storyboards[0].imageUrl, "/actual-first.png");
  assert.equal(request.input.project.storyboards[0].videoTaskId, "", "本地candidate编号不能伪造上游task编号");
  assert.deepEqual(request.sourceShots, document.shots); assert.deepEqual(request.sourceOriginalState, document.originalStoryboard);
  repair.validateFrozenOriginalReorderRequest(request, { projectId: 8, modelId: 3, requestKey: options.requestKey, sourceScript: document.script });
  for (const ids of [[], ["shot-1", "shot-1"], ["missing"], Array(9).fill("shot-1")])
    await assert.rejects(repair.buildOriginalReorderRequest(document, { ...options, shotIds: ids }), /1至8/);
  assert.deepEqual(document, before);
});

test("首轮恢复校验拒绝版本、scope/key/model、范围、native输入与原system/content被替换", async () => {
  const document = fixture(), request = await repair.buildOriginalReorderRequest(document, options);
  const mutations = [value => { value.attempt = 1.5; }, value => { value.version = "1"; }, value => { value.flowKey = "another_request"; },
    value => { value.input.singleRequestKey = "another_request"; }, value => { value.input.modelId = "other-model"; },
    value => { value.input.project.id = "9"; }, value => { value.input.indices = [0, 0]; }, value => { value.input.indices = [0, 2]; },
    value => { value.priorResponses = ["unfunded prior phase"]; }, value => { value.targetShotIds = ["shot-2", "shot-1"]; },
    value => { value.sourceOriginalState.shotIds = ["shot-2", "shot-1"]; }, value => { value.sourceShots[0].promptOverride = true; },
    value => { value.input.project.storyboards[0].timeline[0].action = "从显示镜头猜出的动作"; }, value => { value.content += "改变"; }];
  for (const mutate of mutations) {
    const changed = canonical(request); mutate(changed);
    assert.throws(() => repair.validateFrozenOriginalReorderRequest(changed, { projectId: 8, modelId: 3, requestKey: options.requestKey }), /冻结请求/);
  }
  for (const expected of [{ projectId: 9 }, { modelId: 9 }, { requestKey: "different_request" }, { sourceScript: "其他原文" }])
    assert.throws(() => repair.validateFrozenOriginalReorderRequest(request, expected), /冻结请求/);
});

test("JSON持久化重排对象key可恢复原native/fingerprint和R5冻结消息，旧fingerprint仍兼容", async () => {
  const document = fixture();
  // Reproduce a draft written by the previous unsorted JSON fingerprint.
  document.originalStoryboard.editorFingerprint = JSON.stringify(JSON.parse(document.originalStoryboard.editorFingerprint)
    .map(item => Object.fromEntries(Object.entries(item).reverse())));
  assert.equal(stateApi.originalProjectionCurrent(document), true);
  const request = await repair.buildOriginalReorderRequest(document, options), received = reverseKeys(request), restored = reverseKeys(document);
  repair.validateFrozenOriginalReorderRequest(received, { projectId: 8, modelId: 3, requestKey: options.requestKey });
  assert.equal(stateApi.originalProjectionCurrent(restored), true);
  const result = await repair.decodeOriginalReorderResponse(restored, received, reply());
  assert.equal(result.status, "complete", result.error);
  assert.equal(result.application.originalState.responseText, document.originalStoryboard.responseText);
});

test("R5成功仅替换选中native镜头，未选镜头保留完整媒体和原始model证据", async () => {
  const document = fixture(), before = canonical(document);
  const request = await repair.buildOriginalReorderRequest(document, { ...options, shotIds: ["shot-1"] });
  const raw = `\n ${reply([1])}\n`, result = await repair.decodeOriginalReorderResponse(document, request, raw);
  assert.equal(result.status, "complete", result.error);
  assert.deepEqual(result.repaired, [1]); assert.deepEqual(result.acceptedShotIds, ["shot-1"]);
  assert.deepEqual(result.application.shots[1], document.shots[1]);
  assert.equal(result.application.shots[0].videoCandidateId, undefined);
  assert.deepEqual(result.application.localMediaAffectedShotIds, ["shot-1"]);
  assert.deepEqual(result.application.originalState.rawShots, document.originalStoryboard.rawShots);
  assert.deepEqual(result.application.originalState.packed, document.originalStoryboard.packed);
  assert.equal(result.application.originalState.responseText, document.originalStoryboard.responseText);
  assert.equal(result.receipts[0].content, raw);
  assert.equal(readStudio({ ...document, shots: result.application.shots, originalStoryboard: result.application.originalState }).shots.length, 2);
  const repeated = await repair.decodeOriginalReorderResponse(document, request, raw);
  assert.deepEqual(repeated.application.shots, result.application.shots, "展示投影的新id由本flow稳定绑定");
  assert.deepEqual(document, before);
});

test("yC首轮部分通过保留候选和原回包，仅失败task进入continuation，不自动付费或部分覆盖", async () => {
  const document = fixture(), before = canonical(document), request = await repair.buildOriginalReorderRequest(document, options);
  const bad = JSON.parse(reply()); bad.repairs[1].shots[0].timeline[0].nodeId = 2;
  const raw = JSON.stringify(bad), outcome = await repair.decodeOriginalReorderResponse(document, request, raw);
  assert.equal(outcome.status, "retry"); assert.deepEqual(outcome.acceptedShotIds, ["shot-1"]); assert.deepEqual(outcome.failedShotIds, ["shot-2"]);
  assert.equal(outcome.receipts[0].content, raw); assert.ok(outcome.receipts[0].validationError);
  assert.equal(outcome.application, undefined); assert.deepEqual(document, before);
  // Offline suggestions with an arbitrary client key remain inadmissible;
  // funded phase two requires the server-derived parent identity/key.
  const second = await repair.buildOriginalReorderRequest(document, { ...options, requestKey: "repair_request_002" }, outcome.continuation);
  assert.equal(second.attempt, 2); assert.deepEqual(JSON.parse(second.content).tasks.map(task => task.shot), [2]);
  assert.throws(() => repair.validateFrozenOriginalReorderRequest(second), /冻结请求/);
  const finished = await repair.decodeOriginalReorderResponse(document, second, reply([2]));
  assert.equal(finished.status, "complete", finished.error);
  assert.deepEqual(finished.repaired, [1, 2]); assert.equal(finished.receipts.length, 2);
});

test("第二轮只有可信父任务和服务器唯一key可通过admission，原yC逐字重建消息再校验", async () => {
  const document=fixture(),first=await repair.buildOriginalReorderRequest(document,options);
  const retry=await repair.decodeOriginalReorderResponse(document,first,"原首轮无效JSON，逐字保留\n");
  const second=await repair.buildOriginalReorderRequest(document,{...options,requestKey:"original_reorder_2_190"},retry.continuation);
  assert.throws(()=>repair.validateFrozenOriginalReorderRequest(second),/冻结请求/);
  assert.throws(()=>repair.validateFrozenOriginalReorderRequest(second,{parentTaskId:191}),/冻结请求/);
  repair.validateFrozenOriginalReorderRequest(second,{parentTaskId:190,projectId:8,modelId:3,requestKey:"original_reorder_2_190"});
  await repair.validateOriginalReorderMessages(second,{parentTaskId:190});
  for(const edit of [value=>value.system+="隐式提示词",value=>value.content+=" ",value=>value.priorResponses[0]=reply()]){
    const changed=canonical(second);edit(changed);
    await assert.rejects(repair.validateOriginalReorderMessages(changed,{parentTaskId:190}),/第二轮消息|冻结请求/);
  }
  const third=canonical(second);third.attempt=3;third.priorResponses.push("更多回包");
  await assert.rejects(repair.validateOriginalReorderMessages(third,{parentTaskId:190}),/冻结请求/);
});

test("历史第二轮任务只凭服务器parentId与原冻结消息解码应用，不依赖本地收费receipt", async()=>{
  const document=fixture(),first=await repair.buildOriginalReorderRequest(document,options);
  const retry=await repair.decodeOriginalReorderResponse(document,first,"first invalid raw");
  const second=await repair.buildOriginalReorderRequest(document,{...options,requestKey:"original_reorder_2_190"},retry.continuation);
  const {originalStudioApplication}=await server.ssrLoadModule("/src/creation/studio-original-operation.ts");
  const job={taskId:191,projectId:8,operation:"ORIGINAL_STORYBOARD_REORDER",sourceRevision:4,sourceScript:document.script,
    textModelId:3,clientRequestId:second.singleRequestKey,parentTaskId:190,originalRequest:second,result:{originalResponse:reply()}};
  const result=await originalStudioApplication(document,job);assert.equal(result.shots.length,2);assert.equal(result.operation,job.operation);
  await assert.rejects(originalStudioApplication(document,{...job,parentTaskId:undefined}),/冻结请求/);
  await assert.rejects(originalStudioApplication(document,{...job,originalRequest:{...second,system:second.system+"篡改"}}),/第二轮消息/);
});

test("yC两轮仍失败保留两份回包且不允许部分替换；输入/源/媒体/冻结消息变化阻止解码", async () => {
  const document = fixture(), request = await repair.buildOriginalReorderRequest(document, options);
  const first = await repair.decodeOriginalReorderResponse(document, request, "invalid original raw");
  assert.equal(first.status, "retry"); assert.deepEqual(first.acceptedShotIds, []);
  const second = await repair.buildOriginalReorderRequest(document, { ...options, requestKey: "repair_request_002" }, first.continuation);
  const failed = await repair.decodeOriginalReorderResponse(document, second, "second invalid raw");
  assert.equal(failed.status, "failed"); assert.equal(failed.receipts.length, 2); assert.equal(failed.application, undefined);
  for (const edit of [value => { value.script += "新原文"; }, value => { value.assets[0].description = "新设定"; },
    value => { value.shots[0].videoUrl = "/just-generated.mp4"; }, value => { value.settings.visualStyle = "水墨"; }]) {
    const changed = canonical(document); edit(changed);
    await assert.rejects(repair.decodeOriginalReorderResponse(changed, request, reply()), /已变化/);
  }
  const altered = canonical(request); altered.system += "非原system";
  assert.throws(() => repair.validateFrozenOriginalReorderRequest(altered), /冻结请求/);
  const declined = await repair.decodeOriginalReorderResponse(document, altered, reply());
  assert.equal(declined.status, "failed"); assert.match(declined.error, /冻结的原消息/);
});

test("currentShots只改变当前native数据，model snapshot/编号错配或伪造current不能导入", () => {
  const document = fixture(), current = repair.repairOriginalStudioDocument(document, 15, () => "current-id");
  const saved = { ...document, shots: current.shots, originalStoryboard: current.originalState };
  assert.equal(stateApi.originalShot(saved.originalStoryboard, "current-id").id, "current-id");
  const mismatch = canonical(saved); mismatch.originalStoryboard.currentShots[0].id = "wrong";
  assert.throws(() => readStudio(mismatch), /原始分镜快照/);
  const reordered = canonical(saved); reordered.originalStoryboard.shotIds[0] = "wrong";
  assert.equal(stateApi.originalProjectionCurrent(reordered), false);
});

test("原yC差分：首轮部分通过只补失败task，global验证失败重试全部，原成功缓存未重付费", { skip: !original }, async () => {
  const project = repair.originalRepairProject(fixture(), 8), raw = JSON.parse(reply()); raw.repairs[1].shots[0].timeline[0].nodeId = 2;
  for (const validateFailsFirst of [false, true]) {
    const messagesA = [], messagesB = [], receiptsA = [], receiptsB = [];
    async function drive(host, messages, receipts) {
      let calls = 0, validations = 0;
      return host.runReorder({ project: canonical(project), indices: [0, 1], modelId: "3", signal: new AbortController().signal,
        onReceipt: value => receipts.push(canonical(value)), validate() { if (validateFailsFirst && validations++ === 0) throw "global-review-failed"; } },
      async (_model, system, content) => { messages.push({ system, content }); calls++;
        return { content: !validateFailsFirst && calls === 1 ? JSON.stringify(raw) : reply(calls === 2 && !validateFailsFirst ? [2] : [1, 2]) }; });
    }
    const a = await drive(engine, messagesA, receiptsA), b = await drive(original.engine, messagesB, receiptsB);
    assert.deepEqual(messagesA, messagesB); assert.deepEqual(receiptsA, receiptsB);
    assert.deepEqual(a.repaired, canonical(b.repaired)); assert.equal(messagesA.length, 2);
    assert.deepEqual(JSON.parse(messagesA[1].content).tasks.map(task => task.shot), validateFailsFirst ? [1, 2] : [2]);
    assert.equal(a.shots.flatMap(shot => shot.timeline).map(beat => beat.dialogue ?? "").join(""), "你好。再见。");
  }
});

test("原Xu编辑差分：手工全文冲突/标题编辑/时间轴限制/无授权覆盖保持一致", { skip: !original }, () => {
  const shot = rawShot(); shot.prompt = kernel.renderStructuredPrompt(shot);
  const manual = { ...canonical(shot), prompt: "手工完整提示词" };
  const run = (host, value, patch) => { try { return { value: canonical(host.patchOriginalShot(value, patch)) }; }
    catch (error) { return { message: error.message, code: error.code }; } };
  for (const [source, patch] of [[shot, { title: "只改标题" }], [manual, { title: "保留手写全文" }],
    [manual, { sceneName: "走廊" }], [shot, { visual: "不允许整段改写" }], [shot, { prompt: "手改", durationSeconds: 10 }]])
    assert.deepEqual(run(kernel, source, patch), run(original.kernel, source, patch));
  assert.equal(run(kernel, manual, { sceneName: "走廊" }).code, "MANUAL_PROMPT_CONFLICT");
});
