import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { componentServer, mountComponent, click, textOf, settle } from "./helpers/component-host.mjs";

const server = await componentServer(resolve(import.meta.dirname, ".."), { hoistStatic: false });
after(() => server.close());
const StoryboardStudio = (await server.ssrLoadModule("/src/components/studio/StoryboardStudio.vue")).default;
const { parseScreenplay, buildStoryboards, resolveShotAssets, resolveShotAssetDefinitions, compileShotPrompt, validateDialogueCoverage } = await server.ssrLoadModule("/src/creation/algorithms.ts");
const { resizeCreationShot, splitCreationShot } = await server.ssrLoadModule("/src/creation/shot-editing.ts");
const { emptyStudio, readStudio, studioPlanDraft } = await server.ssrLoadModule("/src/creation/studio-document.ts");
const source = "场景：咖啡店\n林夏：你终于来了。\n林夏把红伞靠在门边。";
function fixture() {
  const parsed = parseScreenplay(source);
  const assets = parsed.assets.map((asset, index) => ({ ...asset, assetId: index + 10, description: `${asset.name}的原始设定` }));
  assets.push({ id: "umbrella", kind: "prop", name: "红伞", description: "红伞的原始设定", assetId: 30 });
  assets.push({ id: "garden", kind: "scene", name: "花园布景", description: "明亮的花园背景", assetId: 40 });
  return { ...emptyStudio(), script: source, analysedScript: source, storyboardSourceScript: source,
    beats: parsed.beats, assets, shots: buildStoryboards(parsed.beats, { targetDurationSeconds: 15 }) };
}
const labelled = (view, label) => view.nodes().find(node => node.props["aria-label"] === label);
const button = (view, label) => view.nodes().find(node => node.tag === "button" && textOf(node).trim() === label);
async function input(view, label, value, event = "onInput") {
  labelled(view, label).props[event]({ target: { value } }); await settle();
}
async function studio(context, document = fixture(), extra = {}) {
  let view; const generated = [];
  view = await mountComponent(context, StoryboardStudio, { shots: document.shots, assets: document.assets, visualStyle: "水墨动画",
    durationSeconds: 15, aspectRatio: "16:9", valid: true, validationErrors: [], busy: false, stale: false, perShotGenerationEnabled: true, ...extra,
    "onUpdate:shots": shots => { const validation = validateDialogueCoverage(document.beats, shots); view.props.value = { ...view.props.value, shots, valid: validation.valid, validationErrors: validation.errors }; },
    "onGenerate-shot": (shot, stage) => generated.push([shot, stage]),
  });
  await click(button(view,"高级编辑"));
  return { view, generated };
}

test("摄影字段和手动素材持久保存，实际首帧、视频提示词与发布快照采用相同绑定", () => {
  const document = fixture(), shot = document.shots[0], scene = document.assets.find(asset => asset.kind === "scene");
  Object.assign(shot, { shotSize: "近景", camera: "缓慢推近", cameraPosition: "低机位侧拍", linkedAssetIds: ["garden"],
    excludedAssetIds: [scene.id, "umbrella"], imageCandidateId: 101, videoCandidateId: 102 });
  const restored = readStudio(JSON.parse(JSON.stringify(document)));
  assert.deepEqual(restored.shots[0], JSON.parse(JSON.stringify(shot)));
  const resolved = resolveShotAssetDefinitions(shot, document.assets);
  assert.ok(resolved.some(asset => asset.id === "garden"));
  assert.ok(resolved.every(asset => ![scene.id, "umbrella"].includes(asset.id)));
  const plan = studioPlanDraft(restored, "归来");
  assert.deepEqual(plan.shots[0].assetIds, resolveShotAssets(shot, document.assets).map(binding => binding.assetId));
  assert.deepEqual([plan.shots[0].execution.shotSize, plan.shots[0].execution.camera, plan.shots[0].execution.cameraPosition], ["近景", "缓慢推近", "低机位侧拍"]);
  assert.match(plan.shots[0].prompt, /景别：近景[\s\S]*运镜：缓慢推近[\s\S]*机位：低机位侧拍/);
  assert.match(plan.shots[0].prompt, /明亮的花园背景/);
  assert.doesNotMatch(plan.shots[0].prompt, /咖啡店的原始设定|红伞的原始设定/);
  assert.match(plan.shots[0].execution.firstFramePrompt, /景别：近景[\s\S]*机位：低机位侧拍/);
  assert.doesNotMatch(plan.shots[0].execution.firstFramePrompt, /咖啡店的原始设定|红伞的原始设定/);
  assert.match(plan.shots[0].prompt, /你终于来了。/);
  assert.equal(document.script, source);
});

test("改镜长只缩放时间，不丢失原文字词与区间；无效或超限时长不截断旧项目", () => {
  const document = fixture(), shot = { ...document.shots[0], imageUrl: "/old.png", videoUrl: "/old.mp4", imageCandidateId: 11, videoCandidateId: 12 };
  const original = structuredClone(shot), resized = resizeCreationShot(shot, 5, 6);
  assert.equal(resized.durationSeconds, 5);
  assert.equal(resized.timeline.at(-1).endSeconds, 5);
  const sources = rows => rows.map(({ startSeconds, endSeconds, ...rest }) => rest);
  assert.deepEqual(sources(resized.timeline), sources(original.timeline));
  assert.equal(validateDialogueCoverage(document.beats, [resized]).valid, true);
  assert.deepEqual(shot, original);
  assert.deepEqual([resized.imageCandidateId, resized.videoCandidateId, resized.imageUrl, resized.videoUrl], [undefined, undefined, undefined, undefined]);
  const fractional = resizeCreationShot(resized, 5.3, 6);
  assert.equal(validateDialogueCoverage(document.beats, [fractional]).valid, true);
  assert.throws(() => resizeCreationShot(shot, 6.1, 6), /1–6/);
  assert.throws(() => resizeCreationShot(shot, 0, 6), /1–6/);
  assert.equal(readStudio(document).shots[0].durationSeconds, 15);
  assert.throws(() => studioPlanDraft(document, "旧项目", { maxShotDurationSeconds: 6 }), /超过当前模型 6 秒上限/);
  assert.equal(document.shots[0].durationSeconds, 15);
  document.shots = [resized];
  assert.equal(studioPlanDraft(document, "短镜头", { maxShotDurationSeconds: 6 }).shots[0].durationMs, 5000);
  const pair = splitCreationShot(shot);
  assert.ok(pair.every(item => item.imageCandidateId === undefined && item.videoCandidateId === undefined));
});

test("旧文档兼容，损坏的摄影字段、重复本地绑定或伪造候选编号在导入时拒绝", () => {
  const document = fixture(); assert.ok(readStudio(document));
  for (const update of [{ shotSize: 42 }, { cameraPosition: "a".repeat(201) }, { linkedAssetIds: ["garden", "garden"] },
    { excludedAssetIds: [""] }, { imageCandidateId: 0 }, { videoCandidateId: "2" }]) {
    const invalid = structuredClone(document); Object.assign(invalid.shots[0], update);
    assert.throws(() => readStudio(invalid), /无效/);
  }
  const invalid = structuredClone(document); invalid.shots[0].linkedAssetIds = ["removed-asset"];
  assert.throws(() => studioPlanDraft(invalid, "失效引用"), /手动关联的素材已不存在/);
  invalid.shots[0].excludedAssetIds = ["removed-asset"];
  assert.doesNotThrow(() => studioPlanDraft(invalid, "排除优先"));
});

test("摄影控件进入实际提示词，删除自动匹配素材后不会因画面编辑再次选回", async context => {
  const document = fixture(); document.shots[0].prompt = "保留窗外雨滴";
  const { view } = await studio(context, document);
  await input(view, "当前镜头景别", "特写"); await input(view, "当前镜头运镜", "环绕"); await input(view, "当前镜头机位", "俯拍");
  assert.match(compileShotPrompt(view.props.value.shots[0], document.assets), /景别：特写[\s\S]*运镜：环绕[\s\S]*机位：俯拍/);
  assert.equal(labelled(view, "关联物品 红伞").props.checked, true);
  labelled(view, "关联物品 红伞").props.onChange(); await settle();
  assert.deepEqual(view.props.value.shots[0].excludedAssetIds, ["umbrella"]);
  await input(view, "分镜画面描述", "林夏继续站在红伞旁。");
  assert.equal(labelled(view, "关联物品 红伞").props.checked, false);
  labelled(view, "关联场景 花园布景").props.onChange(); await settle();
  assert.ok(view.props.value.shots[0].linkedAssetIds.includes("garden"));
  labelled(view, "关联物品 红伞").props.onChange(); await settle();
  assert.equal(labelled(view, "关联物品 红伞").props.checked, true);
  assert.equal(view.props.value.shots[0].excludedAssetIds.includes("umbrella"), false);
  await input(view, "分镜场景", "咖啡店后门");
  assert.equal(view.props.value.shots[0].prompt, "保留窗外雨滴");
  assert.equal(validateDialogueCoverage(document.beats, view.props.value.shots).valid, true);
});

test("模型上限对旧长镜头明确提示并阻断，编辑当前时长后恢复生成", async context => {
  const { view, generated } = await studio(context, fixture(), { maxShotDurationSeconds: 6 });
  assert.equal(view.props.value.shots[0].durationSeconds, 15);
  assert.match(textOf(view.host), /镜头 1 超过当前模型 6 秒上限/);
  assert.equal(button(view, "生成视频").props.disabled, true);
  assert.equal(button(view, "生成本镜头图片").props.disabled, false);
  await click(labelled(view, "显示分镜视频"));
  assert.equal(button(view, "生成本镜头视频").props.disabled, true);
  await click(labelled(view, "显示分镜图"));
  await input(view, "当前镜头时长", "5", "onChange");
  assert.equal(view.props.value.shots[0].durationSeconds, 5);
  assert.equal(button(view, "生成视频").props.disabled, false);
  await click(button(view, "生成本镜头图片"));
  assert.equal(generated[0][0].durationSeconds, 5);
  assert.equal(generated[0][1], "image");
});

test("标题保留真实结果，生成输入变化使当前及连续承接的视频依赖失效，独立重建链保留", async context => {
  const document = fixture();
  document.shots = Array.from({ length: 5 }, (_, index) => ({ ...document.shots[0], id: `chain-${index}`, order: index + 1,
    transition: index === 0 || index === 3 ? "rebuild" : "continue", imageCandidateId: 10 + index, videoCandidateId: 20 + index,
    imageUrl: `/shot-${index}.png`, videoUrl: `/shot-${index}.mp4` }));
  const { view } = await studio(context, document);
  await input(view, "镜头标题", "只改片段名称");
  assert.equal(view.props.value.shots[0].imageCandidateId, 10); assert.equal(view.props.value.shots[0].videoCandidateId, 20);
  await input(view, "当前镜头运镜", "横移");
  const rows = view.props.value.shots;
  assert.deepEqual(rows.slice(0, 3).map(shot => shot.videoCandidateId), [undefined, undefined, undefined]);
  assert.equal(rows[0].imageCandidateId, undefined);
  assert.deepEqual(rows.slice(1).map(shot => shot.imageCandidateId), [11, 12, 13, 14]);
  assert.deepEqual(rows.slice(3).map(shot => shot.videoCandidateId), [23, 24]);
});

const candidate = (candidateId, kind, previewUrl) => ({ candidateId, kind, previewUrl, status: "AVAILABLE", title: "真实结果", taskStatus: "SUCCEEDED",
  planVersionId: 1, shotId: 2, shotNo: 1, thumbnailUrl: null, textContent: null, generatedAt: "", expiresAt: "",
  selectedForCompose: false, selectedForVideo: false, canRestore: false, restoreUnavailableReason: null, isDev: false });
test("按本地镜头展示真实候选和计数，过期、错误编号与其他镜头候选不冒充成品", async context => {
  const observer = Object.getOwnPropertyDescriptor(globalThis, "ResizeObserver");
  Object.defineProperty(globalThis, "ResizeObserver", { configurable: true, value: class { observe() {} disconnect() {} } });
  context.after(() => { if (observer) Object.defineProperty(globalThis, "ResizeObserver", observer); else delete globalThis.ResizeObserver; });
  const document = fixture(), shot = document.shots[0]; shot.imageCandidateId = 41; shot.videoCandidateId = 42;
  const image = candidate(41, "IMAGE", "/actual.png"), video = candidate(42, "VIDEO", "/actual.mp4");
  const { view } = await studio(context, document, { generatedImages: { [shot.id]: image }, generatedVideos: { [shot.id]: video } });
  Object.assign(Object.getPrototypeOf(view.host), { pause() {}, load() {}, removeAttribute(name) { delete this.props[name]; } });
  assert.ok(view.nodes().some(node => node.tag === "img" && node.props.src === "/actual.png"));
  assert.match(textOf(view.host), /图片 1 · 视频 1/);
  await click(labelled(view, "显示分镜视频"));
  assert.ok(view.nodes().some(node => node.tag === "video" && node.props.src === "/actual.mp4"));
  view.props.value = { ...view.props.value, generatedVideos: { other: video }, generatedImages: { [shot.id]: { ...image, status: "EXPIRED" } } }; await settle();
  assert.match(textOf(view.host), /图片 0 · 视频 0/);
  assert.ok(!view.nodes().some(node => node.tag === "video"));
  view.props.value = { ...view.props.value, generatedImages: { [shot.id]: { ...image, candidateId: 43 } } }; await settle();
  await click(labelled(view, "显示分镜图"));
  assert.ok(!view.nodes().some(node => node.tag === "img"));
});
