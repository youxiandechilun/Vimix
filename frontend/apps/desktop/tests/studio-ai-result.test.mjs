import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { componentServer } from "./helpers/component-host.mjs";
const server = await componentServer(resolve(import.meta.dirname, ".."));
after(() => server.close());
const { mergeStudioAiAssets, mapStudioAiShots, prepareStudioAiApplication } = await server.ssrLoadModule("/src/creation/studio-ai-result.ts");
const { emptyStudio, readStudio } = await server.ssrLoadModule("/src/creation/studio-document.ts");
const { parseScreenplay, buildStoryboards, validateDialogueCoverage } = await server.ssrLoadModule("/src/creation/algorithms.ts");
const script = "场景：咖啡店\n林夏：我们出发，去找答案。\n林夏穿上雨衣，拿起杯子。";
const source = () => { const parsed = parseScreenplay(script); return { ...emptyStudio(), script, analysedScript: script, storyboardSourceScript: script, beats: parsed.beats, assets: parsed.assets, shots: buildStoryboards(parsed.beats, { targetDurationSeconds: 15 }) }; };
const job = (operation, result) => ({ taskId: 70, projectId: 8, operation, sourceRevision: 3, sourceScript: script, status: "SUCCEEDED", textModelId: 4, priceVersionId: 7, isDev: false, result, errorCode: null, errorMessage: null, createdAt: "2026-10-27T12:00:00Z", updatedAt: "2026-10-27T12:01:00Z", clientRequestId: "request_123456" });
const shotResult = shots => shots.map(shot => ({ title: shot.title, scene: shot.sceneName, visual: shot.visual, durationSeconds: shot.durationSeconds, characters: shot.characters, startState: shot.startState, endState: shot.endState, transition: shot.transition,
  sources: shot.timeline.map(beat => ({ beatId: beat.sourceBeatId, start: beat.sourceStart, end: beat.sourceEnd, startSeconds: beat.startSeconds, endSeconds: beat.endSeconds })) }));

test("单项AI描述只更新当前目标，保留图片、身份、原文与其他设定", () => {
  for (const kind of ["character", "scene", "prop"]) {
    const document = source(), target = { id: "target", kind, name: " 用户设定 ", description: " 原描述 " };
    document.assets.push({ ...target, assetId: 19, imageUrl: "/user.png", referenceAssetIds: [21], referenceImages: ["/ref.png"], ...(kind === "character" ? { voiceDescription: "用户声线" } : {}) });
    const before = structuredClone(document), task = { ...job("ASSET_DESCRIPTION", { assetDescription: { ...target, description: "AI优化后的静态描述" } }), targetAsset: target };
    const prepared = prepareStudioAiApplication(task, document), expected = structuredClone(document.assets);
    expected.at(-1).description = "AI优化后的静态描述";
    assert.deepEqual(prepared.assets, expected); assert.deepEqual(prepared.beats, document.beats);
    assert.equal(prepared.shots, undefined); assert.equal(prepared.updatedAssets, 1); assert.equal(prepared.addedAssets, 0);
    assert.deepEqual(document, before);
    for (const change of [{ name: "新名称" }, { description: "用户刚编辑" }, { kind: kind === "prop" ? "scene" : "prop" }]) {
      const changed = structuredClone(document); Object.assign(changed.assets.at(-1), change);
      assert.throws(() => prepareStudioAiApplication(task, changed), /已变化/);
    }
    assert.throws(() => prepareStudioAiApplication(task, { ...document, script: script + "新原文" }), /原文不同/);
    assert.throws(() => prepareStudioAiApplication({ ...task, result: { assetDescription: { ...target, id: "other" } } }, document), /目标快照/);
  }
});

test("AI分镜可选摄影字段透传，旧结果仍可应用，过长字段被拒绝", () => {
  const document = source(), incoming = shotResult(document.shots);
  incoming[0].shotSize = "中景"; incoming[0].camera = "缓慢推进"; incoming[0].cameraPosition = "平视";
  const result = prepareStudioAiApplication(job("STORYBOARD", { shots: incoming }), document);
  assert.equal(result.shots[0].shotSize, "中景"); assert.equal(result.shots[0].camera, "缓慢推进"); assert.equal(result.shots[0].cameraPosition, "平视");
  incoming[0].cameraPosition = "x".repeat(161);
  assert.throws(() => prepareStudioAiApplication(job("STORYBOARD", { shots: incoming }), document), /机位/);
});

test("AI完整静态首帧描述通过应用与草稿往返原样保留，旧结果缺省兼容且超长不截断",()=>{
  const document=source(),incoming=shotResult(document.shots),exact="  第0秒静态画面：人物位于左侧，灰墙背景，窗外柔光，平视中景。\n"+"质感细节。".repeat(200);
  incoming[0].firstFramePrompt=exact;
  const result=prepareStudioAiApplication(job("STORYBOARD",{shots:incoming}),document);
  assert.equal(result.shots[0].firstFramePrompt,exact);
  assert.equal(readStudio(JSON.parse(JSON.stringify({...document,...result}))).shots[0].firstFramePrompt,exact);
  delete incoming[0].firstFramePrompt;
  assert.equal(prepareStudioAiApplication(job("STORYBOARD",{shots:incoming}),document).shots[0].firstFramePrompt,undefined);
  for(const value of ["字".repeat(2001),12,null]){
    incoming[0].firstFramePrompt=value;assert.throws(()=>prepareStudioAiApplication(job("STORYBOARD",{shots:incoming}),document),/静态首帧/);
    assert.throws(()=>readStudio({...document,shots:[{...document.shots[0],firstFramePrompt:value},...document.shots.slice(1)]}),/无效/);
  }
});

test("AI同名设定只补充描述，保留图片、素材编号、独立身份与既有造型，重复结果不制造重复角色", () => {
  const existing = [
    { id: "main", kind: "character", name: "林夏", description: "用户确定的黑发", imageUrl: "/user.png", assetId: 19, voiceDescription: "用户固定声线", referenceAssetIds: [31, 32], referenceImages: ["/31.png", "/32.png"] },
    { id: "look", kind: "character", name: "林夏雨夜", description: "用户的雨衣", identityId: "main", lookStage: "用户造型", imageUrl: "/look.png", assetId: 20 },
    { id: "cup", kind: "prop", name: "保温杯", description: "用户自建物品" },
  ];
  const before = structuredClone(existing);
  const result = mergeStudioAiAssets(existing, [
    { kind: "character", name: "林夏", description: "灰色外套", identityName: "错误的主身份", voiceDescription: "模型声线", sourceText: "林夏" },
    { kind: "character", name: "林夏雨夜", description: "防水材质", identityName: "另一个人", lookStage: "AI阶段", sourceText: "雨衣" },
    { kind: "scene", name: "咖啡店", description: "临街空间", sourceText: "咖啡店" },
    { kind: "scene", name: "咖啡店", description: "桌面有杯子", sourceText: "杯子" },
  ], 70, script);
  assert.equal(result.assets.length, 4); assert.equal(result.addedAssets, 1); assert.equal(result.updatedAssets, 2);
  assert.equal(result.assets[0].description, "用户确定的黑发\n灰色外套");
  assert.equal(result.assets[0].identityId, undefined); assert.equal(result.assets[0].voiceDescription, "用户固定声线");
  assert.equal(result.assets[0].assetId, 19); assert.equal(result.assets[0].imageUrl, "/user.png");
  assert.deepEqual(result.assets[0].referenceAssetIds, [31, 32]); assert.deepEqual(result.assets[0].referenceImages, ["/31.png", "/32.png"]);
  assert.notEqual(result.assets[0].referenceAssetIds, existing[0].referenceAssetIds); assert.notEqual(result.assets[0].referenceImages, existing[0].referenceImages);
  assert.equal(result.assets[1].identityId, "main"); assert.equal(result.assets[1].lookStage, "用户造型");
  assert.equal(result.assets[2].id, "cup"); assert.equal(result.assets[3].description, "临街空间\n桌面有杯子");
  assert.equal(result.assets[3].assetId, undefined); assert.equal(result.assets[3].imageUrl, undefined);
  assert.deepEqual(existing, before);
});

test("新造型在完整合并后引用唯一主身份，无原文证据和过量设定不得写入草稿", () => {
  const result = mergeStudioAiAssets([], [
    { kind: "character", name: "雨夜造型", description: "雨衣", identityName: "林夏", lookStage: "雨夜", sourceText: "雨衣" },
    { kind: "character", name: "林夏", description: "青年", sourceText: "林夏" },
  ], 70, script);
  assert.equal(result.assets[0].identityId, result.assets[1].id);
  assert.throws(() => mergeStudioAiAssets([], [{ kind: "character", name: "不存在的人", description: "描述", sourceText: "没有这段原文" }], 70, script), /原文证据/);
  const full = Array.from({ length: 100 }, (_, i) => ({ id: String(i), kind: "character", name: "原角色" + i, description: "" }));
  assert.throws(() => mergeStudioAiAssets(full, [{ kind: "character", name: "林夏", description: "", sourceText: "林夏" }], 70, script), /上限/);
});

test("AI分镜从原文UTF16区间恢复对白和动作，完整覆盖后才返回可保存结果", () => {
  const document = source(), before = structuredClone(document), incoming = shotResult(document.shots);
  incoming.forEach(shot => { shot.dialogue = "AI虚构对白"; });
  const prepared = prepareStudioAiApplication(job("STORYBOARD", { shots: incoming, warnings: [] }), document);
  assert.equal(validateDialogueCoverage(prepared.beats, prepared.shots).valid, true);
  assert.equal(prepared.shots.map(shot => shot.dialogue).join(""), document.shots.map(shot => shot.dialogue).join(""));
  assert.equal(prepared.shots.some(shot => shot.dialogue.includes("AI虚构")), false);
  assert.equal(readStudio({ ...document, beats: prepared.beats, shots: prepared.shots }).shots.length, incoming.length);
  assert.deepEqual(document, before);
});

test("漏词、错序、无效时段、Unicode半字符与不同剧本结果均阻止应用", () => {
  const document = source(), valid = shotResult(document.shots);
  const missing = structuredClone(valid); missing[0].sources[0].start++;
  assert.throws(() => mapStudioAiShots(missing, document.beats, 70), /原文|对白/);
  const timing = structuredClone(valid); timing[0].sources[0].startSeconds = 1;
  assert.throws(() => mapStudioAiShots(timing, document.beats, 70), /时间/);
  const duplicated = structuredClone(valid); duplicated.push(structuredClone(valid[0]));
  assert.throws(() => mapStudioAiShots(duplicated, document.beats, 70), /顺序|区间|原文/);
  assert.throws(() => prepareStudioAiApplication(job("STORYBOARD", { shots: valid }), { ...document, script: script + "新动作" }), /原文不同/);
  const emoji = parseScreenplay("林夏：😀出发。").beats;
  assert.throws(() => mapStudioAiShots([{ ...valid[0], sources: [{ beatId: emoji[0].id, start: 1, end: emoji[0].text.length, startSeconds: 0, endSeconds: 15 }] }], emoji, 70), /Unicode/);
  assert.throws(() => prepareStudioAiApplication({ ...job("ASSETS", { assets: [] }), isDev: true }, document), /正式AI/);
});

function auditFixture() {
  const document = source();
  document.assets = [
    { id: "hero", kind: "character", name: "林夏", description: "用户人物外观", assetId: 19, imageUrl: "/uploaded-hero.png", voiceDescription: "用户声线", referenceAssetIds: [31], referenceImages: ["/ref-hero.png"] },
    { id: "scene", kind: "scene", name: "咖啡店", description: "用户场景", assetId: 20, imageUrl: "/uploaded-scene.png" },
    { id: "cup", kind: "prop", name: "杯子", description: "原杯子", assetId: 21, imageUrl: "/uploaded-cup.png", referenceAssetIds: [32], referenceImages: ["/ref-cup.png"] },
  ];
  const result = {
    additions: [{ kind: "character", name: "林夏雨衣", description: "雨衣造型", identityName: "林夏", lookStage: "雨衣", sourceText: "林夏穿上雨衣，拿起杯子。", sourceQuote: "林夏穿上雨衣，拿起杯子。" }],
    corrections: [{ id: "cup", kind: "prop", name: "杯子", originalDescription: "原杯子", description: "杯子的静态描述", sourceQuote: "林夏穿上雨衣，拿起杯子。" }],
    coverage: [{ sourceId: 1, assets: [{ kind: "scene", name: "咖啡店" }] }, { sourceId: 2, assets: [{ kind: "character", name: "林夏" }] },
      { sourceId: 3, assets: [{ kind: "character", name: "林夏雨衣" }, { kind: "prop", name: "杯子" }] }],
    propChecks: [{ id: "cup", name: "杯子", fitsAllUses: false, uses: [{ sourceId: 3, state: "拿起" }], changeNames: ["杯子"] }], warnings: [],
  };
  return { document, task: { ...job("ASSET_AUDIT", result), sourceAssets: structuredClone(document.assets) } };
}

test("AI补漏根据冻结快照修正精确目标并新增造型，保留用户上传原图和辅助图", () => {
  const { document, task } = auditFixture(), before = structuredClone(document);
  const prepared = prepareStudioAiApplication(task, document), cup = prepared.assets.find(asset => asset.id === "cup"), outfit = prepared.assets.find(asset => asset.name === "林夏雨衣");
  assert.equal(prepared.addedAssets, 1); assert.equal(prepared.updatedAssets, 1);
  assert.equal(cup.description, "杯子的静态描述"); assert.equal(cup.assetId, 21); assert.equal(cup.imageUrl, "/uploaded-cup.png");
  assert.deepEqual(cup.referenceAssetIds, [32]); assert.deepEqual(cup.referenceImages, ["/ref-cup.png"]);
  assert.equal(outfit.identityId, "hero"); assert.equal(outfit.assetId, undefined); assert.equal(outfit.imageUrl, undefined);
  assert.deepEqual(prepared.assets.find(asset => asset.id === "hero"), document.assets[0]);
  assert.match(prepared.warnings.join(" "), /不同使用状态/); assert.deepEqual(document, before);
});

test("AI补漏期间目标改名、描述、身份、锁定状态或删除变化均拒绝旧修正", () => {
  const { document, task } = auditFixture();
  for (const update of [{ name: "保温杯" }, { description: "用户新写的描述" }, { identityId: "hero" }, { identityLocked: true }]) {
    const changed = structuredClone(document); Object.assign(changed.assets.find(asset => asset.id === "cup"), update);
    assert.throws(() => prepareStudioAiApplication(task, changed), /已变化/);
  }
  const removed = structuredClone(document); removed.assets = removed.assets.filter(asset => asset.id !== "cup");
  assert.throws(() => prepareStudioAiApplication(task, removed), /已变化/);
  assert.throws(() => prepareStudioAiApplication({ ...task, sourceAssets: undefined }, document), /快照/);
  const forged = structuredClone(task); forged.result.corrections[0].id = "other-project-asset";
  assert.throws(() => prepareStudioAiApplication(forged, document), /已变化/);
});

test("AI识别和补漏都不能覆盖已固定的外观、原图、参考图、身份或声线", () => {
  const { document, task } = auditFixture(); document.assets[0].identityLocked = true; task.sourceAssets = structuredClone(document.assets);
  task.result.additions = []; task.result.corrections = [{ id: "hero", kind: "character", name: "林夏", originalDescription: "用户人物外观", description: "模型想改的人物", sourceQuote: "林夏穿上雨衣，拿起杯子。" }];
  const before = structuredClone(document.assets[0]), audit = prepareStudioAiApplication(task, document);
  assert.deepEqual(audit.assets[0], before); assert.equal(audit.updatedAssets, 0); assert.match(audit.warnings.join(" "), /已固定/);
  const identified = mergeStudioAiAssets(document.assets, [{ kind: "character", name: "林夏", description: "另一种描述", voiceDescription: "另一声线", identityName: "其他人", lookStage: "改变阶段", sourceText: "林夏" }], 80, script);
  assert.deepEqual(identified.assets[0], before); assert.equal(identified.updatedAssets, 0); assert.match(identified.warnings.join(" "), /已固定/);
});

test("AI补漏任务期间用户新建同名设定，新增建议不得变成未经快照核验的描述修正", () => {
  const { document, task } = auditFixture();
  document.assets.push({ id: "user-new-outfit", kind: "character", name: "林夏雨衣", description: "用户刚上传的造型", assetId: 90, imageUrl: "/new-user-outfit.png" });
  assert.throws(() => prepareStudioAiApplication(task, document), /新增|已变化|重新校对/);
  assert.equal(document.assets.at(-1).description, "用户刚上传的造型");
});

function refinementFixture(operation = "STORYBOARD_REFINE", all = false) {
  const document = source(); document.shots = buildStoryboards(document.beats, { targetDurationSeconds: 3 });
  assert.ok(document.shots.length >= 2);
  const target = document.shots[0]; target.prompt = "用户手写的画面要求"; target.linkedAssetIds = [document.assets[0].id]; target.excludedAssetIds = [];
  target.imageUrl = "/old-image.png"; target.videoUrl = "/old-video.mp4"; target.imageCandidateId = 301; target.videoCandidateId = 302;
  target.firstFrameAssetId = 9001; target.firstFrameUrl = "/old-frame.png"; target.firstFrameSignature = "a".repeat(64);
  const targets = structuredClone(all ? document.shots : [target]);
  const incoming = shotResult(targets).map((shot, index) => ({ ...shot, id: targets[index].id, visual: "优化后的摄影与动作", shotSize: "近景", camera: "缓慢推进", cameraPosition: "平视",
    durationSeconds: shot.durationSeconds * .8, sources: shot.sources.map(piece => ({ ...piece, startSeconds: piece.startSeconds * .8, endSeconds: piece.endSeconds * .8 })) }));
  return { document, task: { ...job(operation, { shots: incoming, warnings: [] }), targetShots: targets } };
}

test("单镜优化保持镜头id、原文和区间，允许合法镜长及时间调整并保留手写提示词与引用", () => {
  const { document, task } = refinementFixture(), before = structuredClone(document), target = document.shots[0];
  const prepared = prepareStudioAiApplication(task, document), updated = prepared.shots[0];
  assert.equal(updated.id, target.id); assert.equal(updated.order, target.order); assert.equal(updated.prompt, target.prompt);
  assert.deepEqual(updated.linkedAssetIds, target.linkedAssetIds); assert.deepEqual(updated.excludedAssetIds, target.excludedAssetIds);
  assert.equal(updated.durationSeconds, target.durationSeconds * .8); assert.equal(updated.shotSize, "近景"); assert.equal(updated.camera, "缓慢推进");
  assert.equal(updated.dialogue, target.dialogue); assert.deepEqual(updated.sourceBeatIds, target.sourceBeatIds);
  assert.deepEqual(updated.timeline.map(({ startSeconds, endSeconds, ...text }) => text), target.timeline.map(({ startSeconds, endSeconds, ...text }) => text));
  assert.equal(updated.imageUrl, undefined); assert.equal(updated.videoUrl, undefined); assert.equal(updated.firstFrameAssetId, undefined);
  assert.equal(validateDialogueCoverage(prepared.beats, prepared.shots).valid, true); assert.deepEqual(document, before);
  assert.equal(prepared.shots[1].id, document.shots[1].id); assert.equal(prepared.shots[1].visual, document.shots[1].visual);
});

test("全部逐镜细化保持全部原镜头编号与逐字原文，合法时长调整后可持久保存", () => {
  const { document, task } = refinementFixture("STORYBOARD_DETAIL", true), prepared = prepareStudioAiApplication(task, document);
  assert.deepEqual(prepared.shots.map(shot => shot.id), document.shots.map(shot => shot.id));
  assert.equal(validateDialogueCoverage(prepared.beats, prepared.shots).valid, true);
  assert.equal(readStudio({ ...document, shots: prepared.shots }).shots.length, document.shots.length);
  assert.equal(prepared.shots[0].prompt, "用户手写的画面要求");
});

test("优化期间改目标内容、补充提示词或引用会拒用，显示用媒体元数据变化仍可应用", () => {
  const { document, task } = refinementFixture();
  for (const update of [{ visual: "新画面" }, { prompt: "新手写要求" }, { linkedAssetIds: [] }, { durationSeconds: 4 }, { camera: "环绕" }]) {
    const changed = structuredClone(document); Object.assign(changed.shots[0], update);
    assert.throws(() => prepareStudioAiApplication(task, changed), /目标分镜已变化/);
  }
  const media = structuredClone(document); Object.assign(media.shots[0], { imageUrl: "/new-signed.png", videoCandidateId: 900, firstFrameAssetId: 9999, firstFrameUrl: "/refreshed-frame.png" });
  assert.doesNotThrow(() => prepareStudioAiApplication(task, media));
  for (const mutate of [item => item.id = "wrong-shot", item => item.sources[0].start++, item => item.sources[0].endSeconds = item.durationSeconds + 1]) {
    const invalid = structuredClone(task); mutate(invalid.result.shots[0]);
    assert.throws(() => prepareStudioAiApplication(invalid, document), /分镜已变化|原文区间|时间轴/);
  }
});

test("分阶段拆镜和全量重编排沿同一完整原文校验，不接受未知操作或残缺区间", () => {
  const document = source();
  for (const operation of ["STORYBOARD_SPLIT", "STORYBOARD_REGENERATE"]) {
    const prepared = prepareStudioAiApplication(job(operation, { shots: shotResult(document.shots) }), document);
    assert.equal(validateDialogueCoverage(prepared.beats, prepared.shots).valid, true);
    const broken = shotResult(document.shots); broken[0].sources[0].start++;
    assert.throws(() => prepareStudioAiApplication(job(operation, { shots: broken }), document), /原文|对白/);
  }
  assert.throws(() => prepareStudioAiApplication(job("UNKNOWN_OPERATION", {}), document), /正式AI/);
});
