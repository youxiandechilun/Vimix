import assert from "node:assert/strict";
import type { ServerResponse } from "node:http";
import { test } from "node:test";
import { handleDevSimulator } from "../dev-simulator.js";

async function simulate(input: object): Promise<Record<string, unknown>> {
  let stream = "";
  const response = { writeHead() {}, write(value: string) { stream += value; }, end() {} } as unknown as ServerResponse;
  await handleDevSimulator(response, { model: "dev-fixture", messages: [
    { role: "system", content: "单元用途：STUDIO\n只返回JSON" }, { role: "user", content: JSON.stringify(input) }], tools: [] });
  const content = stream.split("\n").filter(line => line.startsWith("data: {")).map(line => JSON.parse(line.slice(6)) as { choices: { delta?: { content?: string } }[] })
    .map(frame => frame.choices[0]?.delta?.content ?? "").join("");
  return JSON.parse(content) as Record<string, unknown>;
}
test("开发模拟不以固定剧情冒充剧本创作，真实文字模型使用同一STUDIO消息通道", async () => {
  await assert.rejects(simulate({ operation: "SCRIPT_CREATE", script: "", scriptBrief: { idea: "一个新的故事" } }), /开发模拟模型不创作剧本/);
  await assert.rejects(simulate({ operation: "SCRIPT_RECOMMEND", script: "", scriptBrief: { idea: "一个新的故事" } }), /开发模拟模型不创作剧本/);
});

test("开发模型的角色识别仅返回明确标记的模拟结构与原文字据，不伪造已生成素材", async () => {
  const result = await simulate({ operation: "ASSETS", script: "【场景：雨夜咖啡店】\n林夏：你好。\n旁白：雨还在下。", assets: [] });
  const assets = result.assets as { kind: string; name: string; sourceText: string; description: string }[];
  assert.deepEqual(assets.map(asset => [asset.kind, asset.name]), [["scene", "雨夜咖啡店"], ["character", "林夏"]]);
  assert.ok(assets.every(asset => asset.sourceText === asset.name && asset.description.startsWith("（开发模拟）")));
  assert.ok(JSON.stringify(result.warnings).includes("不代表真实模型"));
  assert.equal(JSON.stringify(result).includes("assetId"), false);
});

test("开发分镜保留原始UTF16偏移并对结果标注模拟，不改变原台词", async () => {
  const text = " 你好😀。 ";
  const result = await simulate({ operation: "STORYBOARD", script: `林夏：${text}`, beats: [{ id: "beat1", kind: "dialogue", text, speaker: "林夏", sceneName: "咖啡店" }] });
  const shots = result.shots as { visual: string; sources: { beatId: string; start: number; end: number }[] }[];
  assert.equal(shots.length, 1);
  assert.deepEqual(shots[0]?.sources[0], { beatId: "beat1", start: 0, end: text.length, startSeconds: 0, endSeconds: 1 });
  assert.ok(shots[0]?.visual.includes(text));
  assert.ok(JSON.stringify(result.warnings).includes("开发模拟"));
});

type Shot = { id?: string; title: string; scene: string; visual: string; durationSeconds: number; characters: string[]; props: string[];
  shotSize?: string; camera?: string; cameraPosition?: string; sources: { beatId: string; start: number; end: number; startSeconds: number; endSeconds: number }[] };
const compatibility = { version: 1, origin: "VIMIX_COMPAT", stage: "DIRECT", planningDurationSeconds: 30, maxShotDurationSeconds: 6, videoCapabilityKnown: true };

test("开发完整分镜按六秒真实上限拆长对白，保留所有UTF16原文且不截断代理对", async () => {
  const text = `\uFEFF　${"一".repeat(22)}😀二${"三".repeat(31)}，结束。`;
  const result = await simulate({ operation: "STORYBOARD", script: `甲：${text}`, compatibility, maxShotDurationSeconds: 6,
    assets: [{ id: "c1", kind: "character", name: "甲" }], beats: [{ id: "beat-1", kind: "dialogue", speaker: "甲", text, sceneName: "未标记场景" }] });
  const shots = result.shots as Shot[];
  assert.ok(shots.length >= 3);
  assert.equal(shots.map(shot => text.slice(shot.sources[0]!.start, shot.sources[0]!.end)).join(""), text);
  assert.equal(shots[0]?.sources[0]?.start, 0);
  assert.equal(shots.at(-1)?.sources[0]?.end, text.length);
  for (let index = 0; index < shots.length; index++) {
    const shot = shots[index]!, source = shot.sources[0]!;
    assert.ok(Number.isInteger(shot.durationSeconds) && shot.durationSeconds >= 1 && shot.durationSeconds <= 6);
    assert.equal(source.startSeconds, 0); assert.equal(source.endSeconds, shot.durationSeconds);
    if (index) assert.equal(source.start, shots[index - 1]!.sources[0]!.end);
    assert.equal(/^[\uDC00-\uDFFF]|[\uD800-\uDBFF]$/.test(text.slice(source.start, source.end)), false);
    assert.equal(shot.scene, "未标记场景"); assert.deepEqual(shot.characters, ["甲"]);
    assert.ok(shot.camera && shot.shotSize && shot.cameraPosition);
  }
  // 23 spoken characters fit six seconds; adding the 24th requires another shot.
  assert.equal(text.slice(shots[0]!.sources[0]!.start, shots[0]!.sources[0]!.end).replace(/[\s\p{P}\p{S}]/gu, "").length, 23);
});

test("开发拆镜只返回规划，动作首次完整保留且仅引用真实设定", async () => {
  const text = "甲拿起钥匙，然后缓缓起身跳舞。";
  const result = await simulate({ operation: "STORYBOARD_SPLIT", script: text,
    compatibility: { ...compatibility, stage: "PLAN" }, assets: [
      { id: "c1", kind: "character", name: "甲" }, { id: "p1", kind: "prop", name: "钥匙" }, { id: "s1", kind: "scene", name: "客厅" },
    ], beats: [{ id: "beat-1", kind: "action", text, sceneName: "客厅", characters: ["甲", "不存在的人物"] }] });
  const shots = result.shots as Shot[];
  assert.equal(shots.length, 1); assert.deepEqual(shots[0]?.characters, ["甲"]); assert.deepEqual(shots[0]?.props, ["钥匙"]);
  assert.equal(shots[0]?.scene, "客厅"); assert.equal(shots[0]?.camera, undefined);
  assert.deepEqual(shots[0]?.sources[0], { beatId: "beat-1", start: 0, end: text.length, startSeconds: 0, endSeconds: 3 });
});

test("开发简单想法不凭空创建角色、物品或地点", async () => {
  const result = await simulate({ operation: "STORYBOARD", script: "起身跳舞", compatibility, assets: [],
    beats: [{ id: "beat-1", kind: "action", text: "起身跳舞", sceneName: "未标记场景" }] });
  const shot = (result.shots as Shot[])[0]!;
  assert.equal(shot.scene, "未标记场景"); assert.deepEqual(shot.characters, []); assert.deepEqual(shot.props, []);
  assert.ok(shot.cameraPosition); assert.equal(JSON.stringify(result).includes("assetId"), false);
});

for (const operation of ["STORYBOARD_DETAIL", "STORYBOARD_REFINE"]) test(`开发${operation}精确守住选中镜头、已有作者字段与原文范围`, async () => {
  const text = "一二三四五六七八九十";
  const target = { id: "selected-2", title: "作者标题", sceneName: "客厅", visual: "作者画面", durationSeconds: 4,
    characters: ["甲"], characterLooks: { 甲: "甲" }, shotSize: "特写", camera: "作者推镜", cameraPosition: "侧面",
    startState: "作者起点", endState: "作者终点", linkedAssetIds: ["p1"],
    timeline: [{ sourceBeatId: "beat-1", sourceStart: 3, sourceEnd: 8, startSeconds: 0, endSeconds: 4 }] };
  const result = await simulate({ operation, script: `甲：${text}`, compatibility: { ...compatibility, stage: operation === "STORYBOARD_DETAIL" ? "DETAIL" : "REFINE" },
    beats: [{ id: "beat-1", kind: "dialogue", text, speaker: "甲", sceneName: "客厅" }],
    assets: [{ id: "c1", kind: "character", name: "甲" }, { id: "s1", kind: "scene", name: "客厅" }, { id: "p1", kind: "prop", name: "钥匙" }],
    targetShots: [target], currentStoryboards: [{ id: "unselected-1", title: "不能覆盖" }, target] });
  const shots = result.shots as Shot[];
  assert.equal(shots.length, 1); const shot = shots[0]!;
  assert.equal(shot.id, target.id); assert.equal(shot.title, target.title); assert.equal(shot.visual, target.visual);
  assert.equal(shot.scene, target.sceneName); assert.equal(shot.camera, target.camera); assert.equal(shot.shotSize, target.shotSize);
  assert.equal(shot.durationSeconds, 4); assert.deepEqual(shot.characters, ["甲"]); assert.deepEqual(shot.props, ["钥匙"]);
  assert.deepEqual(shot.sources, [{ beatId: "beat-1", start: 3, end: 8, startSeconds: 0, endSeconds: 4 }]);
  assert.equal(JSON.stringify(result).includes("unselected-1"), false);
});

test("开发细化填空摄影字段但不将原文压缩进超容量旧镜头", async () => {
  const text = "一".repeat(24);
  const base = { operation: "STORYBOARD_DETAIL", script: text, compatibility, beats: [{ id: "beat-1", kind: "dialogue", text }],
    targetShots: [{ id: "selected", durationSeconds: 6, timeline: [{ sourceBeatId: "beat-1", sourceStart: 0, sourceEnd: text.length, startSeconds: 0, endSeconds: 6 }] }] };
  const result = await simulate(base);
  assert.deepEqual(result.shots, []); assert.ok(JSON.stringify(result.warnings).includes("不会压缩或删改台词"));
  const shorter = await simulate({ ...base, beats: [{ id: "beat-1", kind: "dialogue", text: "你好。" }],
    targetShots: [{ id: "selected", durationSeconds: 6, timeline: [{ sourceBeatId: "beat-1", sourceStart: 0, sourceEnd: 3, startSeconds: 0, endSeconds: 6 }] }] });
  assert.ok((shorter.shots as Shot[])[0]?.camera);
});

test("开发重新生成服从输入更小的上限，重建全稿而非沿用旧镜头", async () => {
  const result = await simulate({ operation: "STORYBOARD_REGENERATE", script: "甲：一二三四五六七八九十", compatibility,
    maxShotDurationSeconds: 2, beats: [{ id: "beat-1", kind: "dialogue", text: "一二三四五六七八九十", speaker: "甲" }],
    originalStoryboards: [{ id: "old", title: "不复用旧稿" }] });
  const shots = result.shots as Shot[];
  assert.ok(shots.length >= 2); assert.ok(shots.every(shot => shot.durationSeconds <= 2 && !shot.id));
  assert.equal(shots.map(shot => "一二三四五六七八九十".slice(shot.sources[0]!.start, shot.sources[0]!.end)).join(""), "一二三四五六七八九十");
});

test("开发模型超过300镜与未知操作明确返回不可用，不能静默截掉原文", async () => {
  const tooMany = await simulate({ operation: "STORYBOARD", script: "动作", compatibility,
    beats: Array.from({ length: 301 }, (_, i) => ({ id: `beat-${i + 1}`, kind: "action", text: "动作" })) });
  assert.deepEqual(tooMany.shots, []); assert.ok(JSON.stringify(tooMany.warnings).includes("超过300镜"));
  const unsupported = await simulate({ operation: "ORIGINAL_STORYBOARD", script: "动作", beats: [] });
  assert.deepEqual(unsupported.shots, []); assert.ok(JSON.stringify(unsupported.warnings).includes("尚无模拟实现"));
});
