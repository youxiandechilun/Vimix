import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { componentServer } from "./helpers/component-host.mjs";

const server = await componentServer(resolve(import.meta.dirname, ".."));
after(() => server.close());
const { emptyStudio, readStudio } = await server.ssrLoadModule("/src/creation/studio-document.ts");
const { reconcileScriptAssets, reconcileRecognizedAssets } = await server.ssrLoadModule("/src/creation/script-assets.ts");
const item = (id, kind, name, extra = {}) => ({ id, kind, name, description: name + "原设定", ...extra });
const oldAssets = () => [
  item("lin", "character", "林夏"), item("chen", "character", "陈默"),
  item("cafe", "scene", "咖啡店"), item("station", "scene", "车站"), item("letter", "prop", "信封"),
];
const script = "【场景：实验室】\n人物：苏宁、顾川\n道具：样本盒\n苏宁：样本找到了。\n顾川拿起样本盒。";

test("下一步移除旧剧本全部多余角色场景物品，仅建立当前剧本设定", () => {
  const document = { ...emptyStudio(), script, assets: oldAssets() }, before = structuredClone(document);
  const result = reconcileScriptAssets(document);
  assert.deepEqual(result.assets.map(a => a.name).sort(), ["实验室", "苏宁", "顾川", "样本盒"].sort());
  assert.deepEqual(result.removed.sort(), ["lin", "chen", "cafe", "station", "letter"].sort());
  assert.deepEqual(document, before);
  const saved = readStudio({ ...document, ...result, analysedScript: script });
  const again = reconcileScriptAssets(saved);
  assert.deepEqual(again.assets, result.assets);
  assert.deepEqual(again.removed, []);
});

test("当前剧本仍使用的同名设定完整保留上传封面参考图声线和固定身份", () => {
  const kept = item("my-lin", "character", "林夏", {
    assetId: 321, imageUrl: "/uploads/lin.png", imageSource: "UPLOAD",
    mainReferenceAssetId: 322, mainReferenceImageUrl: "/uploads/main.png",
    referenceAssetIds: [323], referenceImages: ["/uploads/extra.png"],
    identityLocked: true, voiceDescription: "用户确定的声线",
  });
  const document = { ...emptyStudio(), script: "【场景：办公室】\n林夏：你好。", assets: [...oldAssets().filter(a => a.id !== "lin"), kept] };
  const result = reconcileScriptAssets(document);
  assert.deepEqual(result.assets.find(a => a.id === kept.id), kept);
  assert.deepEqual(result.assets.map(a => a.name).sort(), ["林夏", "办公室"].sort());
  assert.deepEqual(result.removed.sort(), ["chen", "cafe", "station", "letter"].sort());
});

test("动作中的现有人物场景道具保留，不要求每个人必须有对白", () => {
  const assets = [item("a", "character", "顾川"), item("s", "scene", "实验室"), item("p", "prop", "样本盒"), ...oldAssets()];
  const result = reconcileScriptAssets({ ...emptyStudio(), script: "顾川走进实验室，将样本盒交给苏宁。", assets });
  assert.deepEqual(result.assets.map(a => a.name), ["顾川", "实验室", "样本盒"]);
});

test("AI识别保留新命名和当前内容，清除冻结请求继承的旧默认设定", () => {
  const inherited = oldAssets(), alias = item("ai-lab", "scene", "冷光研究区"), actor = item("ai-su", "character", "苏宁");
  const document = { ...emptyStudio(), script, assets: inherited };
  const result = reconcileRecognizedAssets(document, [...inherited, alias, actor], inherited);
  assert.ok(result.assets.some(a => a.id === alias.id));
  assert.deepEqual(result.removed.sort(), inherited.map(a => a.id).sort());
  assert.equal(result.assets.some(a => a.name === "林夏"), false);
  const saved = readStudio({ ...document, ...result, analysedScript: script });
  assert.ok(reconcileScriptAssets(saved).assets.some(a => a.id === alias.id), "同剧本再次下一步不能丢失AI的语义命名");
  const changed = reconcileScriptAssets({ ...saved, script: "【场景：湖边】\n沈越：出发吧。" });
  assert.equal(changed.assets.some(a => a.id === alias.id), false, "换剧本后旧归属记录不可保留多余设定");
});

test("保留当前造型所依赖的主身份，未使用的其他造型移出", () => {
  const parent = item("identity", "character", "主身份");
  const current = item("rain", "character", "苏宁雨衣", { identityId: parent.id });
  const obsolete = item("old-look", "character", "舞会礼服", { identityId: parent.id });
  const result = reconcileScriptAssets({ ...emptyStudio(), script: "苏宁雨衣走进仓库。", assets: [parent, current, obsolete] });
  assert.deepEqual(new Set(result.assets.map(a => a.id)), new Set([parent.id, current.id]));
  assert.deepEqual(result.removed, [obsolete.id]);
});

test("全角空格与大小写匹配同名设定，不生成重复人物", () => {
  const asset = item("a", "character", "Ａ ｌ ｅ ｘ", { assetId: 88 });
  const result = reconcileScriptAssets({ ...emptyStudio(), script: "Alex：你好。", assets: [asset] });
  assert.deepEqual(result.assets, [asset]);
});

test("设定归属随草稿保存并拒绝损坏记录", () => {
  const document = { ...emptyStudio(), script, assets: [] };
  const synced = reconcileScriptAssets(document);
  const saved = readStudio({ ...document, ...synced });
  assert.equal(saved.assetScope.script, script);
  assert.deepEqual(saved.assetScope.ids, saved.assets.map(a => a.id));
  for (const assetScope of [null, { script, ids: [1] }, { script, ids: ["a", "a"] }, { script: 1, ids: [] }])
    assert.throws(() => readStudio({ ...saved, assetScope }), /归属/);
});
