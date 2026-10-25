import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { computed, effectScope, ref } from "vue";
import { createServer } from "vite";
import { settle } from "./helpers/component-host.mjs";

const root = resolve(import.meta.dirname, "..");
const vite = await createServer({ root, configFile: false, appType: "custom", logLevel: "silent", resolve: { alias: { "@": resolve(root, "src") } },
  server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true } });
after(() => vite.close());
const { useWorkbench } = await vite.ssrLoadModule("/src/composables/useWorkbench.ts");
const { useWorkbenchContext } = await vite.ssrLoadModule("/src/composables/use-workbench-context.ts");
const { workbenchApi, modelApi, referenceApi, creatorApi, assetApi } = await vite.ssrLoadModule("/src/api/modules.ts");
const deferred = () => { let resolve; const promise = new Promise(yes => { resolve = yes; }); return { promise, resolve }; };
const selection = (itemType, itemId, projectId = 11) => ({ projectId, itemType, itemId });
const detail = (selections = [], ruleVersionId = null, id = 11) => ({ project: { id, userId: 7, creatorId: 5, ruleVersionId }, selections, latestPlan: null, repeatConfig: null });

async function setup(context, initial = detail()) {
  context.mock.method(globalThis, "fetch", async () => { throw new Error("Unexpected external request"); });
  context.mock.method(modelApi, "preferences", async () => []);
  context.mock.method(workbenchApi, "get", async () => structuredClone(initial));
  context.mock.method(workbenchApi, "messages", async () => []);
  context.mock.method(workbenchApi, "context", async () => null);
  context.mock.method(workbenchApi, "stream", async (_id, signal) => new Response(new ReadableStream({
    start(controller) { signal.addEventListener("abort", () => { try { controller.close(); } catch { /* 已取消。 */ } }, { once: true }); },
  }), { headers: { "Content-Type": "text/event-stream" } }));
  context.mock.method(creatorApi, "rules", async () => [{ rule: { seriesName: "原选规则" }, current: { id: 51, versionNo: 2 }, versions: [{ id: 51, versionNo: 2 }] }]);
  context.mock.method(referenceApi, "analysis", async () => ({ row: { referenceVideoId: 31, versionNo: 4 } }));
  context.mock.method(referenceApi, "get", async () => ({ title: "精确版本文案来源" }));
  const projectId = ref(initial.project.id); const ownerId = ref(7);
  const scope = effectScope();
  const state = scope.run(() => {
    const wb = useWorkbench(projectId, ownerId);
    const chosen = useWorkbenchContext({ selections: computed(() => wb.detail.value?.selections ?? []),
      ruleVersionId: computed(() => wb.detail.value?.project.ruleVersionId ?? null), creatorId: computed(() => wb.detail.value?.project.creatorId ?? null),
      ownerId, projectId });
    return { wb, ...chosen };
  });
  context.after(() => scope.stop());
  await settle(); await settle();
  return { ...state, scope, projectId, ownerId };
}

test("已有项目取消规则后立即清项目列与输入资料，原规则不会通过fallback再次出现", async context => {
  const state = await setup(context, detail([selection("RULE", 51)], 51));
  assert.equal(state.sources.value[0].name, "原选规则 · v2");
  await state.wb.applySelections(11, []);
  assert.equal(state.wb.detail.value.project.ruleVersionId, null);
  assert.deepEqual(state.wb.detail.value.selections, []);
  assert.deepEqual(state.sources.value, []);
});

test("一个返回的选择快照原子替换规则并显示精确ANALYSIS版本，不额外等待项目GET", async context => {
  const state = await setup(context, detail([selection("RULE", 51)], 51));
  const calls = workbenchApi.get.mock.calls.length;
  await state.wb.applySelections(11, [selection("ANALYSIS", 41)]);
  assert.equal(state.wb.detail.value.project.ruleVersionId, null);
  assert.equal(state.sources.value.length, 1); assert.equal(state.sources.value[0].itemType, "ANALYSIS");
  await settle(); await settle();
  assert.equal(state.sources.value[0].kind, "视频文案"); assert.equal(state.sources.value[0].name, "精确版本文案来源 · v4");
  assert.equal(workbenchApi.get.mock.calls.length, calls);
});

test("移除资料后的旧项目GET晚到不能把规则与输入资料重新恢复", async context => {
  const state = await setup(context, detail([selection("RULE", 51)], 51));
  const pending = deferred();
  context.mock.method(workbenchApi, "get", () => pending.promise);
  const refresh = state.wb.refreshDetail();
  await state.wb.applySelections(11, []);
  pending.resolve(detail([selection("RULE", 51)], 51)); await refresh; await settle();
  assert.equal(state.wb.detail.value.project.ruleVersionId, null);
  assert.deepEqual(state.wb.detail.value.selections, []); assert.deepEqual(state.sources.value, []);
});

test("异步读取素材期间再次移除，旧素材响应不能把标签恢复", async context => {
  const state = await setup(context);
  const pending = deferred();
  context.mock.method(assetApi, "get", () => pending.promise);
  const adding = state.wb.applySelections(11, [selection("ASSET", 71)]);
  assert.equal(state.wb.detail.value.selections[0].itemId, 71);
  await state.wb.applySelections(11, []);
  pending.resolve({ asset: { id: 71, assetType: "TEXT", name: "已移除素材" } }); await adding; await settle();
  assert.deepEqual(state.wb.selectedAssets.value, []);
  assert.deepEqual(state.wb.detail.value.selections, []);
});

test("其他项目的迟到选择和退出后的选择不能改当前输入资料", async context => {
  const state = await setup(context, detail([selection("RULE", 51)], 51));
  await state.wb.applySelections(12, [selection("ANALYSIS", 41, 12)]);
  assert.equal(state.wb.detail.value.project.ruleVersionId, 51);
  assert.equal(state.sources.value[0].itemType, "RULE");
  state.ownerId.value = null;
  await state.wb.applySelections(11, [selection("ANALYSIS", 41)]);
  assert.equal(state.wb.detail.value, null); assert.deepEqual(state.sources.value, []);
});
