import assert from "node:assert/strict";
import { readFile } from "node:fs/promises";
import { createHash } from "node:crypto";
import { after, test } from "node:test";
import { resolve } from "node:path";
import * as kernel from "../src/creation/laoma-kernel.js";
import * as engine from "../src/creation/laoma-director-engine.js";
import { componentServer } from "./helpers/component-host.mjs";
import { hasOriginalArtifacts, originalPureHost } from "./helpers/laoma-original-host.mjs";
import { input, director15Response, legacyResponse, project, rawShot } from "./fixtures/laoma-original-cases.mjs";

const server = await componentServer(resolve(import.meta.dirname, ".."));
after(() => server.close());
const settings = await server.ssrLoadModule("/src/creation/laoma-inference-settings.ts");
const workflow = await server.ssrLoadModule("/src/creation/laoma-original-workflow.ts");
const golden = JSON.parse(await readFile(new URL("./fixtures/laoma-original-golden.json", import.meta.url), "utf8"));
const original = await hasOriginalArtifacts() ? await originalPureHost() : undefined;
const canonical = value => JSON.parse(JSON.stringify(value));
const hashRequest = ({ modelId, system, content, singleRequestKey, maxOutputTokens }) => createHash("sha256")
  .update(JSON.stringify({ modelId, system, content, singleRequestKey, maxOutputTokens })).digest("hex");
const storage = saved => ({ getItem() { return typeof saved === "string" ? saved : JSON.stringify(saved); }, setItem() {} });
function outcome(run) { try { return { value: canonical(run()) }; } catch (error) { return { error: error.message, code: error.code, correctionHint: error.correctionHint }; } }
async function asyncOutcome(run) { try { return { value: canonical(await run()) }; } catch (error) { return { error: error.message, code: error.code, correctionHint: error.correctionHint }; } }
function driverInput(template) { return { ...input(template), signal: new AbortController().signal, recovery: new Map() }; }
function drive(host, template, transport) {
  const source = driverInput(template);
  return template === "短剧15秒分镜专用" ? host.parseDirector15(source, transport) : host.parseLegacy(source, transport, 0, { remaining: 1 });
}
async function capture(host, template) {
  let request;
  const captured = new Error("CAPTURED");
  await assert.rejects(drive(host, template, async (modelId, system, content, options) => {
    request = { modelId, system, content, singleRequestKey: options?.singleRequestKey, maxOutputTokens: options?.maxOutputTokens }; throw captured;
  }), error => error === captured);
  return request;
}

test("原始来源golden：6种旧模板真实完整请求逐字一致，当前特殊模板绝不套旧分支", async () => {
  for (const [template, expectedHash] of Object.entries(golden.requests)) {
    const request = await workflow.buildOriginalDirectorRequest(input(template));
    assert.equal(hashRequest(request), expectedHash, template);
    assert.match(request.system, /原文|原剧情/);
    assert.equal(JSON.parse(request.content).script, project.scriptText);
  }
  for (const template of ["智能导演分镜", "短剧专用15秒分镜", "短剧专用30秒分镜"])
    await assert.rejects(workflow.buildOriginalDirectorRequest(input(template)), /原分段服务协议/);
});

test("原始来源golden：原_0完整compact解码与O2编号还原保留rawShots、摄影和已打包结果", async () => {
  for (const [template, raw] of [["短剧15秒分镜专用", director15Response], ["标准分镜", legacyResponse]]) {
    const request = await workflow.buildOriginalDirectorRequest(input(template));
    const actual = await workflow.decodeOriginalDirectorResponse(input(template), raw, request);
    assert.deepEqual(canonical(actual), golden.results[template]);
    assert.equal(actual.rawShots[0].timeline[0].shotSize, "中景");
    assert.equal(actual.shots.flatMap(shot => shot.timeline).map(beat => beat.dialogue ?? "").join(""), "你好。");
    await assert.rejects(workflow.decodeOriginalDirectorResponse({ ...input(template), chunk: "林夏：修改了。" }, raw, request), /冻结的原请求不一致/);
  }
});

test("原始来源golden：6/15/30秒与智能时长打包保持原始快照和精确时间轴", () => {
  for (const fixture of golden.packs) {
    const before = JSON.stringify(fixture.shots);
    const actual = kernel.packStoryboards(fixture.shots, fixture.duration, undefined, fixture.intelligent);
    assert.deepEqual(canonical(actual), fixture.result);
    assert.equal(JSON.stringify(fixture.shots), before);
  }
});

test("原始raw/pack/回包随分镜备份恢复，并保留可再次撤回的当前快照", async () => {
  const { parseScreenplay, buildStoryboards } = await server.ssrLoadModule("/src/creation/algorithms.ts");
  const { emptyStudio } = await server.ssrLoadModule("/src/creation/studio-document.ts");
  const { withStoryboardBackup, restoreStoryboardBackup } = await server.ssrLoadModule("/src/creation/storyboard-workflow.ts");
  const { originalEditorFingerprint } = await server.ssrLoadModule("/src/creation/original-storyboard-state.ts");
  const parsed = parseScreenplay(project.scriptText), shots = buildStoryboards(parsed.beats, { targetDurationSeconds: 15 });
  const packed = structuredClone(golden.results["标准分镜"]);
  const originalStoryboard = { version: 1, sourceScript: project.scriptText, sourceRevision: 1, template: "标准分镜", responseText: legacyResponse,
    rawShots: structuredClone(packed.rawShots), packed, shotIds: shots.map(shot => shot.id), editorFingerprint: originalEditorFingerprint(shots) };
  const document = { ...emptyStudio(), script: project.scriptText, analysedScript: project.scriptText, storyboardSourceScript: project.scriptText,
    beats: parsed.beats, assets: parsed.assets, shots, originalStoryboard };
  const backup = withStoryboardBackup(document);
  backup.originalStoryboard.responseText = "当前草稿另一次原回包";
  const restored = restoreStoryboardBackup(backup);
  assert.deepEqual(canonical(restored.originalStoryboard), originalStoryboard);
  assert.equal(restoreStoryboardBackup(restored).originalStoryboard.responseText, "当前草稿另一次原回包");
  assert.equal(restored.storyboardBackup.storyboardBackup, undefined);
});

test("输入合同禁止不一致专用模板、非法修订/资产容量；身份字段仅revision3/4发送", () => {
  for (const value of [null, { duration: 10, timingMode: "fixed", density: "relaxed" },
    { duration: 15, timingMode: "intelligent", density: "relaxed", promptTemplate: "short-drama-15" },
    { duration: 30, timingMode: "fixed", density: "relaxed", promptTemplate: "short-drama-15" },
    { duration: 15, timingMode: "fixed", density: "relaxed", promptTemplateRevision: 4 }])
    assert.throws(() => kernel.normalizeSegmentSettings(value));
  const assets = [{ id: "look", name: "林夏雨衣", description: "雨衣", identityId: "c1", lookStage: "雨中", lookEvidence: "未发送证据" }];
  for (const revision of [2, 3, 4]) {
    const actual = kernel.normalizeSegmentInput({ script: project.scriptText, characters: assets, scenes: [], props: [],
      settings: { duration: 15, timingMode: "fixed", density: "relaxed", promptTemplate: "short-drama-15", promptTemplateRevision: revision } });
    assert.equal(actual.characters[0].identityId, revision >= 3 ? "c1" : undefined);
    assert.equal(actual.characters[0].lookEvidence, undefined);
  }
  assert.throws(() => kernel.normalizeSegmentInput({ script: project.scriptText, characters: Array(301).fill(assets[0]), scenes: [], props: [] }), /容量/);
});

test("原始本地修复保留不变结果、拒绝完整prompt手改、冲突和镜头ID碰撞", () => {
  const shot = rawShot(); shot.prompt = kernel.renderStructuredPrompt(shot);
  const persisted = { ...shot, id: "shot-1", imageUrl: "/actual.png", videoTaskId: "video-task" };
  const unchanged = engine.repairLocal({ ...project, storyboards: [persisted] }, 15, () => "new-id");
  assert.equal(unchanged.retained, 1); assert.deepEqual(canonical(unchanged.shots[0]), persisted);
  assert.throws(() => engine.repairLocal({ ...project, storyboards: [{ ...persisted, prompt: "手改" }] }, 15), /手工修改/);
  const second = { ...structuredClone(persisted), id: "shot-2", linkedAssetIds: ["a"] };
  const first = { ...structuredClone(persisted), excludedAssetIds: ["a"] };
  assert.throws(() => engine.repairLocal({ ...project, storyboards: [first, second] }, 15), /关联与排除冲突/);
  const long = { ...rawShot("你好，明天请按时到场，我们还需要准备很多东西。"), id: "long" };
  long.prompt = kernel.renderStructuredPrompt(long);
  assert.throws(() => engine.repairLocal({ ...project, storyboards: [long] }, 1, () => "duplicate"), /编号冲突/);
});

test("纯离线差分：原始VM与移植函数的模板恢复/默认/日志分支一致", { skip: !original }, () => {
  const candidates = [null, "invalid json", {}, { template: "FAKE", modelId: 1 },
    { preferredDuration: 10, stateReviewMode: "same", timingMode: "intelligent", density: "compact", speechRate: "fast", modelId: "kuaipao-gpt-6.1-sol", promptTemplateRevision: 3 }];
  for (const template of settings.LAOMA_DIRECTOR_TEMPLATES) for (const candidate of candidates) {
    const value = candidate && typeof candidate === "object" ? { ...candidate, template } : candidate;
    const actual = settings.readInferenceSettings("p", null, storage(value), template);
    assert.deepEqual(canonical(actual), canonical(original.settings.read("p", null, storage(value), template)));
    const recoveries = [{}, { preserveLegacyRecovery: true }, { hasStoryboards: true, existingTemplate: "标准分镜" },
      { savedSettings: { duration: 30, timingMode: "intelligent", density: "compact", speechRate: "fast" } },
      { savedSettings: { duration: 15, timingMode: "fixed", density: "relaxed", promptTemplate: "short-drama-15", promptTemplateRevision: 2 } },
      { preserveLegacyRecovery: true, savedSettings: { duration: 30, timingMode: "fixed", density: "relaxed", promptTemplate: "short-drama-30", promptTemplateRevision: 3 } }];
    for (const recovery of recoveries)
      assert.deepEqual(canonical(settings.recoverInferenceSettings(actual, recovery)), canonical(original.settings.recover(actual, recovery)));
  }
  for (const value of [null, "corrupt", {}, { request: { segmentInput: { settings: { duration: 15, timingMode: "fixed", density: "relaxed" } } } }]) {
    const journal = { getItem(key) { return key.startsWith("storyboard-verbatim-v1:") ? typeof value === "string" ? value : JSON.stringify(value) : null; } };
    assert.deepEqual(canonical(settings.readPendingInferenceSettings("p", undefined, journal)), canonical(original.settings.pending("p", undefined, journal)));
  }
});

test("纯离线差分：打包边界、动作前后、长句、金额、无声段与错误保持原规则", { skip: !original }, () => {
  const examples = ["你好。", "￥123,456.78元，10:30见。", "一二三四五六七八九十。".repeat(18), "12345678901234567890", "👩‍👩‍👧‍👦 ＡＢＣ，下一位。", ""];
  for (const text of examples) for (const duration of [1, 6, 15, 30]) for (const intelligent of [false, true]) {
    const a = rawShot(text), b = rawShot("下一句。");
    const cases = [[a], [a, b], [a, { ...b, sceneName: "走廊", structuredPrompt: { ...b.structuredPrompt, scenes: ["走廊"] } }]];
    const action = structuredClone(a); action.timeline[0].verifiedSourceAction = "林夏站起来。";
    Object.assign(action.timeline[0].continuityState, { end: "林夏站着。", changeAt: "end", evidence: "林夏站起来。" }); cases.push([action]);
    for (const shots of cases) {
      const sourceA = [], sourceB = [];
      assert.deepEqual(outcome(() => kernel.packStoryboards(shots, duration, undefined, intelligent, ids => sourceA.push(ids))),
        outcome(() => original.kernel.packStoryboards(shots, duration, undefined, intelligent, ids => sourceB.push(ids))));
      assert.deepEqual(canonical(sourceA), canonical(sourceB));
    }
    assert.deepEqual(outcome(() => kernel.splitDialogueAtoms(text, duration)), outcome(() => original.kernel.splitDialogueAtoms(text, duration)));
  }
});

test("纯离线差分：6旧模板单次请求与原_0/O2完整解析，包括坏回包，逐字段一致", { skip: !original }, async () => {
  for (const template of Object.keys(golden.requests)) assert.deepEqual(canonical(await capture(engine, template)), canonical(await capture(original.engine, template)));
  const badLegacy = JSON.parse(legacyResponse); badLegacy.shots[0].timeline[0].dialogueIds = [2];
  const bad15 = JSON.parse(director15Response); bad15.shots[0].b[0][4] = ["D9"];
  for (const [template, raws] of [["标准分镜", [legacyResponse, JSON.stringify(badLegacy), "not json", '{"shots":[]}']],
    ["短剧15秒分镜专用", [director15Response, JSON.stringify(bad15), "not json", '{"shots":[]}']]]) for (const raw of raws) {
      let callsA = 0, callsB = 0;
      const actual = await asyncOutcome(() => drive(engine, template, async () => { callsA++; return { content: raw }; }));
      const expected = await asyncOutcome(() => drive(original.engine, template, async () => { callsB++; return { content: raw }; }));
      assert.deepEqual(actual, expected, template); assert.equal(callsA, callsB); assert.equal(callsA, 1);
    }
});

test("纯离线差分：局部重排仅使用选中节点，缺号/重写原文拒绝，原字回填", { skip: !original }, () => {
  const shot = rawShot(); shot.prompt = kernel.renderStructuredPrompt(shot);
  const source = { ...project, storyboards: [{ ...shot, id: "shot-1" }] };
  const contextA = engine.buildReorderPrompt(source, [0]), contextB = original.engine.buildReorderPrompt(source, [0]);
  assert.deepEqual(canonical(contextA), canonical(contextB));
  assert.deepEqual(contextA.tasks[0].nodes.map(node => [node.dialogue, node.speaker]), [["你好。", "林夏"]]);
  for (const indices of [[], [0, 0], [1], Array(9).fill(0)])
    assert.deepEqual(outcome(() => engine.buildReorderPrompt(source, indices)), outcome(() => original.engine.buildReorderPrompt(source, indices)));
  const reply = { repairs: [{ shot: 1, shots: [{ title: "问候", sceneName: "客厅", timeline: [
    { nodeId: 1, shotSize: "中景", camera: "固定", continuityState: { start: "林夏坐在沙发。", end: "林夏坐在沙发。", domain: "客厅|现实|D1" } },
  ], structuredPrompt: { characters: ["林夏"], scenes: ["客厅"], props: [] } }] }] };
  for (const version of [reply, { repairs: [] }, { repairs: [reply.repairs[0], reply.repairs[0]] }]) {
    assert.deepEqual(outcome(() => engine.parseReorderReply(JSON.stringify(version), source, contextA, () => "fresh")),
      outcome(() => original.engine.parseReorderReply(JSON.stringify(version), source, contextB, () => "fresh")));
  }
  const parsed = engine.parseReorderReply(JSON.stringify(reply), source, contextA, () => "fresh");
  assert.equal(parsed.shots[0].dialogue, "你好。"); assert.equal(parsed.shots[0].timeline[0].speaker, "林夏");
});

test("纯离线差分：原视频样音归一化与最小时长、叙事边界完全相同", { skip: !original }, () => {
  for (const value of [null, [], [{ characterId: "c1", url: "https://example.test/api/uploads/voice.wav", durationSeconds: 3 }],
    [{ characterId: "c1", url: "https://example.test/api/uploads/voice.wav#secret", durationSeconds: 3 }],
    [{ characterId: "c1", url: "http://u:p@example.test/api/uploads/x", durationSeconds: 16 }]])
    assert.deepEqual(canonical(kernel.normalizeVoiceReferences(value)), canonical(original.kernel.normalizeVoiceReferences(value)));
  for (const model of ["wan3.0-video-bailian", "grok", ""]) assert.equal(kernel.modelMinimumDuration(model), original.kernel.modelMinimumDuration(model));
  const before = rawShot().timeline[0], after = structuredClone(before); after.continuityState.domain = "客厅|闪回|D2";
  assert.equal(kernel.hasBeatBoundary(before, after), original.kernel.hasBeatBoundary(before, after));
});

test("纯离线差分：原t0素材编号绑定、角色造型、去重、末帧与原台词保持相同", { skip: !original }, () => {
  const source = { ...structuredClone(project), characters: [{ ...project.characters[0], imageUrl: "https://assets.test/character.png" }],
    scenes: [{ ...project.scenes[0], imageUrl: "https://assets.test/scene.png" }] };
  const shot = rawShot("林夏，你好。"); shot.prompt = kernel.renderStructuredPrompt(shot);
  shot.referenceImages = ["https://assets.test/character.png", "https://assets.test/additional.png"];
  for (const requireImages of [false, true]) for (const actualTail of [undefined, "https://assets.test/tail.png"]) {
    const actual = outcome(() => engine.buildVideoBindings(source, shot, shot.prompt, actualTail, { requireImages, modelId: "grok" }));
    const expected = outcome(() => original.engine.buildVideoBindings(source, shot, shot.prompt, actualTail, { requireImages, modelId: "grok" }));
    assert.deepEqual(actual, expected);
    assert.ok(actual.value, actual.error);
    assert.equal(actual.value.images.filter(image => image.url === "https://assets.test/character.png").length, 1);
    assert.ok(actual.value.prompt.includes("林夏，你好。"));
    assert.equal(actual.value.bindings[0].imageIndex, 1);
  }
  const missingImages = { ...structuredClone(source), characters: [{ ...project.characters[0] }], scenes: [{ ...project.scenes[0] }] };
  for (const requireImages of [false, true]) assert.deepEqual(
    outcome(() => engine.buildVideoBindings(missingImages, shot, shot.prompt, undefined, { requireImages })),
    outcome(() => original.engine.buildVideoBindings(missingImages, shot, shot.prompt, undefined, { requireImages })));
});
