import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { createPinia, setActivePinia } from "pinia";
import { createMemoryHistory, createRouter } from "vue-router";
import { componentServer, mountComponent, click, textOf, settle } from "./helpers/component-host.mjs";

const server = await componentServer(resolve(import.meta.dirname, ".."), { hoistStatic: false });
after(() => server.close());
const MediaStudio = (await server.ssrLoadModule("/src/components/studio/MediaStudio.vue")).default;
const { useSession } = await server.ssrLoadModule("/src/stores/session.ts");
const { assetApi, modelApi, workbenchApi } = await server.ssrLoadModule("/src/api/modules.ts");
const { creativeApi } = await server.ssrLoadModule("/src/api/creative.ts");
const { mediaStudioApi } = await server.ssrLoadModule("/src/components/studio/use-media-studio.ts");
const button = (host, label) => host.nodes().find(node => node.tag === "button" && textOf(node).trim() === label);
const tab = (host, label) => host.nodes().find(node => node.props.role === "tab" && textOf(node).trim().startsWith(label));
const labeled = (host, label) => host.nodes().find(node => node.props["aria-label"] === label);
const flush = async () => { for (let index = 0; index < 4; index++) await settle(); };
// The custom renderer has no browser default action for a submit button.
const submitVideo = async host => {
  const form = host.nodes().find(node => node.tag === "form");
  await form.props.onSubmit({ preventDefault() {} }); await flush();
};
let ownerSequence = 70000;

async function setup(context, initial = {}, options = {}) {
  const values = new Map([["vimix.token", "reference-mode-test"]]);
  const previous = Object.getOwnPropertyDescriptor(globalThis, "localStorage");
  Object.defineProperty(globalThis, "localStorage", { configurable: true, value: { getItem: key => values.get(key) ?? null, setItem: (key, value) => values.set(key, value) } });
  context.after(() => { if (previous) Object.defineProperty(globalThis, "localStorage", previous); else delete globalThis.localStorage; });
  const asset = { id: 11, name: "人物参考图", assetType: "IMAGE", url: "/reference-11.png" };
  context.mock.method(modelApi, "preferences", async () => ["IMAGE", "VIDEO"].map((kind, index) => ({ kind, selectedModelId: index + 1, effective: { id: index + 1, priceReady: true, maxDurationSeconds: 10, videoInputCapabilities: { firstFrame: true, maxReferenceImages: 7, referenceImagesWithFirstFrame: true, referenceImagesWithoutFirstFrame: true, referenceImagesReady: true, unavailableReason: null }, inputTypes: ["text", "image"] }, options: [] })));
  context.mock.method(assetApi, "list", async () => ({ list: [asset], total: 1 }));
  context.mock.method(assetApi, "get", options.get ?? (async () => ({ asset })));
  context.mock.method(creativeApi, "studioHistory", async () => ({ candidates: [], total: 0 }));
  context.mock.method(workbenchApi, "studioMessages", async () => []);
  context.mock.method(workbenchApi, "quote", async () => ({ planVersionId: 71, stage: "SMART", lines: [], units: [], shortfallMicro: "0", totalMicro: "0", availableMicro: "0", blockers: ["测试只准备方案"] }));
  const plan = { plan: { id: 71, projectId: 8, status: "DRAFT", outputKind: "VIDEO" }, shots: [], shotAssets: {} };
  context.mock.method(workbenchApi, "plan", async () => plan);
  const prepared = [];
  context.mock.method(mediaStudioApi, "prepare", async (project, body) => { prepared.push(body); return plan; });
  context.mock.method(workbenchApi, "confirm", async () => { throw Error("切换输入方式不应开始生成"); });
  const pinia = createPinia(); setActivePinia(pinia);
  const session = useSession(pinia); session.profile = { id: ++ownerSequence, nickname: "测试账号" };
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: "/", component: { render: () => null } }] });
  await router.push("/");
  const host = await mountComponent(context, MediaStudio, { mode: "video", projectId: 8, ...initial }, { plugins: [pinia, router] });
  await flush();
  return { ...host, values, prepared, session };
}

test("视频参考图入口可点击、可键盘切换，显示实际上传区域，空图不创建方案", async context => {
  const host = await setup(context);
  const description = host.nodes().find(node => node.tag === "textarea" && node.props.id === "studio-prompt-video");
  description.props["onUpdate:modelValue"]("人物缓慢转头"); await flush();
  assert.equal(tab(host, "文字创作").props["aria-selected"], true);
  assert.equal(button(host, "生成视频").props.disabled, false);
  await click(tab(host, "参考图创作"));
  assert.equal(tab(host, "参考图创作").props["aria-selected"], true);
  assert.ok(labeled(host, "视频参考图片"));
  assert.ok(button(host, "上传参考图"));
  assert.ok(button(host, "从素材库选择参考图"));
  assert.match(textOf(host.host), /至少选择一张参考图/);
  assert.equal(button(host, "生成视频").props.disabled, true);
  assert.equal(host.prepared.length, 0);
  let pickerClicks = 0; labeled(host, "上传参考图片").click = () => pickerClicks++;
  await click(button(host, "上传参考图"));
  assert.equal(pickerClicks, 1);
  tab(host, "参考图创作").props.onKeydown({ key: "ArrowLeft", preventDefault() {} }); await flush();
  assert.equal(tab(host, "文字创作").props["aria-selected"], true);
  assert.equal(labeled(host, "视频参考图片"), undefined);
  tab(host, "文字创作").props.onKeydown({ key: "End", preventDefault() {} }); await flush();
  assert.equal(tab(host, "参考图创作").props["aria-selected"], true);
  assert.equal(host.nodes().find(node => node.tag === "textarea" && node.props.id === "studio-prompt-video"), description);
  assert.equal(description.props.value, "人物缓慢转头");
});

for (const mode of ["image", "video"]) test(`${mode}创作保留必要控件并清理报价与说明文案`, async context => {
  const host = await setup(context, { mode });
  assert.ok(button(host, mode === "image" ? "生成图片" : "生成视频"));
  assert.ok(host.nodes().some(node => node.props["aria-label"] === "画面风格"));
  assert.doesNotMatch(textOf(host.host), /查看报价|先查看实际模型与费用|草稿自动保留|FROM AN IDEA|MAKE YOUR IDEA|参考灵感 ·|示例图片不会|首帧图确定|仅调用视频模型/);
  assert.equal(host.nodes().find(node => node.props.role === "dialog"), undefined);
});

test("未选择项目时仍进入项目选择流程，不提交生成", async context => {
  let requests = 0;
  const host = await setup(context, { projectId: null, seed: { token: 1, prompt: "人物起身", referenceAssetIds: [] }, onRequestProject: () => requests++ });
  await submitVideo(host);
  assert.equal(requests, 1);
  assert.equal(host.prepared.length, 0);
});

test("从素材库添加图片后准备真实参考方案，删除末图仍停留参考模式等待补图", async context => {
  const host = await setup(context);
  host.nodes().find(node => node.tag === "textarea").props["onUpdate:modelValue"]("保持人物外观，缓慢转身");
  await click(tab(host, "参考图创作"));
  await click(button(host, "从素材库选择参考图")); await flush();
  assert.ok(labeled(host, "参考图片素材库"));
  await click(button(host, "人物参考图")); await flush();
  await click(button(host, "完成选择 · 1 张"));
  assert.equal(button(host, "生成视频").props.disabled, false);
  await submitVideo(host);
  assert.deepEqual(host.prepared[0].referenceAssetIds, [11]);
  assert.equal(host.prepared[0].kind, "VIDEO");
  assert.equal(host.nodes().find(node => node.props.role === "dialog"), undefined);
  await click(labeled(host, "移除图片1"));
  assert.equal(tab(host, "参考图创作").props["aria-selected"], true);
  assert.equal(button(host, "生成视频").props.disabled, true);
  assert.ok(button(host, "上传参考图"));
});

test("seed自动进入参考图模式，切换文字保留草稿图但不提交，账号变化清理模式", async context => {
  const host = await setup(context, { seed: { token: 1, prompt: "参考人物缓慢转头", referenceAssetIds: [11] } });
  assert.equal(tab(host, "参考图创作").props["aria-selected"], true);
  await click(tab(host, "文字创作"));
  assert.doesNotMatch(textOf(host.host), /已保留 1 张参考图/);
  assert.deepEqual(JSON.parse(host.values.get(`vimix.studio.media.v1:${host.session.profile.id}:8:video`)).referenceAssetIds, [11]);
  assert.equal(labeled(host, "移除图片1"), undefined);
  await submitVideo(host);
  assert.deepEqual(host.prepared[0].referenceAssetIds, []);
  await click(tab(host, "参考图创作"));
  assert.ok(labeled(host, "移除图片1"));
  host.values.set("vimix.token", "second-user"); host.session.profile = { id: ++ownerSequence }; await flush();
  assert.equal(tab(host, "文字创作").props["aria-selected"], true);
  assert.equal(labeled(host, "移除图片1"), undefined);
});

test("文字与参考图模式均有独立可选首帧，辅助参考不替代首帧且按模型显示七张上限", async context => {
  const host = await setup(context, {}, { get: async id => ({ asset: { id, name: id === 11 ? "首帧人物" : "场景参考", assetType: "IMAGE", url: `/image-${id}` } }) });
  context.mock.method(assetApi, "list", async () => ({ list: [
    { id: 11, name: "首帧人物", assetType: "IMAGE", url: "/image-11" },
    { id: 12, name: "场景参考", assetType: "IMAGE", url: "/image-12" },
  ], total: 2 }));
  assert.ok(labeled(host, "视频首帧图"));
  assert.match(textOf(labeled(host, "视频首帧图")), /0 \/ 1/);
  host.nodes().find(node => node.tag === "textarea").props["onUpdate:modelValue"]("起身跳舞");
  await click(button(host, "从素材库选择首帧"));
  await click(button(host, "首帧人物"));
  await click(button(host, "完成选择"));
  assert.equal(tab(host, "文字创作").props["aria-selected"], true);
  await submitVideo(host);
  assert.equal(host.prepared[0].firstFrameAssetId, 11);
  assert.deepEqual(host.prepared[0].referenceAssetIds, []);
  await click(tab(host, "参考图创作"));
  assert.ok(labeled(host, "视频首帧图"));
  assert.match(textOf(labeled(host, "视频参考图片")), /最多 7 张/);
  await click(button(host, "从素材库选择参考图"));
  await click(button(host, "场景参考"));
  await click(button(host, "完成选择 · 1 张"));
  await submitVideo(host);
  assert.equal(host.prepared[1].firstFrameAssetId, 11);
  assert.deepEqual(host.prepared[1].referenceAssetIds, [12]);
  assert.equal(host.nodes().find(node => node.tag === "textarea").props.value, "起身跳舞");
});

test("真实页面区分读取中和失效参考图，点击重试恢复后才能准备方案", async context => {
  let release;
  const waiting = new Promise(resolve => { release = resolve; });
  let failed = true;
  const host = await setup(context, { seed: { token: 1, prompt: "人物缓慢转头", referenceAssetIds: [11] } }, {
    get: async id => { await waiting; if (failed) throw Error("图片不可用"); return { asset: { id, assetType: "IMAGE", name: "人物参考", url: "/person.png" } }; },
  });
  assert.match(textOf(host.host), /正在读取参考图片/);
  assert.doesNotMatch(textOf(host.host), /读取失败或已失效/);
  assert.equal(labeled(host, "重新读取参考图片"), undefined);
  assert.equal(button(host, "生成视频").props.disabled, true);
  release(); await flush();
  assert.match(textOf(host.host), /参考图读取失败或已失效/);
  assert.match(textOf(host.host), /图片1读取失败/);
  assert.ok(labeled(host, "移除图片1"));
  assert.ok(labeled(host, "重新读取参考图片"));
  await submitVideo(host);
  assert.equal(host.prepared.length, 0);
  failed = false; await click(labeled(host, "重新读取参考图片")); await flush();
  assert.doesNotMatch(textOf(host.host), /读取失败或已失效/);
  assert.equal(button(host, "生成视频").props.disabled, false);
  await submitVideo(host);
  assert.deepEqual(host.prepared[0].referenceAssetIds, [11]);
});
