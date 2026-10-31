import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { componentServer, mountComponent, click, textOf, settle } from "./helpers/component-host.mjs";

const server = await componentServer(resolve(import.meta.dirname, ".."), { hoistStatic: false });
after(() => server.close());
const { emptyStudio, readStudio, studioPlanDraft } = await server.ssrLoadModule("/src/creation/studio-document.ts");
const { parseScreenplay, buildStoryboards, validateDialogueCoverage } = await server.ssrLoadModule("/src/creation/algorithms.ts");
const { buildDirectedStoryboards, withStoryboardBackup, restoreStoryboardBackup, repairStoryboards } = await server.ssrLoadModule("/src/creation/storyboard-workflow.ts");
const { splitCreationShot } = await server.ssrLoadModule("/src/creation/shot-editing.ts");
const StoryboardStudio = (await server.ssrLoadModule("/src/components/studio/StoryboardStudio.vue")).default;
const script = "场景：咖啡店\n林夏：你终于来了，我一直在这里等你，今天请把那封信交给我。\n林夏拿起桌上的信封，打开后缓缓站起来。";
function fixture() {
  const parsed = parseScreenplay(script);
  return { ...emptyStudio(), script, analysedScript: script, storyboardSourceScript: script,
    beats: parsed.beats, assets: parsed.assets, shots: buildStoryboards(parsed.beats, { targetDurationSeconds: 15 }) };
}
const button = (view, label) => view.nodes().find(node => node.tag === "button" && textOf(node).trim() === label);
const labelled = (view, label) => view.nodes().find(node => node.props["aria-label"] === label);
const canonical = value => JSON.parse(JSON.stringify(value));
const total = shots => shots.reduce((sum, shot) => sum + shot.durationSeconds, 0);

test("15/30秒导演段按实际6秒能力拆片，保持总时长、UTF16原文、说话人与可提交执行快照", () => {
  for (const [template, duration] of [["FIXED_15", 15], ["FIXED_30", 30]]) {
    const document = fixture(); document.settings.storyboardTemplate = template; document.settings.directorRevision = 4;
    const logical = buildDirectedStoryboards(document, 60), result = buildDirectedStoryboards(document, 6);
    assert.equal(total(result.shots), total(logical.shots));
    assert.equal(result.groups.length, logical.groups.length);
    assert.ok(result.shots.every(shot => shot.durationSeconds >= 1 && shot.durationSeconds <= 6));
    assert.ok(result.groups.every(group => group.targetDurationSeconds === duration && group.shotIds.length >= Math.ceil(duration / 6)));
    assert.equal(new Set(result.shots.map(shot => shot.id)).size, result.shots.length);
    assert.equal(validateDialogueCoverage(document.beats, result.shots).valid, true);
    const submitted = studioPlanDraft({ ...document, shots: result.shots, storyboardGroups: result.groups }, "导演分镜", { maxShotDurationSeconds: 6 });
    assert.ok(submitted.shots.every(shot => shot.durationMs <= 6000));
    assert.ok(result.shots.every(shot => !shot.shotSize && !shot.cameraPosition && !shot.camera), "旧扁平草稿不能按序号编造摄影设计");
    assert.equal(submitted.shots.map(shot => shot.copyText).join(""), document.beats.filter(beat => beat.kind === "dialogue").map(beat => beat.text).join(""));
  }
});

test("短对白不能靠空原文或重复台词凑出30秒的五个6秒片段，失败保留原稿", () => {
  const parsed = parseScreenplay("林夏：你好。");
  const document = { ...emptyStudio(), script: "林夏：你好。", analysedScript: "林夏：你好。", beats: parsed.beats, assets: parsed.assets,
    settings: { ...emptyStudio().settings, storyboardTemplate: "FIXED_30" } };
  const before = JSON.stringify(document);
  assert.throws(() => buildDirectedStoryboards(document, 6), /对白|拆分/);
  assert.equal(JSON.stringify(document), before);
  assert.equal(validateDialogueCoverage(parsed.beats, buildDirectedStoryboards(document, 60).shots).valid, true);
});

test("备份只保存一层并在原剧本版本还原，保留当前编辑可再次撤回，坏备份和伪首帧拒绝导入", () => {
  const original = fixture(); original.shots[0].imageUrl = "/first.png";
  const backed = withStoryboardBackup(original);
  assert.equal(backed.storyboardBackup.shots[0].imageUrl, "/first.png");
  backed.shots[0].visual = "修改后的画面";
  const restored = restoreStoryboardBackup(backed);
  assert.deepEqual(restored.shots, canonical(original.shots));
  assert.equal(restoreStoryboardBackup(restored).shots[0].visual, "修改后的画面");
  assert.equal(restored.storyboardBackup.storyboardBackup, undefined);
  assert.throws(() => restoreStoryboardBackup({ ...restored, script: "新剧本" }), /其他剧本版本/);
  const invalid = structuredClone(restored); invalid.storyboardBackup.shots[0].timeline[0].sourceStart = -1;
  assert.throws(() => readStudio(invalid), /无效/);
  for (const fields of [{ firstFrameAssetId: 0 }, { firstFrameAssetId: 9, firstFrameUrl: "/frame.png" },
    { firstFrameAssetId: 9, firstFrameUrl: "/frame.png", firstFrameSignature: "伪签名" }])
    assert.throws(() => readStudio({ ...original, shots: [{ ...original.shots[0], ...fields }, ...original.shots.slice(1)] }), /无效/);
});

test("模型变短时修复拆镜保留总时长和手写补充要求，未变分镜保留真实结果", () => {
  const document = fixture(); document.shots[0].prompt = "保持窗外雨滴";
  Object.assign(document.shots[0], { imageCandidateId: 11, videoCandidateId: 12, imageUrl: "/old.png", videoUrl: "/old.mp4",
    firstFrameAssetId: 99, firstFrameUrl: "/fixed.png", firstFrameSignature: "a".repeat(64) });
  const unchanged = repairStoryboards(document, 60);
  assert.deepEqual(unchanged.shots, canonical(document.shots));
  const repaired = repairStoryboards(document, 6);
  assert.equal(total(repaired.shots), total(document.shots));
  assert.equal(validateDialogueCoverage(document.beats, repaired.shots).valid, true);
  assert.ok(repaired.shots.every(shot => shot.durationSeconds <= 6 && shot.prompt === "保持窗外雨滴"));
  assert.ok(repaired.shots.every(shot => !shot.imageCandidateId && !shot.videoCandidateId && !shot.firstFrameAssetId));
  assert.deepEqual(repaired.storyboardBackup.shots, canonical(document.shots));
  assert.deepEqual(document.shots[0].firstFrameAssetId, 99);
});

test("修复不猜测遗漏原文，不合并手动关联和排除冲突；非法模板与锁状态拒绝保存", () => {
  const document = fixture(), broken = structuredClone(document); broken.shots[0].timeline[0].dialogue = "改写";
  assert.throws(() => repairStoryboards(broken), /校准未通过/);
  const before = JSON.stringify(broken); assert.equal(JSON.stringify(broken), before);
  const conflicting = fixture(); conflicting.shots = splitCreationShot(conflicting.shots[0]);
  conflicting.shots[0].linkedAssetIds = [conflicting.assets[0].id]; conflicting.shots[1].excludedAssetIds = [conflicting.assets[0].id];
  const conflictBefore = JSON.stringify(conflicting);
  assert.throws(() => repairStoryboards(conflicting, 60), /关联与排除素材冲突/);
  assert.equal(JSON.stringify(conflicting), conflictBefore);
  for (const settings of [{ storyboardTemplate: "FAKE" }, { storyboardDensity: "FAKE" }, { directorRevision: 5 }])
    assert.throws(() => readStudio({ ...document, settings: { ...document.settings, ...settings } }), /无效/);
  assert.throws(() => readStudio({ ...document, assets: [{ ...document.assets[0], identityLocked: "true" }] }), /无效/);
});

async function mounted(context, extra = {}) {
  const document = fixture(), events = []; let view;
  view = await mountComponent(context, StoryboardStudio, { shots: document.shots, assets: document.assets, script,
    visualStyle: "电影写实", durationSeconds: 15, aspectRatio: "16:9", valid: true, validationErrors: [], busy: false, stale: false,
    aiEnabled: true, perShotGenerationEnabled: true, hasBackup: true, settings: {}, ...extra,
    "onUpdate:settings": value => { events.push(["settings", value]); view.props.value = { ...view.props.value, settings: value }; },
    "onUpdate:shots": shots => { view.props.value = { ...view.props.value, shots }; },
    "onGenerate-range": value => events.push(["range", value]), "onAi-refine": ids => events.push(["refine", ids]),
    onRepair: () => events.push(["repair"]), "onRestore-backup": () => events.push(["restore"]), "onStop-queue": () => events.push(["stop"]),
    "onResume-queue": () => events.push(["resume"]),
    "onAi-split": () => events.push(["split"]), "onAi-detail": () => events.push(["detail"]), "onAi-regenerate": () => events.push(["regenerate"]),
  });
  await click(button(view,"高级编辑"));
  return { view, events, document };
}

test("导演模板、范围首帧、单镜/所选AI优化与分阶段按钮发出精确操作，普通浏览无自动任务", async context => {
  const { view, events, document } = await mounted(context);
  assert.deepEqual(events, []);
  await click(button(view, "短剧专用30秒分镜"));
  assert.deepEqual(events.shift(), ["settings", { storyboardTemplate: "FIXED_30", storyboardDensity: "RELAXED", directorRevision: 4,
    inference: { template: "短剧专用30秒分镜", preferredDuration: 30, timingMode: "fixed", density: "relaxed", stateReviewMode: "fast", promptTemplateRevision: 4 } }]);
  await click(button(view, "生成所选镜头图片"));
  assert.deepEqual(events.shift(), ["range", { stage: "image", shotIds: document.shots.map(shot => shot.id), skipExisting: false }]);
  await click(button(view, "AI 优化本镜")); assert.deepEqual(events.shift(), ["refine", [document.shots[0].id]]);
  labelled(view, "批量选择分镜 1").props.onChange({ target: { checked: true } }); await settle();
  await click(button(view, "AI 优化所选")); assert.deepEqual(events.shift(), ["refine", [document.shots[0].id]]);
  await click(button(view, "AI 拆镜")); await click(button(view, "AI 细化分镜")); await click(button(view, "AI 重新编排"));
  assert.deepEqual(events, [["split"], ["detail"], ["regenerate"]]);
});

test("原本地时间重分配直接触发并由外层备份保护，恢复仍居中确认，队列期间阻止重发", async context => {
  const { view, events } = await mounted(context);
  await click(button(view, "重新分配动作与对白时间")); assert.deepEqual(events.shift(), ["repair"]);
  assert.equal(view.nodes().some(node => node.props.role === "dialog"), false);
  await click(button(view, "恢复分镜备份")); assert.deepEqual(events, []);
  await click(button(view, "恢复备份")); assert.deepEqual(events.shift(), ["restore"]);
  view.props.value = { ...view.props.value, queueBusy: true, queueStatus: "正在生成首帧", queueCurrentShotId: view.props.value.shots[0].id };
  await settle();
  assert.equal(button(view, "生成所选镜头图片").props.disabled, true);
  assert.equal(button(view, "恢复分镜备份").props.disabled, true);
  assert.match(textOf(view.host), /正在生成首帧/);
  await click(button(view, "停止后续队列")); assert.deepEqual(events.shift(), ["stop"]);
});

test("真实首帧随标题保留，画面实际语义改变清除受控首帧三元组", async context => {
  const document = fixture(); Object.assign(document.shots[0], { firstFrameAssetId: 99, firstFrameUrl: "/frame.png", firstFrameSignature: "a".repeat(64) });
  const { view } = await mounted(context, { shots: document.shots });
  labelled(view, "镜头标题").props.onInput({ target: { value: "新标题" } }); await settle();
  assert.equal(view.props.value.shots[0].firstFrameAssetId, 99);
  labelled(view, "分镜画面描述").props.onInput({ target: { value: "人物走到窗边" } }); await settle();
  assert.equal(view.props.value.shots[0].firstFrameAssetId, undefined);
  assert.equal(view.props.value.shots[0].firstFrameSignature, undefined);
});

test("失败重试保持原队列媒体类型，暂停或未知只继续原队列", async context => {
  const document = fixture(), id = document.shots[0].id;
  const { view, events } = await mounted(context, { queueStage: "video", queueFailedIds: [id] });
  await click(button(view, "重试失败视频 1"));
  assert.deepEqual(events.shift(), ["range", { stage: "video", shotIds: [id], skipExisting: false, retryFailed: true }]);
  view.props.value = { ...view.props.value, queuePending: true, queueFailedIds: [], queueStatus: "等待核实原请求" }; await settle();
  await click(button(view, "继续原队列")); assert.deepEqual(events.shift(), ["resume"]);
});
