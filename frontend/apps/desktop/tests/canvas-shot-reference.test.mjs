import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { h } from "vue";
import { VueFlow } from "@vue-flow/core";
import { createPinia, setActivePinia } from "pinia";
import { componentServer, mountComponent, settle } from "./helpers/component-host.mjs";

// 用受控的 VueFlow 宿主触发真实组件的 node-click，避免引入浏览器尺寸和拖动实现。
const server = await componentServer(resolve(import.meta.dirname, ".."));
after(() => server.close());
const Canvas = (await server.ssrLoadModule("/src/components/canvas/ProjectElementCanvas.vue")).default;
const { canvasApi, assetApi, referenceApi } = await server.ssrLoadModule("/src/api/modules.ts");
const { useSession } = await server.ssrLoadModule("/src/stores/session.ts");

function snapshot(source) {
  return { projectId: 8, projectTitle: "当前创作", source, projectMode: source === "REFERENCE" ? "REFERENCE" : "SAME_STYLE",
    referenceId: source === "REFERENCE" ? 4 : null, referenceTitle: source === "REFERENCE" ? "商品参考原片" : null,
    analysis: source === "REFERENCE" ? { id: 12, versionNo: 3 } : null, report: null, planId: 70, planVersionNo: 2,
    shots: [{ no: 1, startSec: 0, endSec: 3, caption: source === "REFERENCE" ? "原片商品特写" : "创作人物开场", previewUrl: null }],
    elements: [{ element: { id: "CG1", type: "PRODUCT", name: "商品", description: "商品设置", shots: [1] }, action: "KEEP", replacement: null, stale: false }],
    revision: "canvas-revision", creativeState: { latestPlan: { plan: { id: 70 }, shots: [{ id: 901, shotNo: 1, visual: "创作人物开场" }] }, copyBlocks: [], candidates: [], designs: [] } };
}

async function mount(context, source, embedded) {
  const pinia = createPinia(); setActivePinia(pinia); useSession().profile = { id: 1 };
  context.mock.method(VueFlow, "setup", (_props, { emit }) => () => h("canvas-flow-host", {
    onShot: node => emit("nodeClick", { node }),
  }));
  context.mock.method(canvasApi, "get", async () => snapshot(source));
  context.mock.method(assetApi, "list", async () => ({ list: [], total: 0 }));
  context.mock.method(assetApi, "profiles", async () => []);
  context.mock.method(referenceApi, "frames", async () => []);
  const references = []; const copies = [];
  const view = await mountComponent(context, Canvas, { projectId: 8, embedded,
    onReference: value => references.push(value), onCopy: value => copies.push(value) }, { plugins: [pinia] });
  await settle();
  const flow = view.nodes().find(node => node.tag === "canvas-flow-host");
  assert.ok(flow, "真实画布已载入并绑定镜头点击事件");
  return { flow, references, copies };
}

for (const embedded of [true, false]) {
  test(`${embedded ? "内嵌" : "独立"}参考画布镜头只引用原片观察，不映射同序号创作镜头`, async context => {
    const { flow, references, copies } = await mount(context, "REFERENCE", embedded);
    flow.props.onShot({ id: "shot-1", type: "shot" });
    assert.deepEqual(references, []);
    assert.equal(copies.length, 1);
    assert.match(copies[0].content, /商品参考原片.*分析 v3.*原片镜头 1（0—3 秒）/);
    assert.match(copies[0].content, /原片商品特写/);
    assert.doesNotMatch(copies[0].content, /创作人物开场/);
    assert.match(copies[0].content, /不要把它直接当作当前创作方案中的同号镜头/);
  });

  test(`${embedded ? "内嵌" : "独立"}创作画布镜头保持明确的方案镜头引用`, async context => {
    const { flow, references, copies } = await mount(context, "CREATION", embedded);
    flow.props.onShot({ id: "shot-1", type: "shot" });
    assert.deepEqual(copies, []);
    assert.deepEqual(references, [{ type: "SHOT", id: 901, label: "镜头 1", previewUrl: null }]);
    flow.props.onShot({ id: "shot-2", type: "shot" });
    assert.equal(references.length, 1, "不存在的画布卡片不能意外引用其他镜头");
  });
}
