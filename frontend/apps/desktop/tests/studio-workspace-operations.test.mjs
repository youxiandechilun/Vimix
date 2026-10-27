import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { componentServer, mountComponent, click, textOf, settle } from "./helpers/component-host.mjs";

const server = await componentServer(resolve(import.meta.dirname, ".."), { hoistStatic: false });
after(() => server.close());
const CastStudio = (await server.ssrLoadModule("/src/components/studio/CastStudio.vue")).default;
const StoryboardStudio = (await server.ssrLoadModule("/src/components/studio/StoryboardStudio.vue")).default;
const { parseScreenplay, buildStoryboards, validateDialogueCoverage } = await server.ssrLoadModule("/src/creation/algorithms.ts");
const { splitCreationShot } = await server.ssrLoadModule("/src/creation/shot-editing.ts");
const { compileAssetDesignPrompt } = await server.ssrLoadModule("/src/creation/asset-design.ts");
const { assetApi } = await server.ssrLoadModule("/src/api/modules.ts");
const { emptyStudio, readStudio } = await server.ssrLoadModule("/src/creation/studio-document.ts");
const button = (view, label) => view.nodes().find(node => node.tag === "button" && textOf(node).trim() === label);
const labelled = (view, label) => view.nodes().find(node => node.props["aria-label"] === label);
const classed = (node, name) => String(node.props.class ?? "").split(" ").includes(name);
const change = async node => { node.props.onChange({ target: node }); await settle(); };
const assets = () => [
  { id: "main", kind: "character", name: "林夏", description: "  短发青年  \n  灰色外套  ", voiceDescription: "低沉声线" },
  { id: "owned", kind: "character", name: "乔安", description: "长发", assetId: 9, imageUrl: "/owned.png" },
  { id: "third", kind: "character", name: "阿宁", description: "围巾" },
  { id: "cafe", kind: "scene", name: "咖啡店", description: "临街咖啡店" },
];
async function cast(context, extra = {}) {
  const updates = [], batches = [], generated = [];
  let view;
  view = await mountComponent(context, CastStudio, {
    modelValue: assets(), visualStyle: "日系动画", ...extra,
    "onUpdate:modelValue": value => { updates.push(value); view.props.value = { ...view.props.value, modelValue: value }; },
    "onGenerate-many": value => batches.push(value), onGenerate: value => generated.push(value),
  });
  return { view, updates, batches, generated };
}

test("角色列表按名称或描述搜索，全选只选当前可见项，批量只发真实设定事件", async context => {
  const { view, batches, updates } = await cast(context);
  labelled(view, "搜索设定").props["onUpdate:modelValue"]("短发"); await settle();
  await change(labelled(view, "全选当前列表"));
  await click(view.nodes().find(node => node.tag === "button" && textOf(node).startsWith("批量生成")));
  assert.deepEqual(batches[0].map(asset => asset.id), ["main"]);
  assert.equal(batches[0][0].assetId, undefined);
  assert.equal(batches[0][0].imageUrl, undefined);
  assert.deepEqual(updates, []);
  labelled(view, "搜索设定").props["onUpdate:modelValue"](""); await settle();
  assert.equal(labelled(view, "全选当前列表").props.checked, false);
  view.props.value = { ...view.props.value, generatingIds: ["third"] }; await settle();
  await click(button(view, "全部未生成"));
  assert.deepEqual(batches[1].map(asset => asset.id), ["main"]);
  assert.equal(batches.some(batch => batch.some(asset => asset.id === "owned" || asset.id === "cafe")), false);
});

test("识别入口由能力开关启用，校对与描述整理为本地操作，提示词使用共享编译器", async context => {
  let identified = 0;
  const { view, updates } = await cast(context, { onIdentify: () => identified++ });
  assert.equal(button(view, "识别角色与场景"), undefined);
  view.props.value = { ...view.props.value, identificationEnabled: true }; await settle();
  await click(button(view, "识别角色与场景")); assert.equal(identified, 1);
  view.props.value = { ...view.props.value, identifying: true }; await settle();
  assert.equal(await click(button(view, "正在识别…")), false);
  await click(button(view, "校对素材完整性"));
  assert.match(textOf(view.body), /本地检查名称、描述、主身份与素材关联/);
  assert.match(textOf(view.body), /尚未关联可用于生成的参考素材/);
  const issue = view.nodes().find(node => classed(node, "check-row") && textOf(node).includes("林夏"));
  await click(issue); await settle();
  assert.equal(view.nodes().some(node => node.props.role === "dialog"), false);
  assert.deepEqual(updates, []);
  await click(button(view, "本地整理描述"));
  assert.equal(view.props.value.modelValue[0].description, "短发青年\n灰色外套");
  assert.equal(view.props.value.modelValue[0].voiceDescription, "低沉声线");
  assert.match(textOf(view.host), /未补写人物事实或调用模型/);
  await click(button(view, "查看实际生成提示词"));
  const prompt = labelled(view, "设定完整提示词");
  assert.equal(prompt.value, compileAssetDesignPrompt(view.props.value.modelValue[0], view.props.value.modelValue, "日系动画"));
  assert.match(prompt.value, /清晰面部特写/);assert.match(prompt.value,/正面、侧面、背面三个完整全身视图/);assert.match(prompt.value,/日系动画/);
  assert.doesNotMatch(prompt.value, /低沉声线/);
});

test("新增同角色造型只关联主身份，不复制真实图片或素材编号", async context => {
  const modelValue = [{ id: "root", kind: "character", name: "林夏", description: "黑发", voiceDescription: "温和", assetId: 32, imageUrl: "/root.png" }];
  const { view, generated } = await cast(context, { modelValue });
  await click(button(view, "添加同角色造型"));
  const created = view.props.value.modelValue[1];
  assert.equal(created.identityId, "root"); assert.equal(created.voiceDescription, "温和");
  assert.equal(created.assetId, undefined); assert.equal(created.imageUrl, undefined);
  assert.equal(labelled(view, "设定名称").value, created.name);
  await click(button(view, "创作设定图")); assert.equal(generated[0].id, created.id);
  assert.equal(modelValue.length, 1);
});

test("参考图不冒充成品，成品标签只展示父级提供的真实生成结果", async context => {
  const { view, updates } = await cast(context, { modelValue: [assets()[1]] });
  await click(button(view, "成品图 0"));
  assert.match(textOf(view.host), /暂无成品图/);
  assert.equal(view.nodes().find(node => classed(node, "reference-frame")).children.some(node => node.tag === "img"), false);
  assert.equal(button(view, "放大查看").props.disabled, true);
  view.props.value = { ...view.props.value, generatedImages: { owned: "/real-result.webp" } }; await settle();
  assert.equal(view.nodes().find(node => classed(node, "reference-frame")).children.find(node => node.tag === "img").props.src, "/real-result.webp");
  assert.match(textOf(view.host), /本设定生成结果/);
  await click(button(view, "参考图"));
  assert.equal(view.nodes().find(node => classed(node, "reference-frame")).children.find(node => node.tag === "img").props.src, "/owned.png");
  assert.deepEqual(updates, []);
});

test("固定设定图只在真实成品页显示并发出当前设定，忙态防连点，不在子组件覆盖主参考", async context => {
  const adopted = [], { view, updates } = await cast(context, { modelValue: [assets()[1]], generatedImages: { owned: "/real-result.webp" }, "onAdopt-result": value => adopted.push(value) });
  assert.equal(button(view, "确认并固定设定图"), undefined);
  await click(button(view, "成品图 1")); await click(button(view, "确认并固定设定图"));
  assert.equal(adopted[0].id, "owned"); assert.equal(adopted[0].assetId, 9); assert.deepEqual(updates, []);
  view.props.value = { ...view.props.value, adoptingIds: ["owned"] }; await settle();
  assert.equal(await click(button(view, "正在固定设定图…")), false); assert.equal(adopted.length, 1);
  view.props.value = { ...view.props.value, generatedImages: {} }; await settle(); assert.equal(button(view, "确认并固定设定图"), undefined);
});

function mockLibrary(context, overrides = {}) {
  const original = { list: assetApi.list, get: assetApi.get, upload: assetApi.upload };
  const images = Array.from({ length: 6 }, (_, index) => ({ id: index + 21, assetType: "IMAGE", name: "辅图" + (index + 1), url: `/aux-${index + 21}.png` }));
  assetApi.list = async () => ({ list: images, total: 6 });
  assetApi.get = overrides.get || (async id => ({ asset: images.find(image => image.id === id) }));
  assetApi.upload = overrides.upload || (async () => ({ asset: images[0] }));
  context.after(() => Object.assign(assetApi, original)); return images;
}

test("辅助参考素材库最多5选，确认后按选中顺序保存真实ID与URL，主设定图保持独立", async context => {
  mockLibrary(context); const { view } = await cast(context, { modelValue: [assets()[1]] });
  await click(button(view, "选择辅助参考图")); await settle();
  for (const name of ["辅图3", "辅图1", "辅图5", "辅图2", "辅图4"]) await click(button(view, name));
  assert.equal(button(view, "辅图6").props.disabled, true);
  assert.equal(view.props.value.modelValue[0].referenceAssetIds, undefined);
  await click(button(view, "使用 5 张辅助参考图")); await settle();
  const selected = view.props.value.modelValue[0];
  assert.deepEqual([...selected.referenceAssetIds], [23, 21, 25, 22, 24]);
  assert.deepEqual([...selected.referenceImages], ["/aux-23.png", "/aux-21.png", "/aux-25.png", "/aux-22.png", "/aux-24.png"]);
  assert.equal(selected.assetId, 9); assert.equal(selected.imageUrl, "/owned.png");
  assert.match(textOf(view.host), /辅助参考图 5 \/ 5/);
  await click(labelled(view, "移除辅助参考图 2"));
  assert.deepEqual([...view.props.value.modelValue[0].referenceAssetIds], [23, 25, 22, 24]);
  assert.deepEqual([...view.props.value.modelValue[0].referenceImages], ["/aux-23.png", "/aux-25.png", "/aux-22.png", "/aux-24.png"]);
});

test("辅助图选择后取消不写草稿，切换人物后迟到素材详情不会污染新人物", async context => {
  let finish, started; const begun = new Promise(resolve => { started = resolve; });
  mockLibrary(context, { get: async () => { started(); return new Promise(resolve => { finish = resolve; }); } });
  const { view, updates } = await cast(context);
  await click(button(view, "选择辅助参考图")); await click(button(view, "辅图1")); await click(button(view, "取消"));
  assert.deepEqual(updates, []);
  await click(button(view, "选择辅助参考图")); await click(button(view, "辅图1"));
  await click(button(view, "使用 1 张辅助参考图")); await begun;
  const selector = labelled(view, "当前素材设定"); selector.props["onUpdate:modelValue"]("owned"); await settle();
  finish({ asset: { id: 21, assetType: "IMAGE", url: "/aux-21.png" } }); await settle(); await settle();
  assert.deepEqual(updates, []); assert.equal(view.props.value.modelValue[1].assetId, 9);
  assert.equal(view.props.value.modelValue[1].referenceAssetIds, undefined);
});

test("直接上传辅助图使用真实上传结果，超5张在接口调用前阻止，失败不伪造封面", async context => {
  const uploads = []; mockLibrary(context, { upload: async (kind, file) => { uploads.push([kind, file.name]); return { asset: { id: 45, assetType: "IMAGE", url: "/uploaded.png" } }; } });
  const { view } = await cast(context, { modelValue: [assets()[1]] });
  const input = labelled(view, "上传辅助参考图"), file = { name: "服装.png", type: "image/png" };
  await input.props.onChange({ target: { files: [file], value: "selected" } }); await settle();
  assert.deepEqual(uploads, [["IMAGE", "服装.png"]]);
  assert.deepEqual([...view.props.value.modelValue[0].referenceAssetIds], [45]);
  assert.deepEqual([...view.props.value.modelValue[0].referenceImages], ["/uploaded.png"]);
  assert.equal(view.props.value.modelValue[0].assetId, 9);
  await input.props.onChange({ target: { files: Array(5).fill(file), value: "selected" } }); await settle();
  assert.equal(uploads.length, 1); assert.match(textOf(view.host), /最多5张辅助参考图/);
  assetApi.upload = async () => { throw Error("图片上传失败"); };
  await input.props.onChange({ target: { files: [file], value: "selected" } }); await settle();
  assert.match(textOf(view.host), /图片上传失败/); assert.deepEqual([...view.props.value.modelValue[0].referenceAssetIds], [45]);
  assert.deepEqual([...view.props.value.modelValue[0].referenceImages], ["/uploaded.png"]);
});

test("辅助图导入强校验ID上限、唯一、正整数与URL配对，旧纯URL草稿不冒充真实引用", () => {
  const asset = { ...assets()[0], referenceAssetIds: [21, 23], referenceImages: ["/21.png", "/23.png"] };
  assert.deepEqual(readStudio({ ...emptyStudio(), assets: [asset] }).assets[0].referenceAssetIds, [21, 23]);
  for (const patch of [{ referenceAssetIds: [0] }, { referenceAssetIds: [-1] }, { referenceAssetIds: [2.5] }, { referenceAssetIds: [21, 21] },
    { referenceAssetIds: [1, 2, 3, 4, 5, 6], referenceImages: Array(6).fill("/x.png") }, { referenceImages: ["/21.png"] }, { referenceImages: ["", "/23.png"] }])
    assert.throws(() => readStudio({ ...emptyStudio(), assets: [{ ...asset, ...patch }] }), /无效的素材/);
  const legacy = readStudio({ ...emptyStudio(), assets: [{ ...assets()[0], referenceImages: ["/legacy.png"] }] });
  assert.equal(legacy.assets[0].referenceAssetIds, undefined); assert.equal(legacy.assets[0].assetId, undefined);
});

const source = "场景：书房\n林夏：我们今天出发，沿着街道走，一定会找到答案。\n场景：街道\n林夏把信封放进外套口袋。";
function shotFixture() { const parsed = parseScreenplay(source); return { parsed, shots: buildStoryboards(parsed.beats, { targetDurationSeconds: 15 }) }; }
async function storyboard(context, extra = {}) {
  const { parsed, shots } = shotFixture(); const calls = { build: 0, ai: 0, publish: 0, back: 0, assets: 0, generate: [] };
  let view;
  view = await mountComponent(context, StoryboardStudio, {
    shots, assets: parsed.assets, visualStyle: "电影写实", durationSeconds: 15, aspectRatio: "16:9", valid: true, validationErrors: [], busy: false, stale: false, script: source, ...extra,
    "onUpdate:shots": value => { const validation = validateDialogueCoverage(parsed.beats, value); view.props.value = { ...view.props.value, shots: value, valid: validation.valid, validationErrors: validation.errors }; },
    "onUpdate:durationSeconds": value => { view.props.value = { ...view.props.value, durationSeconds: value }; },
    "onUpdate:aspectRatio": value => { view.props.value = { ...view.props.value, aspectRatio: value }; },
    "onUpdate:settings": value => { view.props.value = { ...view.props.value, settings: value }; },
    onBuild: () => calls.build++, "onAi-build": () => calls.ai++, onPublish: () => calls.publish++, onBack: () => calls.back++,
    "onRequest-assets": () => calls.assets++, "onGenerate-shot": (shot, stage) => calls.generate.push([shot.id, stage]),
  });
  return { view, calls, parsed };
}

test("分镜从真实原文区间拆分新增，保留对白、总时长与可保存结构，不沿用旧生成预览", async context => {
  const { view, parsed, calls } = await storyboard(context);
  const original = view.props.value.shots, duration = original.reduce((total, shot) => total + shot.durationSeconds, 0);
  original[0].imageUrl = "/old-first.png"; original[0].videoUrl = "/old-first.mp4";
  await click(button(view, "新增分镜"));
  const shots = view.props.value.shots;
  assert.equal(shots.length, original.length + 1);
  assert.equal(shots.reduce((total, shot) => total + shot.durationSeconds, 0), duration);
  assert.equal(validateDialogueCoverage(parsed.beats, shots).valid, true);
  assert.equal(shots.flatMap(shot => shot.timeline).filter(beat => beat.dialogue).map(beat => beat.dialogue).join(""), parsed.beats.filter(beat => beat.kind === "dialogue").map(beat => beat.text).join(""));
  assert.equal(shots[0].imageUrl, undefined); assert.equal(shots[1].videoUrl, undefined);
  assert.equal(readStudio({ ...emptyStudio(), script: source, analysedScript: source, storyboardSourceScript: source, beats: parsed.beats, assets: parsed.assets, shots }).shots.length, shots.length);
  assert.equal(calls.publish, 0); assert.deepEqual(calls.generate, []);
});

test("分镜动作拆分标记延续，短对白不能以空白原文片段伪造新镜头", () => {
  const parsed = parseScreenplay("场景：书房\n林夏拉开窗帘，让阳光照进房间。");
  const original = buildStoryboards(parsed.beats, { targetDurationSeconds: 5 });
  const pair = splitCreationShot(original[0]);
  assert.equal(pair[1].timeline[0].actionContinuation, true);
  assert.equal(pair[1].timeline[0].sourceStart, pair[1].timeline[0].sourceEnd);
  assert.equal(validateDialogueCoverage(parsed.beats, pair).valid, true);
  const single = buildStoryboards(parseScreenplay("林夏：好。").beats, { targetDurationSeconds: 5 });
  assert.throws(() => splitCreationShot(single[0]), /无法.*拆分/);
});

test("镜头卡上下重排与居中删除保留原文，缺失或错序后禁用发布", async context => {
  const { view } = await storyboard(context);
  assert.equal(labelled(view, "上移分镜 1").props.disabled, true);
  await click(labelled(view, "下移分镜 1"));
  assert.equal(view.props.value.shots[0].sceneName, "街道");
  assert.deepEqual(view.props.value.shots.map(shot => shot.order), [1, 2]);
  assert.equal(button(view, "生成视频").props.disabled, true);
  await click(labelled(view, "删除分镜 1"));
  assert.ok(labelled(view, "删除分镜"));
  assert.match(textOf(view.body), /剧本原文.*保留/);
  await click(button(view, "取消")); await settle();
  assert.equal(view.props.value.shots.length, 2);
  await click(labelled(view, "删除分镜 1"));
  await click(button(view, "删除分镜")); await settle();
  assert.equal(view.props.value.shots.length, 1);
  assert.equal(button(view, "生成视频").props.disabled, true);
  assert.equal(view.props.value.script, source);
});

test("分镜图视频分开预览，模板、原文、参考入口与单镜生成均为真实事件", async context => {
  const resizeObserver = Object.getOwnPropertyDescriptor(globalThis, "ResizeObserver");
  Object.defineProperty(globalThis, "ResizeObserver", { configurable: true, value: class { observe() {} disconnect() {} } });
  context.after(() => { if (resizeObserver) Object.defineProperty(globalThis, "ResizeObserver", resizeObserver); else delete globalThis.ResizeObserver; });
  const { view, calls } = await storyboard(context, { perShotGenerationEnabled: true, aiEnabled: true });
  Object.assign(Object.getPrototypeOf(view.host), { pause() {}, load() {}, removeAttribute(name) { delete this.props[name]; } });
  const first = view.props.value.shots[0];
  view.props.value = { ...view.props.value, shots: [{ ...first, imageUrl: "/real-shot.webp", videoUrl: "/real-shot.mp4" }, ...view.props.value.shots.slice(1)] }; await settle();
  assert.equal(view.nodes().find(node => classed(node, "shot-preview")).children.find(node => node.tag === "img").props.src, "/real-shot.webp");
  await click(labelled(view, "显示分镜视频"));
  assert.match(textOf(view.host), /本镜生成视频/);
  assert.ok(view.nodes().some(node => node.tag === "video" && node.props.src === "/real-shot.mp4"));
  await click(button(view, "生成本镜视频"));
  assert.deepEqual(calls.generate, [[first.id, "video"]]);
  await click(labelled(view, "显示分镜图")); await click(button(view, "生成本镜图片"));
  assert.deepEqual(calls.generate.at(-1), [first.id, "image"]);
  await click(button(view, "补充参考素材")); assert.equal(calls.assets, 1);
  await click(button(view, "AI 编排分镜")); assert.equal(calls.ai, 1);
  await click(button(view, "本集剧本")); assert.equal(labelled(view, "分镜原始剧本").value, source);
  await click(button(view, "编辑剧本")); assert.equal(calls.back, 1);
  const template = button(view,"短剧专用30秒分镜"),beforeDurations=view.props.value.shots.map(shot=>shot.durationSeconds);
  assert.ok(template);await click(template);assert.equal(view.props.value.settings.inference.template,"短剧专用30秒分镜");
  assert.equal(view.props.value.settings.inference.preferredDuration,30);assert.equal(view.props.value.settings.inference.promptTemplateRevision,4);
  assert.deepEqual(view.props.value.shots.map(shot=>shot.durationSeconds),beforeDurations);assert.equal(view.props.value.durationSeconds,30);assert.equal(calls.build,0);
  const dialogue = first.dialogue;
  labelled(view, "镜头标题").props.onInput({ target: { value: "手工镜头标题" } }); await settle();
  assert.equal(view.props.value.shots[0].title, "手工镜头标题"); assert.equal(view.props.value.shots[0].dialogue, dialogue);
});
