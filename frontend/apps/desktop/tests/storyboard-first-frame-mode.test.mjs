import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { componentServer, mountComponent, click, textOf, settle } from "./helpers/component-host.mjs";

const server = await componentServer(resolve(import.meta.dirname, ".."), { hoistStatic: false });
after(() => server.close());
const { emptyStudio, readStudio, studioPlanDraft } = await server.ssrLoadModule("/src/creation/studio-document.ts");
const { parseScreenplay, buildStoryboards } = await server.ssrLoadModule("/src/creation/algorithms.ts");
const { splitCreationShot, resizeCreationShot } = await server.ssrLoadModule("/src/creation/shot-editing.ts");
const StoryboardStudio = (await server.ssrLoadModule("/src/components/studio/StoryboardStudio.vue")).default;
const script = "场景：咖啡店\n林夏：你终于来了，我一直在这里等你，今天请把那封信交给我。\n林夏拿起桌上的信封，打开后缓缓站起来。";
const frame = { firstFrameAssetId: 55, firstFrameUrl: "/actual-tail.png", firstFrameSignature: "a".repeat(64), firstFrameSource: "PREVIOUS_TAIL", firstFrameSourceCandidateId: 1001 };
function fixture() {
  const parsed = parseScreenplay(script), shots = splitCreationShot(buildStoryboards(parsed.beats, { targetDurationSeconds: 15 })[0]);
  Object.assign(shots[1], frame);
  return { ...emptyStudio(), script, analysedScript: script, storyboardSourceScript: script,
    beats: parsed.beats, assets: parsed.assets, shots };
}
const button = (view, label) => view.nodes().find(node => node.tag === "button" && textOf(node).trim() === label);
const labelled = (view, label) => view.nodes().find(node => node.props["aria-label"] === label);

test("首帧来源和真实前镜候选配对校验，完整方案只复用手动/生成图而不用历史尾帧", () => {
  const document = fixture();
  assert.equal(readStudio(document).shots[1].firstFrameSourceCandidateId, 1001);
  assert.equal(studioPlanDraft(document, "连续方案").shots[1].firstFrameAssetId, undefined);
  for (const source of ["MANUAL", "GENERATED"]) {
    const independent = structuredClone(document); independent.shots[1].transition = "rebuild";
    independent.shots[1].firstFrameSource = source; delete independent.shots[1].firstFrameSourceCandidateId;
    assert.equal(studioPlanDraft(independent, "独立首帧").shots[1].firstFrameAssetId, 55);
  }
  const legacy = structuredClone(document); delete legacy.shots[1].firstFrameSource; delete legacy.shots[1].firstFrameSourceCandidateId;
  assert.equal(studioPlanDraft(legacy, "旧首帧兼容").shots[1].firstFrameAssetId, 55);
  for (const fields of [{ firstFrameSource: "FAKE" }, { firstFrameSourceCandidateId: 0 }, { firstFrameSourceCandidateId: "1001" },
    { firstFrameSourceCandidateId: 1.5 }, { firstFrameSourceCandidateId: undefined }, { firstFrameSource: "MANUAL" }]) {
    const invalid = structuredClone(document); Object.assign(invalid.shots[1], fields);
    assert.throws(() => readStudio(invalid), /无效/);
  }
  const detached = structuredClone(document); delete detached.shots[1].firstFrameAssetId; delete detached.shots[1].firstFrameUrl; delete detached.shots[1].firstFrameSignature;
  assert.throws(() => readStudio(detached), /无效/);
});

test("改镜长或拆分清除首帧来源链，保持标题则保留有效尾帧来源", () => {
  const shot = fixture().shots[1], resized = resizeCreationShot(shot, 4), parts = splitCreationShot(shot);
  for (const item of [resized, ...parts]) {
    assert.equal(item.firstFrameAssetId, undefined); assert.equal(item.firstFrameSource, undefined); assert.equal(item.firstFrameSourceCandidateId, undefined);
  }
  assert.equal(resizeCreationShot(shot, shot.durationSeconds).firstFrameSourceCandidateId, 1001);
});

async function mounted(context) {
  const document = fixture(), events = []; let view;
  view = await mountComponent(context, StoryboardStudio, { shots: document.shots, assets: document.assets, script, visualStyle: "电影写实",
    durationSeconds: 15, aspectRatio: "16:9", valid: true, validationErrors: [], busy: false, stale: false,
    aiEnabled: true, perShotGenerationEnabled: true,
    "onUpdate:shots": shots => { events.push(["update", shots.map(shot => shot.transition)]); view.props.value = { ...view.props.value, shots }; },
    "onGenerate-shot": (shot, stage) => events.push(["single", shot, stage]),
    "onGenerate-range": input => events.push(["range", input]), "onPick-first-frame": id => events.push(["pick", id]),
  });
  await click(button(view,"高级编辑"));
  await click(labelled(view, "选择分镜 2"));
  return { view, events, document };
}

test("真实尾帧明确标为前镜实际末帧，显式本镜图片生成先切重建再发送新对象", async context => {
  const { view, events } = await mounted(context);
  assert.match(textOf(view.host), /前镜实际末帧/);
  assert.ok(view.nodes().some(node => node.tag === "img" && node.props.src === "/actual-tail.png"));
  await click(button(view, "生成本镜头图片"));
  assert.deepEqual(events[0], ["update", ["rebuild", "rebuild"]]);
  assert.equal(events[1][0], "single"); assert.equal(events[1][1].transition, "rebuild"); assert.equal(events[1][2], "image");
  assert.equal(events[1][1].firstFrameSource, undefined); assert.equal(events[1][1].firstFrameSourceCandidateId, undefined);
  assert.equal(view.props.value.shots[1].firstFrameAssetId, undefined);
});

test("范围首帧和素材首帧选择先切独立重建，范围视频仍保持承接语义", async context => {
  await context.test("范围首帧", async current => {
    const images = await mounted(current); await click(button(images.view, "生成所选镜头图片"));
    assert.deepEqual(images.events[0], ["update", ["rebuild", "rebuild"]]); assert.equal(images.events[1][0], "range");
    assert.equal(images.events[1][1].stage, "image");
  });
  await context.test("选择素材首帧", async current => {
    const picked = await mounted(current); await click(button(picked.view, "素材库首帧"));
    assert.deepEqual(picked.events[0], ["update", ["rebuild", "rebuild"]]);
    assert.deepEqual(picked.events[1], ["pick", picked.document.shots[1].id]);
  });
  await context.test("范围视频", async current => {
    const videos = await mounted(current); await click(button(videos.view, "生成所选镜头视频"));
    assert.equal(videos.events.length, 1); assert.equal(videos.events[0][0], "range"); assert.equal(videos.events[0][1].stage, "video");
    assert.equal(videos.view.props.value.shots[1].transition, "continue");
  });
});

test("当前或上游语义变化清除旧尾帧来源，标题变化不清除", async context => {
  await context.test("当前标题和语义", async current => {
    const { view } = await mounted(current);
    labelled(view, "镜头标题").props.onInput({ target: { value: "新标题" } }); await settle();
    assert.equal(view.props.value.shots[1].firstFrameSourceCandidateId, 1001);
    labelled(view, "分镜画面描述").props.onInput({ target: { value: "改变动作" } }); await settle();
    assert.equal(view.props.value.shots[1].firstFrameSourceCandidateId, undefined);
  });
  await context.test("上游语义", async current => {
    const upstream = await mounted(current); await click(labelled(upstream.view, "选择分镜 1"));
    labelled(upstream.view, "分镜画面描述").props.onInput({ target: { value: "改变前镜画面" } }); await settle();
    assert.equal(upstream.view.props.value.shots[1].firstFrameSource, undefined);
    assert.equal(upstream.view.props.value.shots[1].firstFrameSourceCandidateId, undefined);
  });
});
