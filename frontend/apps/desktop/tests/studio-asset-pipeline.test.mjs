import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { defineComponent, ref } from "vue";
import { componentServer, mountComponent, settle, click, textOf } from "./helpers/component-host.mjs";

const server = await componentServer(resolve(import.meta.dirname, ".."), { hoistStatic: false });
after(() => server.close());
const { useStudioAssetPipeline } = await server.ssrLoadModule("/src/composables/use-studio-asset-pipeline.ts");
const { assetGenerationWaves, missingAssetGenerationOrder, assetWorkflowSignature } = await server.ssrLoadModule("/src/creation/asset-workflow.ts");
const { emptyStudio } = await server.ssrLoadModule("/src/creation/studio-document.ts");
const CastStudio = (await server.ssrLoadModule("/src/components/studio/CastStudio.vue")).default;
const { assetApi } = await server.ssrLoadModule("/src/api/modules.ts");
const button = (view, label) => view.nodes().find(node => node.tag === "button" && textOf(node).trim() === label);
const labelled = (view, label) => view.nodes().find(node => node.props["aria-label"] === label);
const waitFor = async predicate => { for (let index = 0; index < 100 && !predicate(); index++) await settle(); assert.equal(!!predicate(), true); };
const assets = () => [
  { id: "look", kind: "character", name: "林夏雨衣", identityId: "main", lookStage: "雨夜", description: "蓝色雨衣" },
  { id: "main", kind: "character", name: "林夏", description: "短发青年" },
  { id: "scene", kind: "scene", name: "咖啡店", description: "临街咖啡店" },
  { id: "prop", kind: "prop", name: "信", description: "牛皮纸信封" },
];
const result = id => ({ candidateId: id.charCodeAt(0), kind: "IMAGE", previewUrl: `/result-${id}.png`, status: "AVAILABLE", isDev: false });
const deferred = () => { let resolve; return { promise: new Promise(done => { resolve = done; }), resolve: value => resolve(value) }; };

async function setup(context, overrides = {}) {
  const previous = Object.getOwnPropertyDescriptor(globalThis, "localStorage"), storage = new Map([["vimix.token", "asset-pipeline-test"], ...(overrides.initialStorage ?? [])]);
  Object.defineProperty(globalThis, "localStorage", { configurable: true, value: { getItem: key => storage.get(key) ?? null,
    setItem(key, value) { if (overrides.failStorage) throw Error("disk full"); storage.set(key, value); }, removeItem: key => storage.delete(key) } });
  context.after(() => { if (previous) Object.defineProperty(globalThis, "localStorage", previous); else delete globalThis.localStorage; });
  const ownerId = ref(1), projectId = ref(8), document = ref({ ...emptyStudio(), script: "林夏拿起信。", assets: overrides.assets ?? assets() });
  const availableResults = ref({}), generatingIds = ref([]), finishedWithoutResultIds = ref([]), hasPendingSubmission = ref(false), busy = ref(false), error = ref("");
  const calls = { prepare: [], adopt: [], refresh: 0, retry: 0, save: 0, complete: 0, errors: [] };
  const generation = { availableResults, verifiedResults: availableResults, generatingIds, finishedWithoutResultIds, hasPendingSubmission, busy, error,
    async prepare(selected) { calls.prepare.push(JSON.parse(JSON.stringify(selected)));
      assert.ok(JSON.parse(storage.get("vimix.studio.asset-pipeline.v1:1:8")).currentWave?.length);
      if (overrides.prepare) await overrides.prepare(selected, generation);
      else generatingIds.value = selected.map(asset => asset.id); },
    async refreshResults() { calls.refresh++; return overrides.refresh ? overrides.refresh() : true; },
    async retryPendingSubmission() { calls.retry++; if (overrides.retry) await overrides.retry(generation); else hasPendingSubmission.value = false; },
    async adoptResult(asset) { calls.adopt.push(asset.id); if (overrides.adopt) return overrides.adopt(asset);
      return { id: 1000 + asset.id.charCodeAt(0), assetType: "IMAGE", url: `/controlled-${asset.id}.png` }; },
  };
  let pipeline;
  await mountComponent(context, defineComponent({ setup() {
    pipeline = useStudioAssetPipeline({ ownerId, projectId, document, generation, pollIntervalMs: 0,
      save: async () => { calls.save++; return overrides.save ? overrides.save() : true; },
      onError: message => calls.errors.push(message), onComplete: () => calls.complete++ }); return () => null;
  } }), {});
  function deliver(ids) { availableResults.value = { ...availableResults.value, ...Object.fromEntries(ids.map(id => [id, result(id)])) };
    generatingIds.value = generatingIds.value.filter(id => !ids.includes(id)); }
  return { pipeline, generation, ownerId, projectId, document, storage, calls, deliver };
}

test("跨三类别缺失设定按主身份依赖分波，用户已有成品跳过，锁定缺图与循环明确拒绝", () => {
  const list = assets();
  assert.deepEqual(assetGenerationWaves(list).map(wave => wave.map(asset => asset.id)), [["main"], ["scene"], ["prop"], ["look"]]);
  list[1].assetId = 7; list[1].imageUrl = "/user-upload.png"; list[1].identityLocked = true;
  assert.deepEqual(missingAssetGenerationOrder(list, ["look"]).map(asset => asset.id), ["look"]);
  assert.equal(assetWorkflowSignature(list[1]), assetWorkflowSignature({ ...list[1] }));
  assert.throws(() => assetGenerationWaves([{ ...list[1], assetId: undefined, imageUrl: undefined }]), /已固定但缺少/);
  assert.throws(() => assetGenerationWaves([{ ...list[0], identityId: "look" }]), /循环/);
});

test("全部缺失一次提交真实身份DAG，逐项取回不按类别整波阻塞，完成自动回调", async context => {
  const state = await setup(context);
  assert.equal(await state.pipeline.start(), true);
  assert.deepEqual(state.calls.prepare.map(wave => wave.map(asset => asset.id)), [["main","look","scene","prop"]]);
  assert.deepEqual(state.calls.adopt, []);
  for (const id of ["scene","main","prop"]) {
    state.deliver([id]); await waitFor(() => state.calls.adopt.includes(id));
    const adopted = state.document.value.assets.find(asset => asset.id === id);
    assert.notEqual(adopted.identityLocked, true); assert.ok(adopted.assetId > 0); assert.equal(adopted.imageUrl, `/controlled-${id}.png`);
  }
  const variant = state.calls.prepare[0].find(item=>item.id==="look"); assert.equal(variant.identityId, "main");
  state.deliver(["look"]); await waitFor(() => state.calls.complete === 1);
  assert.equal(state.pipeline.running.value, false); assert.equal(state.pipeline.hasPending.value, false);
  assert.equal(state.pipeline.completed.value, 4); assert.equal(state.pipeline.total.value, 4);
  assert.deepEqual(state.calls.adopt, ["scene", "main", "prop", "look"]); assert.equal(state.calls.prepare.length,1);
});

test("已有同输入可核实结果先固定，不再次提交生成", async context => {
  const state = await setup(context, { assets: [assets()[1]] }); state.deliver(["main"]);
  assert.equal(await state.pipeline.start(), true);
  assert.equal(state.calls.prepare.length, 0); assert.deepEqual(state.calls.adopt, ["main"]); assert.equal(state.calls.complete, 1);
});

test("暂停取回后继续只采用原batch交付，不为其他已提交项创建新批次", async context => {
  const state = await setup(context, { assets: [assets()[1], assets()[2]] });
  await state.pipeline.start(); state.pipeline.stop(); state.deliver(["main"]); await settle();
  assert.equal(state.calls.prepare.length, 1); assert.equal(state.calls.adopt.length, 0);
  assert.equal(await state.pipeline.resume(), true);
  assert.deepEqual(state.calls.adopt, ["main"]); assert.equal(state.calls.prepare.length,1);
});

test("未知提交暂停后续，继续只核实原冻结提交，不创建第二次生成", async context => {
  const state = await setup(context, { assets: [assets()[1]], prepare: async (_assets, generation) => {
    generation.hasPendingSubmission.value = true; generation.error.value = "上游响应未知";
  }, retry: async generation => { generation.error.value = ""; generation.hasPendingSubmission.value = false; generation.generatingIds.value = ["main"]; } });
  assert.equal(await state.pipeline.start(), false); assert.equal(state.pipeline.running.value, false);
  assert.equal(state.calls.prepare.length, 1); assert.equal(await state.pipeline.resume(), true);
  assert.equal(state.calls.retry, 1); assert.equal(state.calls.prepare.length, 1);
  state.deliver(["main"]); await waitFor(() => state.calls.complete === 1);
});

test("输入或项目变化会阻止迟到结果覆盖，失败可清除后续队列且原生成记录不删除", async context => {
  const state = await setup(context, { assets: [assets()[1], assets()[2]] }); await state.pipeline.start();
  state.document.value.assets[0].description = "用户改成白发"; await waitFor(() => !state.pipeline.running.value);
  state.deliver(["main"]); await settle(); assert.equal(state.calls.adopt.length, 0); assert.equal(state.calls.prepare.length, 1);
  assert.match(state.pipeline.error.value, /设定已变化/); assert.equal(state.pipeline.discard(), true);
  assert.equal(state.pipeline.hasPending.value, false); assert.equal(state.storage.has("vimix.studio.asset-pipeline.v1:1:8"), false);
  const other = await setup(context, { assets: [assets()[1]] }); await other.pipeline.start();
  other.projectId.value = 9; await settle(); other.deliver(["main"]); await settle();
  assert.equal(other.calls.adopt.length, 0); assert.equal(other.document.value.assets[0].assetId, undefined);
});

test("生成失败保留完成项，用户继续仅重试未完成项；损坏记录或落盘失败零生成", async context => {
  const state = await setup(context, { assets: [assets()[1], assets()[2]] }); await state.pipeline.start();
  state.deliver(["scene"]);await waitFor(()=>state.calls.adopt.includes("scene"));
  state.generation.generatingIds.value = []; state.generation.finishedWithoutResultIds.value = ["main"];
  await waitFor(() => !state.pipeline.running.value); assert.match(state.pipeline.error.value, /未生成成功/);
  await state.pipeline.resume(); assert.equal(state.calls.prepare.length, 2);
  assert.deepEqual(state.calls.prepare[1].map(asset => asset.id), ["main"]);
  const corrupt = await setup(context, { initialStorage: [["vimix.studio.asset-pipeline.v1:1:8", "corrupt"]] });
  assert.equal(await corrupt.pipeline.start(), false); assert.equal(corrupt.calls.prepare.length, 0);
  assert.equal(corrupt.storage.get("vimix.studio.asset-pipeline.v1:1:8"), "corrupt");
  const full = await setup(context, { failStorage: true });
  assert.equal(await full.pipeline.start(), false); assert.equal(full.calls.prepare.length, 0);
});

test("恢复运行中队列只提示核实，不在打开页面时自动提交", async context => {
  const state = await setup(context, { assets: [assets()[1]] }); await state.pipeline.start();
  const raw = state.storage.get("vimix.studio.asset-pipeline.v1:1:8");
  const restored = await setup(context, { assets: [assets()[1]], initialStorage: [["vimix.studio.asset-pipeline.v1:1:8", raw]] });
  await settle(); assert.equal(restored.calls.prepare.length, 0); assert.equal(restored.pipeline.hasPending.value, true);
  assert.equal(restored.pipeline.running.value, false);
});

async function cast(context, extra = {}) {
  let view;
  view = await mountComponent(context, CastStudio, { modelValue: assets(), visualStyle: "电影写实", identificationEnabled: true, ...extra,
    "onUpdate:modelValue": value => { view.props.value = { ...view.props.value, modelValue: value }; } });
  return view;
}

test("上传成品和辅助参考分开，上传成品只关联真实主图，不生成或改写描述", async context => {
  const original = assetApi.upload, calls = [];
  assetApi.upload = async (kind, file) => { calls.push([kind, file]); return { asset: { id: 99, assetType: "IMAGE", url: "/uploaded.png" } }; };
  context.after(() => { assetApi.upload = original; });
  const file = { type: "image/png", name: "角色.png" }, view = await cast(context, { modelValue: [{ ...assets()[1], referenceAssetIds: [8], referenceImages: ["/ref.png"] }] });
  await labelled(view, "上传设定成品图").props.onChange({ target: { files: [file], value: "file" } }); await settle();
  const main = view.props.value.modelValue[0]; assert.equal(main.assetId, 99); assert.equal(main.imageUrl, "/uploaded.png");
  assert.equal(main.imageSource, "UPLOAD"); assert.ok(button(view, "成品图 1")); assert.match(textOf(view.host), /已上传设定图/);
  assert.deepEqual(main.referenceAssetIds, [8]); assert.equal(main.description, "短发青年"); assert.deepEqual(calls, [["IMAGE", file]]);
});

test("固定保护编辑、删除、换图与重生成；解锁使用居中弹窗且取消不改内容", async context => {
  const generated = [], original = { ...assets()[1], assetId: 7, imageUrl: "/owned.png" };
  const view = await cast(context, { modelValue: [original], onGenerate: asset => generated.push(asset) });
  await click(button(view, "固定设定")); await settle();
  assert.equal(view.props.value.modelValue[0].identityLocked, true);
  assert.equal(labelled(view, "设定名称").props.disabled, true); assert.equal(labelled(view, "设定描述").props.disabled, true);
  assert.equal(button(view, "上传成品图").props.disabled, true); assert.equal(button(view, "删除").props.disabled, true);
  assert.equal(button(view, "创作设定图").props.disabled, true);
  labelled(view, "设定描述").props.onInput({ target: { value: "非法覆盖" } }); await settle();
  assert.equal(view.props.value.modelValue[0].description, original.description); assert.deepEqual(generated, []);
  await click(button(view, "解锁设定")); await settle(); assert.ok(view.nodes().some(node => node.props.role === "dialog"));
  await click(button(view, "保留固定")); await settle(); assert.equal(view.props.value.modelValue[0].identityLocked, true);
  await click(button(view, "解锁设定")); await settle();
  const confirm = view.nodes().filter(node => node.tag === "button" && textOf(node).trim() === "解锁设定").at(-1);
  await click(confirm); await settle(); assert.equal(view.props.value.modelValue[0].identityLocked, false);
  assert.equal(labelled(view, "设定描述").props.disabled, false);
});

test("AI补全、缺失生成和继续未完成发明确事件，不展示原客户端没有的停止清除流程", async context => {
  const counts = { audit: 0, missing: 0, resume: 0, stop: 0, discard: 0 };
  const view = await cast(context, { "onAi-audit": () => counts.audit++, "onGenerate-missing": () => counts.missing++,
    "onPipeline-resume": () => counts.resume++, "onPipeline-stop": () => counts.stop++, "onPipeline-discard": () => counts.discard++ });
  assert.deepEqual(counts, { audit: 0, missing: 0, resume: 0, stop: 0, discard: 0 });
  await click(button(view, "AI补全设定")); await click(button(view, "一键生成全部缺失设定图"));
  view.props.value = { ...view.props.value, pipelineRunning: true, pipelinePending: true, pipelineStatus: "1 / 4" }; await settle();
  assert.equal(button(view, "一键生成全部缺失设定图").props.disabled, true); assert.equal(button(view,"停止后续生成"),undefined);
  view.props.value = { ...view.props.value, pipelineRunning: false }; await settle();
  await click(button(view, "继续未完成")); assert.equal(button(view,"清除后续队列"),undefined);
  assert.deepEqual(counts, { audit: 1, missing: 1, resume: 1, stop: 0, discard: 0 });
});
