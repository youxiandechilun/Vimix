import assert from "node:assert/strict";
import { createHash } from "node:crypto";
import { readFile, readdir } from "node:fs/promises";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { componentServer, mountComponent, click, textOf, settle } from "./helpers/component-host.mjs";

const root = resolve(import.meta.dirname, "..");
const server = await componentServer(root, { hoistStatic: false });
after(() => server.close());
const StylePresetPicker = (await server.ssrLoadModule("/src/components/studio/StylePresetPicker.vue")).default;
const ScriptStudio = (await server.ssrLoadModule("/src/components/studio/ScriptStudio.vue")).default;
const CastStudio = (await server.ssrLoadModule("/src/components/studio/CastStudio.vue")).default;
const { SCRIPT_STYLE_PRESETS, LEGACY_SCRIPT_STYLE_PRESETS, IMAGE_STYLE_PRESETS, CATEGORY_COVERS, CHARACTER_SHEET_COVER, resolveScriptStylePrompt } = await server.ssrLoadModule("/src/creation/visual-presets.ts");
const { parseScreenplay, buildStoryboards, resolveShotAssets, compileShotPrompt, compileFirstFramePrompt } = await server.ssrLoadModule("/src/creation/algorithms.ts");
const { compileAssetDesignPrompt } = await server.ssrLoadModule("/src/creation/asset-design.ts");
const button = (host, label) => host.nodes().find(node => node.tag === "button" && textOf(node).trim() === label);
const radio = (host, label) => host.nodes().find(node => node.props.role === "radio" && node.props["aria-label"] === label);
const hasClass = (node, value) => String(node.props.class ?? "").split(" ").includes(value);

test("15张内置封面路径遵循应用BASE_URL，资源完整且为有效WebP容器", async () => {
  const expectedNames = ["natural", "cinema", "photo", "render3d", "watercolor", "minimal", "anime", "ink", "clay", "product", "documentary", "character", "character-sheet", "scene", "prop"]
    .map(key => `${key}.webp`).sort();
  const covers = new Set([...LEGACY_SCRIPT_STYLE_PRESETS].map(preset => preset.cover).concat(Object.values(CATEGORY_COVERS), CHARACTER_SHEET_COVER));
  const prefix = `${server.config.env.BASE_URL}studio/presets/`;
  for (const path of covers) {
    assert.ok(path.startsWith(prefix), `${path} 应跟随应用BASE_URL`);
    assert.ok(expectedNames.includes(path.slice(prefix.length)));
  }
  const directory = resolve(root, "public/studio/presets");
  assert.deepEqual((await readdir(directory)).filter(name => name.endsWith(".webp")).sort(), expectedNames);
  for (const name of expectedNames) {
    const bytes = await readFile(resolve(directory, name));
    assert.ok(bytes.length > 1000, `${name} 应为非空封面图片`);
    assert.equal(bytes.toString("ascii", 0, 4), "RIFF", `${name} RIFF头`);
    assert.equal(bytes.toString("ascii", 8, 12), "WEBP", `${name} WebP格式`);
    assert.equal(bytes.readUInt32LE(4) + 8, bytes.length, `${name} 容器长度应完整`);
    assert.ok(["VP8 ", "VP8L", "VP8X"].includes(bytes.toString("ascii", 12, 16)), `${name} 应包含WebP图像数据`);
  }
});

test("图片工坊保留8张原版风格图，声明与资源逐一对应", async () => {
  const expected = ["cinema.jpg", "fantasy.jpg", "illustration.jpg", "chinese.jpg", "cyber.jpg", "anime3d.webp", "portrait.jpg", "concept.jpg"].sort();
  const prefix = `${server.config.env.BASE_URL}studio/reference-styles/`;
  assert.equal(IMAGE_STYLE_PRESETS.length, 8);
  assert.deepEqual(IMAGE_STYLE_PRESETS.map(preset => { assert.ok(preset.cover.startsWith(prefix)); return preset.cover.slice(prefix.length); }).sort(), expected);
  const directory = resolve(root, "public/studio/reference-styles");
  assert.deepEqual((await readdir(directory)).filter(name => /\.(jpg|webp)$/.test(name)).sort(), expected);
  for (const filename of expected) {
    const bytes = await readFile(resolve(directory, filename)); assert.ok(bytes.length > 1000);
    if (filename.endsWith(".jpg")) assert.deepEqual([...bytes.subarray(0, 3)], [255, 216, 255], filename);
    else { assert.equal(bytes.toString("ascii", 0, 4), "RIFF"); assert.equal(bytes.toString("ascii", 8, 12), "WEBP"); }
  }
});

test("剧本16种风格各有独立封面，文件内容也不重复，不能以不同路径复用同图", async () => {
  assert.equal(SCRIPT_STYLE_PRESETS.length, 16);
  assert.equal(new Set(SCRIPT_STYLE_PRESETS.map(preset => preset.value)).size, 16);
  assert.equal(new Set(SCRIPT_STYLE_PRESETS.map(preset => preset.cover)).size, 16);
  const prefix = `${server.config.env.BASE_URL}studio/script-styles/`;
  const digests = new Set();
  for (const preset of SCRIPT_STYLE_PRESETS) {
    assert.ok(preset.cover.startsWith(prefix), `${preset.label} 使用剧本专用示例图`);
    const bytes = await readFile(resolve(root, "public/studio/script-styles", preset.cover.slice(prefix.length)));
    assert.ok(bytes.length > 1000, `${preset.label} 封面非空`);
    assert.equal(bytes.toString("ascii", 0, 4), "RIFF");
    assert.equal(bytes.toString("ascii", 8, 12), "WEBP");
    assert.equal(bytes.readUInt32LE(4) + 8, bytes.length);
    const digest = createHash("sha256").update(bytes).digest("hex");
    assert.equal(digests.has(digest), false, `${preset.label} 不得重复其它风格的封面内容`);
    digests.add(digest);
  }
});

test("风格卡片显示封面并真实更新提示词值，键盘选择与选中状态一致", async context => {
  const changes = [];
  let host;
  host = await mountComponent(context, StylePresetPicker, {
    modelValue: IMAGE_STYLE_PRESETS[0].value, presets: IMAGE_STYLE_PRESETS,
    "onUpdate:modelValue": value => { changes.push(value); host.props.value = { ...host.props.value, modelValue: value }; },
  });
  assert.equal(host.nodes().filter(node => node.props.role === "radio").length, 8);
  assert.equal(radio(host, "电影质感").props["aria-checked"], true);
  assert.equal(radio(host, "电影质感").children.find(node => node.tag === "img").props.src, `${server.config.env.BASE_URL}studio/reference-styles/cinema.jpg`);
  await click(radio(host, "电影质感"));
  assert.equal(changes.at(-1), IMAGE_STYLE_PRESETS[0].value);
  assert.equal(radio(host, "电影质感").props["aria-checked"], true);
  let prevented = false;
  await radio(host, "电影质感").props.onKeydown({ key: "ArrowRight", preventDefault() { prevented = true; } });
  await settle();
  assert.equal(prevented, true);
  assert.equal(changes.at(-1), IMAGE_STYLE_PRESETS[1].value);
  assert.equal(radio(host, "史诗奇幻").props["aria-checked"], true);
  assert.equal(document.activeElement.props["aria-label"], "史诗奇幻");
});

test("剧本风格封面选择只更新visualStyle，原剧本文本和素材保持原状态", async context => {
  const changes = [], scripts = [];
  let host;
  host = await mountComponent(context, ScriptStudio, {
    script: "林夏：原句不应因风格选择改变。", visualStyle: "电影写实", beatCount: 1, characterCount: 1, sceneCount: 0, warnings: [], stale: false,
    "onUpdate:visualStyle": value => { changes.push(value); host.props.value = { ...host.props.value, visualStyle: value }; },
    "onUpdate:script": value => scripts.push(value),
  });
  for (const preset of [...SCRIPT_STYLE_PRESETS, ...LEGACY_SCRIPT_STYLE_PRESETS]) assert.ok(radio(host, preset.label).children.some(node => node.tag === "img" && node.props.src === preset.cover));
  await click(radio(host, "黏土定格"));
  assert.deepEqual(changes, ["黏土定格"]);
  assert.equal(radio(host, "黏土定格").props["aria-checked"], true);
  assert.deepEqual(scripts, []);
  assert.equal(host.nodes().find(node => node.props["aria-label"] === "剧本文本").value, "林夏：原句不应因风格选择改变。");
});

test("剧本页只保留下一步，空剧本阻止进入，风格选择仍可用",async context=>{
  let next=0,local=0,ai=0;
  const host=await mountComponent(context,ScriptStudio,{script:"林夏：你好。",visualStyle:"儿童动画风格",beatCount:0,characterCount:0,sceneCount:0,warnings:[],stale:false,aiEnabled:true,
    onNext:()=>next++,onAnalyse:()=>local++,"onAi-analyse":()=>ai++});
  assert.equal(button(host,"一键生成全部设定"),undefined);assert.equal(button(host,"AI识别角色、场景与物品"),undefined);
  assert.equal(button(host,"本地标记识别"),undefined);
  await click(button(host,"下一步"));assert.equal(next,1);assert.equal(local,0);assert.equal(ai,0);
  host.props.value={...host.props.value,script:""};await settle();assert.equal(await click(button(host,"下一步")),false);
});

test("16种原工坊风格不改写旧草稿，切自定义只聚焦，用户输入才更新保存值", async context => {
  const changes = [];
  let host;
  host = await mountComponent(context, ScriptStudio, { script: "原剧本", visualStyle: "电影写实", beatCount: 0, characterCount: 0, sceneCount: 0, warnings: [], stale: false,
    "onUpdate:visualStyle": value => { changes.push(value); host.props.value = { ...host.props.value, visualStyle: value }; } });
  assert.equal(radio(host, "电影写实").props["aria-checked"], true); assert.deepEqual(changes, []);
  await click(radio(host, "自定义风格"));
  assert.deepEqual(changes, []); assert.equal(host.props.value.visualStyle, "电影写实");
  assert.equal(document.activeElement.props["aria-label"], "自定义剧本视觉风格");
  const custom = host.nodes().find(node => node.props["aria-label"] === "自定义剧本视觉风格");
  custom.props.onInput({ target: { value: "手绘水彩，保留原剧本现代服装" } }); await settle();
  assert.equal(changes.at(-1), "手绘水彩，保留原剧本现代服装");
  assert.equal(radio(host, "自定义风格").props["aria-checked"], true);
  await click(radio(host, "真人现代短剧")); assert.equal(changes.at(-1), "真人现代短剧");
  assert.equal(host.nodes().find(node => node.props["aria-label"] === "剧本文本").value, "原剧本");
});

test("新风格的材质镜头与避免项进入实际提示词，旧风格与自定义原样透传", () => {
  const parsed = parseScreenplay("场景：咖啡店\n林夏：你好。"), shot = buildStoryboards(parsed.beats)[0];
  const style = SCRIPT_STYLE_PRESETS.find(item => item.key === "period-realistic");
  const expanded = resolveScriptStylePrompt(style.value);
  for (const text of [style.look, style.camera, style.avoid]) assert.ok(expanded.includes(text));
  assert.match(expanded, /不擅自改变原作服饰时代/);
  for (const prompt of [compileShotPrompt(shot, parsed.assets, style.value), compileFirstFramePrompt(shot, parsed.assets, style.value), compileAssetDesignPrompt(parsed.assets[0], parsed.assets, style.value)]) {
    assert.ok(prompt.includes(style.look)); assert.ok(prompt.includes(style.camera)); assert.ok(prompt.includes(style.avoid));
  }
  for (const value of [...LEGACY_SCRIPT_STYLE_PRESETS.map(item => item.value), "  用户自己的水彩描述与时代要求  "]) assert.equal(resolveScriptStylePrompt(value), value);
});

test("人物场景道具示例封面只用于展示，不伪造用户素材或进入真实引用", async context => {
  const assets = [
    { id: "lin", kind: "character", name: "林夏", description: "短发青年" },
    { id: "cafe", kind: "scene", name: "咖啡店", description: "临街咖啡店" },
    { id: "cup", kind: "prop", name: "杯子", description: "白色瓷杯" },
  ];
  const original = structuredClone(assets), updates = [], generated = [];
  const host = await mountComponent(context, CastStudio, { modelValue: assets, visualStyle: "电影写实",
    "onUpdate:modelValue": value => updates.push(value), onGenerate: value => generated.push(value) });
  const frameImage = () => host.nodes().find(node => hasClass(node, "reference-frame")).children.find(node => node.tag === "img");
  assert.equal(frameImage().props.src, CHARACTER_SHEET_COVER);
  assert.match(textOf(host.host), /示例封面 · 未关联素材/);
  await click(button(host, "创作设定图"));
  assert.equal(generated[0].id, "lin");
  assert.equal(generated[0].assetId, undefined);
  assert.equal(generated[0].imageUrl, undefined);
  await click(button(host, "场景1"));
  assert.equal(frameImage().props.src, CATEGORY_COVERS.scene);
  await click(button(host, "物品1"));
  assert.equal(frameImage().props.src, CATEGORY_COVERS.prop);
  assert.deepEqual(updates, []);
  assert.deepEqual(assets, original);
  const parsed = parseScreenplay("场景：咖啡店\n林夏：你好。\n林夏拿起杯子。");
  const shots = buildStoryboards(parsed.beats);
  assert.deepEqual(resolveShotAssets(shots[0], assets), []);
});

test("人物三视图示例使用完整设计图，小头像保持人物封面，放大与切换不修改素材", async context => {
  const updates = [];
  const host = await mountComponent(context, CastStudio, { modelValue: [
    { id: "lin", kind: "character", name: "林夏", description: "短发青年" },
    { id: "cafe", kind: "scene", name: "咖啡店", description: "" },
  ], visualStyle: "电影写实", "onUpdate:modelValue": value => updates.push(value) });
  assert.ok(host.nodes().some(node => hasClass(node, "detail-grid") && hasClass(node, "character-layout")));
  assert.equal(host.nodes().find(node => hasClass(node, "asset-select")).children.find(node => node.tag === "img").props.src, CATEGORY_COVERS.character);
  assert.match(textOf(host.host), /头肩特写 \+ 正面 \/ 侧面 \/ 背面全身/);
  await click(button(host, "放大查看"));
  const dialog = host.nodes().find(node => node.props.role === "dialog");
  assert.equal(dialog.props["aria-label"], "林夏 · 人物三视图示例");
  assert.equal(host.nodes().find(node => hasClass(node, "expanded-reference")).props.src, CHARACTER_SHEET_COVER);
  assert.match(textOf(dialog), /同一角色：头肩特写 \+ 正面 \/ 侧面 \/ 背面全身/);
  assert.match(textOf(dialog), /示例封面 · 未关联素材/);
  host.key("Escape"); await settle(); await settle();
  assert.equal(host.nodes().some(node => node.props.role === "dialog"), false);
  await click(button(host, "放大查看"));
  await click(button(host, "场景1")); await settle();
  assert.equal(host.nodes().some(node => node.props.role === "dialog"), false);
  assert.equal(host.nodes().some(node => hasClass(node, "character-layout")), false);
  assert.deepEqual(updates, []);
});

test("已关联图片替代示例封面，用户真实素材信息不被封面配置覆盖", async context => {
  const host = await mountComponent(context, CastStudio, { modelValue: [
    { id: "lin", kind: "character", name: "林夏", description: "", assetId: 101, imageUrl: "/owned/lin.png" },
  ], visualStyle: "电影写实" });
  const frame = host.nodes().find(node => hasClass(node, "reference-frame"));
  assert.equal(frame.children.find(node => node.tag === "img").props.src, "/owned/lin.png");
  assert.match(textOf(frame), /主参考素材 · 用于后续生成/);
  assert.doesNotMatch(textOf(frame), /未关联素材/);
  assert.match(textOf(host.host), /已关联素材 #101/);
  assert.equal(host.nodes().some(node => hasClass(node, "sheet-guide")), false);
  await click(button(host, "放大查看"));
  const dialog = host.nodes().find(node => node.props.role === "dialog");
  assert.equal(dialog.props["aria-label"], "林夏 · 参考图");
  assert.equal(host.nodes().find(node => hasClass(node, "expanded-reference")).props.src, "/owned/lin.png");
  assert.doesNotMatch(textOf(dialog), /三视图|头肩特写|示例封面/);
  await click(host.nodes().find(node => node.props["aria-label"] === "关闭")); await settle();
  assert.equal(host.nodes().some(node => node.props.role === "dialog"), false);
});

test("导入剧本读取期间和等待替换确认时不能下一步，确认后使用新文本", async context => {
  let release, next = 0, host;
  const reading = new Promise(resolve => { release = resolve; });
  host = await mountComponent(context, ScriptStudio, { script: "旧剧本", visualStyle: "电影写实", beatCount: 0,
    characterCount: 0, sceneCount: 0, warnings: [], stale: false, onNext: () => next++,
    "onUpdate:script": value => { host.props.value = { ...host.props.value, script: value }; } });
  const input = host.nodes().find(node => node.tag === "input" && node.props.type === "file");
  const pending = input.props.onChange({ target: { files: [{ name: "新剧本.txt", size: 100, text: () => reading }], value: "新剧本.txt" } });
  await settle(); assert.equal(button(host, "正在读取剧本…").props.disabled, true);
  assert.equal(await click(button(host, "正在读取剧本…")), false); assert.equal(next, 0);
  release("新剧本中的苏宁"); await pending; await settle();
  assert.equal(button(host, "下一步").props.disabled, true);
  assert.equal(host.props.value.script, "旧剧本");
  await click(button(host, "替换剧本文本")); await settle();
  assert.equal(host.props.value.script, "新剧本中的苏宁");
  assert.equal(button(host, "下一步").props.disabled, false);
  await click(button(host, "下一步")); assert.equal(next, 1);
});

test("导入错误在剧本输入区直接显示并阻止误用旧文本，手动修正后可继续", async context => {
  const host = await mountComponent(context, ScriptStudio, { script: "旧剧本", visualStyle: "", beatCount: 0,
    characterCount: 0, sceneCount: 0, warnings: [], stale: false });
  const input = host.nodes().find(node => node.tag === "input" && node.props.type === "file");
  await input.props.onChange({ target: { files: [{ name: "剧本.pdf", size: 100 }], value: "剧本.pdf" } }); await settle();
  const alert = host.nodes().find(node => node.props.role === "alert");
  assert.match(textOf(alert), /TXT 或 Markdown/);
  assert.ok(hasClass(alert, "import-error"));
  assert.equal(button(host, "下一步").props.disabled, true);
  host.nodes().find(node => node.props["aria-label"] === "剧本文本").props.onInput({ target: { value: "手动修正剧本" } });
  await settle(); assert.equal(button(host, "下一步").props.disabled, false);
});
