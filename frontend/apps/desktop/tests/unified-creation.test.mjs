import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { componentServer, mountComponent, click, textOf, settle } from "./helpers/component-host.mjs";

const server = await componentServer(resolve(import.meta.dirname, ".."));
after(() => server.close());
const load = async name => (await server.ssrLoadModule(name)).default;
const SpeechDialog = await load("/src/components/creation/SpeechDialog.vue");
const ProjectAudioPanel = await load("/src/components/creation/ProjectAudioPanel.vue");
const ImageDesignDialog = await load("/src/components/creation/ImageDesignDialog.vue");
const TaskCard = await load("/src/components/workbench/TaskCard.vue");
const CandidateEditDialog = await load("/src/components/workbench/CandidateEditDialog.vue");
const ChatComposer = await load("/src/components/workbench/ChatComposer.vue");
const ReferenceImagePicker = await load("/src/components/creation/ReferenceImagePicker.vue");
const { projectAudioApi } = await server.ssrLoadModule("/src/api/project-audio.ts");
const { creativeApi } = await server.ssrLoadModule("/src/api/creative.ts");
const { assetApi, modelApi, workbenchApi } = await server.ssrLoadModule("/src/api/modules.ts");
const { resourceNodes } = await server.ssrLoadModule("/src/components/canvas/creative-resources.ts");
const { prepareImageDesignReferences, resolveImageDesignReference } = await server.ssrLoadModule("/src/composables/image-design-handoff.ts");
const button = (view, label) => view.nodes().find(node => node.tag === "button" && textOf(node).trim() === label);
const update = async (node, value) => { node.props["onUpdate:modelValue"](value); await settle(); };
const model = { id: 7, displayName: "配音模型", priceReady: true, reasoningEfforts: [] };
const speechQuote = { modelId: 7, displayName: "配音模型", priceVersionId: 3, unitPriceMicro: "1000000", maxMicro: "2000000", characters: 9, fingerprint: "verified-quote" };
const candidate = { id: 51, kind: "IMAGE", title: "商品图", shotNo: null, url: "/image.png", status: "AVAILABLE", expiresAt: "2099-01-01T00:00:00Z", selectedForCompose: false, selectedForVideo: false, shotId: null, planVersionId: 4, isDev: false };

test("配音只在明确确认报价后提交，修改文案使报价失效并使用新内容", async context => {
  const calls = [];
  context.mock.method(projectAudioApi, "speechOptions", async () => ({ models: [model], voices: ["alloy", "nova"], maxCharacters: 4096 }));
  context.mock.method(modelApi, "preferences", async () => [{ kind: "SPEECH", selectedModelId: 7 }]);
  context.mock.method(projectAudioApi, "speechQuote", async (_id, body) => { calls.push(["quote", body]); return speechQuote; });
  context.mock.method(projectAudioApi, "speech", async (_id, body) => { calls.push(["submit", body]); return { id: 3 }; });
  const events = [];
  const view = await mountComponent(context, SpeechDialog, { open: true, projectId: 8, initialText: "第一版口播", onSubmitted: () => events.push("submitted") });
  await click(button(view, "查看配音费用"));
  assert.equal(calls.length, 1); assert.equal(calls[0][0], "quote");
  await update(view.nodes().find(node => node.tag === "textarea"), "第二版口播");
  assert.equal(button(view, "确认费用并生成配音"), undefined);
  await click(button(view, "查看配音费用")); await click(button(view, "确认费用并生成配音"));
  assert.equal(calls[2][0], "submit"); assert.equal(calls[2][1].text, "第二版口播");
  assert.deepEqual(calls[2][1].quote, speechQuote); assert.ok(calls[2][1].idempotencyKey);
  assert.deepEqual(events, ["submitted"]);
});

test("声音建议只预览，用户应用并保存时才写入编排及当前revision", async context => {
  context.mock.method(assetApi, "list", async () => ({ list: [{ id: 9, assetType: "AUDIO", name: "背景音乐", durationMs: 12000, url: "/bgm.mp3" }] }));
  context.mock.method(projectAudioApi, "get", async () => ({ revision: 4, originalVolume: 1, tracks: [] }));
  const suggestedTrack = { id: "server-track", kind: "MUSIC", assetId: 9, candidateId: null, label: "音乐推荐片段", sourceStartMs: 2000, sourceEndMs: 9000, projectStartMs: 1000, projectEndMs: 8000, volume: .2, loop: false, fadeInMs: 500, fadeOutMs: 500, muted: false, subtitles: false };
  context.mock.method(projectAudioApi, "analyze", async () => ({ suggestedTrack, note: "推荐高能量片段", bpm: 120 }));
  const writes = [];
  context.mock.method(projectAudioApi, "save", async (_id, body) => { writes.push(body); return { ...body, revision: 5 }; });
  const view = await mountComponent(context, ProjectAudioPanel, { projectId: 8 });
  await update(view.nodes().find(node => node.tag === "select"), "asset:9");
  await click(button(view, "分析并建议位置")); assert.equal(writes.length, 0);
  assert.ok(textOf(view.host).includes("推荐高能量片段"));
  await click(button(view, "应用建议为新音轨")); assert.equal(writes.length, 0);
  await click(button(view, "保存声音编排"));
  assert.equal(writes.length, 1); assert.equal(writes[0].revision, 4); assert.equal(writes[0].tracks[0].sourceStartMs, 2000);
  assert.equal(writes[0].tracks[0].projectStartMs, 1000); assert.notEqual(writes[0].tracks[0].id, "server-track");
});

test("声音读取失败不能提交空白编排，重试恢复已有音轨", async context => {
  let fail = true; let saves = 0;
  context.mock.method(assetApi, "list", async () => ({ list: [] }));
  context.mock.method(projectAudioApi, "get", async () => { if (fail) throw new Error("读取失败"); return { revision: 2, originalVolume: 1, tracks: [] }; });
  context.mock.method(projectAudioApi, "save", async () => { saves++; });
  const view = await mountComponent(context, ProjectAudioPanel, { projectId: 8 });
  assert.equal(button(view, "保存声音编排"), undefined); assert.equal(saves, 0);
  fail = false; await click(button(view, "重新加载声音"));
  assert.ok(button(view, "保存声音编排")); assert.equal(button(view, "保存声音编排").props.disabled, true);
});

test("海报任务不会出现继续生成视频，音频候选可试听并加到音轨", async context => {
  const task = { id: 1, taskType: "GENERATE", outputKind: "POSTER", generationStage: "IMAGES", status: "SUCCEEDED", steps: [], candidates: [{ ...candidate, shotId: 71 }] };
  const view = await mountComponent(context, TaskCard, { task });
  assert.equal(button(view, "确认图片并生成视频"), undefined);
  assert.equal(button(view, "选作视频首帧"), undefined);
  view.props.value = { task: { ...task, status: "RUNNING", steps: [{ stepNo: 1, stepType: "IMAGE", shotNo: 1, status: "RUNNING" }] } }; await settle();
  assert.match(textOf(view.host), /宣传图片生成中/); assert.doesNotMatch(textOf(view.host), /关键帧处理中/);
  const audio = { ...candidate, id: 52, kind: "AUDIO", title: "口播配音", url: "/voice.mp3" };
  const added = [];
  view.props.value = { task: { ...task, taskType: "SPEECH", outputKind: "VIDEO", generationStage: null, candidates: [audio] }, onAddAudio: value => added.push(value) }; await settle();
  assert.equal(view.nodes().filter(node => node.tag === "audio").length, 1);
  await click(button(view, "加入声音编排")); assert.equal(added[0].id, 52);
});

test("画布包含文案、独立海报设计和实际生成结果，引用对象与源ID保持一致", async () => {
  const events = [];
  const design = { id: 12, planVersionId: 70, outputKind: "POSTER", title: "新品海报", headline: "新品上市", body: "已确认事实", composition: "主体居中", prompt: "方图" };
  const canvas = { creativeState: { copyBlocks: [{ messageId: 3, title: "文案", text: "原始完整文案" }], designs: [design], candidates: [{ candidateId: 51, kind: "IMAGE", title: "宣传图", status: "AVAILABLE", previewUrl: "/result.png", shotId: null, planVersionId: 70 }] } };
  const actions = { copy: value => events.push(value.content), candidate: value => events.push(value.id), modify: value => events.push(`edit:${value.id}`), preview: () => {}, design: () => {}, generate: value => events.push(value) };
  const nodes = resourceNodes(canvas, actions, 100, 2);
  assert.deepEqual(nodes.map(node => node.id), ["copy-3", "design-12", "candidate-51"]);
  assert.equal(nodes[0].data.category, "对话文本");
  nodes[0].data.onReference(); nodes[1].data.onGenerate(); nodes[2].data.onReference(); nodes[2].data.onModify();
  assert.deepEqual(events, ["原始完整文案", 70, 51, "edit:51"]);
  assert.equal(nodes[2].data.previewUrl, "/result.png");
});

test("编辑图片可单独选择商品参考图，并将引用带入报价和真实重绘", async context => {
  context.mock.method(assetApi, "list", async () => ({ list: [{ id: 91, name: "新商品参考图", assetType: "IMAGE", url: "/product.png" }], total: 1 }));
  context.mock.method(workbenchApi, "imageEditContext", async () => ({ prompt: "原图构图" }));
  const calls = [];
  context.mock.method(workbenchApi, "imageQuote", async (...args) => { calls.push(["quote", ...args]); return { totalMicro: "1000000", availableMicro: "9000000", blockers: [], lines: [{ kind: "IMAGE", modelId: 7, modelName: "图片模型", units: 1, subtotalMicro: "1000000" }] }; });
  context.mock.method(workbenchApi, "imageRedo", async (...args) => { calls.push(["redo", ...args]); });
  const view = await mountComponent(context, CandidateEditDialog, { open: true, candidate, mode: "modify", ownerId: 1, projectId: 8, textModel: null, effort: null });
  await click(button(view, "添加商品／参考图片"));
  await click(button(view, "新商品参考图"));
  await click(button(view, "查看单张重绘报价")); await click(button(view, "确认重绘这张图片"));
  assert.deepEqual(calls[0][3], [91]); assert.deepEqual(calls[1][6], [91]); assert.equal(calls[1][1], 51);
});

test("图片设计编辑保留来源与观察信息，保存比例和新文案并带并发版本", async context => {
  const design = { id: 12, planVersionId: 70, outputKind: "POSTER", aspectRatio: "1:1", title: "新品海报", sourceAssetIds: [91], visibleElements: ["白色瓶身"], colorPalette: ["白"], composition: "主体居中", visibleText: ["品牌"], uncertainties: ["成分需确认"], headline: "新品上市", body: "用户确认的商品事实", prompt: "方图", createdAt: "2026-10-26" };
  const calls = [];
  context.mock.method(creativeApi, "saveDesign", async (_id, body) => { calls.push(body); return { ...design, ...body, id: 13, planVersionId: 71 }; });
  const view = await mountComponent(context, ImageDesignDialog, { design });
  await update(view.nodes().find(node => node.tag === "select"), "9:16");
  await update(view.nodes().filter(node => node.tag === "input")[1], "秋日新品");
  await click(button(view, "保存新一版设计"));
  assert.equal(calls[0].expectedPlanVersionId, 70); assert.equal(calls[0].aspectRatio, "9:16"); assert.equal(calls[0].headline, "秋日新品");
  assert.deepEqual(calls[0].sourceAssetIds, [91]); assert.deepEqual(calls[0].uncertainties, ["成分需确认"]);
});

test("仅选图片无文字也允许用户主动发送，上传本身不会发分析请求", async context => {
  const previous = Object.getOwnPropertyDescriptor(globalThis, "ResizeObserver");
  Object.defineProperty(globalThis, "ResizeObserver", { configurable: true, value: class { observe() {} disconnect() {} } });
  context.after(() => { if (previous) Object.defineProperty(globalThis, "ResizeObserver", previous); else delete globalThis.ResizeObserver; });
  const sent = [];
  const view = await mountComponent(context, ChatComposer, { modelValue: "", placeholder: "输入", sending: false, assets: [{ id: 91, assetType: "IMAGE", name: "商品图", url: "/product.png" }], models: [{ id: 7, priceReady: true, displayName: "视觉模型", reasoningEfforts: [] }], modelId: 7, effort: null, estimate: null, maxTextPoints: 20, onSend: () => sent.push("send") });
  assert.deepEqual(sent, []);
  await click(view.nodes().find(node => node.props["aria-label"] === "发送"));
  assert.deepEqual(sent, ["send"]);
});

test("配音窗口重开读取失败时不会残留旧模型，Token变化后旧报价不能提交", async context => {
  const previous = Object.getOwnPropertyDescriptor(globalThis, "localStorage"); let token = "owner-a";
  Object.defineProperty(globalThis, "localStorage", { configurable: true, value: { getItem: () => token } });
  context.after(() => { if (previous) Object.defineProperty(globalThis, "localStorage", previous); else delete globalThis.localStorage; });
  let fail = false; let submits = 0;
  context.mock.method(projectAudioApi, "speechOptions", async () => { if (fail) throw new Error("模型读取失败"); return { models: [model], voices: ["alloy"], maxCharacters: 4096 }; });
  context.mock.method(modelApi, "preferences", async () => [{ kind: "SPEECH", selectedModelId: 7 }]);
  context.mock.method(projectAudioApi, "speechQuote", async () => speechQuote);
  context.mock.method(projectAudioApi, "speech", async () => { submits++; });
  const view = await mountComponent(context, SpeechDialog, { open: true, projectId: 8, initialText: "口播内容" });
  await click(button(view, "查看配音费用")); token = "owner-b";
  await click(button(view, "确认费用并生成配音")); assert.equal(submits, 0); assert.match(textOf(view.body), /登录身份已变化/);
  view.props.value = { ...view.props.value, open: false }; await settle(); fail = true;
  view.props.value = { ...view.props.value, open: true }; await settle();
  assert.equal(button(view, "查看配音费用").props.disabled, true);
});

test("声音保存期间不允许继续应用建议，短音频默认淡入淡出不超过有效长度", async context => {
  context.mock.method(assetApi, "list", async () => ({ list: [{ id: 9, assetType: "AUDIO", name: "短音效", durationMs: 300, url: "/short.wav" }] }));
  context.mock.method(projectAudioApi, "get", async () => ({ revision: 4, originalVolume: 1, tracks: [] }));
  const suggestion = { id: "short", kind: "MUSIC", assetId: 9, candidateId: null, label: "短音效", sourceStartMs: 0, sourceEndMs: 300, projectStartMs: 0, projectEndMs: 300, volume: .2, loop: false, fadeInMs: 100, fadeOutMs: 100, muted: false, subtitles: false };
  context.mock.method(projectAudioApi, "analyze", async () => ({ suggestedTrack: suggestion, note: "短片段", bpm: null }));
  let resolve; const calls = [];
  context.mock.method(projectAudioApi, "save", async (_id, body) => { calls.push(structuredClone(JSON.parse(JSON.stringify(body)))); return new Promise(yes => { resolve = yes; }); });
  const view = await mountComponent(context, ProjectAudioPanel, { projectId: 8 });
  await update(view.nodes().find(node => node.tag === "select"), "asset:9");
  await click(button(view, "添加音轨")); await click(button(view, "分析并建议位置")); await click(button(view, "保存声音编排"));
  assert.equal(calls[0].tracks.length, 1); assert.equal(calls[0].tracks[0].fadeInMs + calls[0].tracks[0].fadeOutMs, 200);
  const apply = button(view, "应用建议为新音轨"); assert.equal(apply.props.disabled, true); apply.props.onClick(); await settle();
  resolve({ ...calls[0], revision: 5 }); await settle();
  assert.equal(view.nodes().filter(node => node.tag === "details" && node.props.class === "track").length, 1);
});

test("配乐用途不请求或强制转写，只有明确选择转写人声才核对ASR配置", async context => {
  const previous = Object.getOwnPropertyDescriptor(globalThis, "ResizeObserver");
  Object.defineProperty(globalThis, "ResizeObserver", { configurable: true, value: class { observe() {} disconnect() {} } });
  context.after(() => { if (previous) Object.defineProperty(globalThis, "ResizeObserver", previous); else delete globalThis.ResizeObserver; });
  let reads = 0; const changes = [];
  context.mock.method(modelApi, "preferences", async () => { reads++; return []; });
  const view = await mountComponent(context, ChatComposer, { modelValue: "请安排这段背景音乐", placeholder: "输入", sending: false, assets: [{ id: 9, assetType: "AUDIO", name: "音乐" }], models: [{ id: 7, priceReady: true, displayName: "文字模型", reasoningEfforts: [] }], modelId: 7, effort: null, estimate: null, maxTextPoints: 20, onAudioIntentChange: value => changes.push(value) });
  assert.equal(reads, 0); assert.equal(view.nodes().find(node => node.props["aria-label"] === "发送").props.disabled, false);
  await click(button(view, "转写人声")); assert.deepEqual(changes, ["TRANSCRIBE"]);
  view.props.value = { ...view.props.value, audioIntent: "TRANSCRIBE" }; await settle();
  assert.equal(reads, 1); assert.equal(view.nodes().find(node => node.props["aria-label"] === "发送").props.disabled, true);
});

for (const max of [3, 4]) test(`参考图选择上限${max}张，超限禁选且不静默裁剪已有选择`, async context => {
  const images = Array.from({ length: 6 }, (_, index) => ({ id: index + 1, assetType: "IMAGE", name: `图片 ${index + 1}`, url: `/image-${index + 1}.png` }));
  context.mock.method(assetApi, "list", async () => ({ list: images, total: images.length }));
  const changes = []; const selected = Array.from({ length: max }, (_, index) => index + 1);
  const view = await mountComponent(context, ReferenceImagePicker, { modelValue: selected, disabled: false, max, "onUpdate:modelValue": value => changes.push(value) });
  await click(view.nodes().find(node => node.tag === "button" && textOf(node).startsWith("添加商品／参考图片")));
  assert.match(textOf(view.host), new RegExp(`最多选择 ${max} 张`));
  const next = button(view, `图片 ${max + 1}`); assert.equal(next.props.disabled, true); next.props.onClick(); await settle();
  assert.deepEqual(changes, []); assert.deepEqual(view.props.value.modelValue, selected);
  view.props.value = { ...view.props.value, modelValue: [...selected, max + 1] }; await settle();
  assert.match(textOf(view.host), /超出上限/); assert.equal(view.props.value.modelValue.length, max + 1); assert.deepEqual(changes, []);
});

test("旧设计超4张保留完整来源，换源只交接新图和要求到对话，不提交旧观察", async context => {
  const design = { id: 12, planVersionId: 70, outputKind: "POSTER", aspectRatio: "1:1", title: "新品海报", sourceAssetIds: [1, 2, 3, 4, 5], visibleElements: ["瓶身"], colorPalette: [], composition: "居中", visibleText: [], uncertainties: [], headline: "新品", body: "事实", prompt: "海报要求" };
  context.mock.method(assetApi, "list", async () => ({ list: [1, 2, 3, 4, 5].map(id => ({ id, name: `图片 ${id}`, assetType: "IMAGE", url: `/image-${id}.png` })), total: 5 }));
  const calls = []; const reanalyses = []; context.mock.method(creativeApi, "saveDesign", async (_id, body) => { calls.push(body); return design; });
  const view = await mountComponent(context, ImageDesignDialog, { design, onReanalyze: value => reanalyses.push(value) });
  assert.equal(button(view, "保存新一版设计").props.disabled, true); assert.deepEqual(design.sourceAssetIds, [1, 2, 3, 4, 5]);
  await click(view.nodes().find(node => node.tag === "button" && textOf(node).startsWith("添加商品／参考图片")));
  await click(button(view, "图片 5已选")); await click(button(view, "重新分析并设计"));
  assert.equal(calls.length, 0); assert.deepEqual(reanalyses[0].sourceAssetIds, [1, 2, 3, 4]);
  assert.match(reanalyses[0].text, /旧设计中的可见特征、原图文字和推测不再作为新图的观察依据/);
  assert.match(reanalyses[0].text, /比例：1:1/); assert.match(reanalyses[0].text, /设计名称：新品海报/);
  assert.equal(view.nodes().find(node => node.tag === "input").props.maxlength, "100");
  assert.deepEqual(view.nodes().filter(node => node.tag === "textarea").map(node => node.props.maxlength), ["1000", "2400"]);
});

test("重新设计交接只加入受控图片，不调用模型；项目改变时停止后续写入", async context => {
  const selects = []; let sends = 0; let current = true;
  context.mock.method(assetApi, "get", async id => ({ asset: { id, assetType: "IMAGE", name: `新商品图 ${id}` } }));
  context.mock.method(workbenchApi, "select", async (id, kind, assetId) => { selects.push([id, kind, assetId]); return [{ projectId: id, itemType: kind, itemId: assetId }]; });
  context.mock.method(workbenchApi, "send", async () => { sends++; });
  const result = await prepareImageDesignReferences(8, [91, 92], () => current);
  assert.deepEqual(result.assets.map(asset => asset.id), [91, 92]); assert.equal(sends, 0); assert.equal(selects.length, 2);
  context.mock.method(workbenchApi, "select", async () => { current = false; return []; });
  await assert.rejects(prepareImageDesignReferences(8, [91, 92], () => current), /项目或登录身份已变化/);
  assert.equal(workbenchApi.select.mock.calls.length, 1);
});

test("海报对话调整引用设计的唯一镜头，拒绝其他项目与迟到结果", async context => {
  const design = { planVersionId: 70, title: "新品海报" }; let current = true;
  context.mock.method(workbenchApi, "plan", async () => ({ plan: { id: 70, projectId: 8, outputKind: "POSTER" }, shots: [{ id: 701 }] }));
  assert.deepEqual(await resolveImageDesignReference(8, design, () => current), { type: "SHOT", id: 701, label: "新品海报", previewUrl: null });
  await assert.rejects(resolveImageDesignReference(9, design, () => current), /图片设计引用已变化/);
  context.mock.method(workbenchApi, "plan", async () => { current = false; return { plan: { projectId: 8, outputKind: "POSTER" }, shots: [{ id: 701 }] }; });
  await assert.rejects(resolveImageDesignReference(8, design, () => current), /项目或登录身份已变化/);
});
