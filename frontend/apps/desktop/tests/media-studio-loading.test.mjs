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
const { modelApi, workbenchApi } = await server.ssrLoadModule("/src/api/modules.ts");
const { creativeApi } = await server.ssrLoadModule("/src/api/creative.ts");
let userId = 120000;
const flush = async () => { for (let i=0; i<4; i++) await settle(); };
const byClass = (host, cls) => host.nodes().find(node => typeof node.props.class === "string" && node.props.class.split(/\s+/).includes(cls));

async function setup(context, mode, task = {}) {
  const previous = Object.getOwnPropertyDescriptor(globalThis, "localStorage");
  const values = new Map([["vimix.token", "loading-test"]]);
  Object.defineProperty(globalThis, "localStorage", { configurable: true, value: { getItem: key => values.get(key) ?? null, setItem: (key, value) => values.set(key, value) } });
  context.after(() => { if (previous) Object.defineProperty(globalThis, "localStorage", previous); else delete globalThis.localStorage; });
  context.mock.method(modelApi, "preferences", async () => ["IMAGE", "VIDEO"].map((kind,index) => ({ kind, selectedModelId: index+1, effective: { id:index+1, priceReady:true, videoInputCapabilities: { firstFrame: true, maxReferenceImages: 7, referenceImagesWithFirstFrame: true, referenceImagesWithoutFirstFrame: true, referenceImagesReady: true, unavailableReason: null }, inputTypes:["text","image"], maxDurationSeconds:10 }, options:[] })));
  const kind = mode === "image" ? "IMAGE" : "VIDEO";
  const candidate = { candidateId: 20, kind, title: "历史作品", status: "AVAILABLE", taskStatus: "SUCCEEDED", planVersionId: 2, shotId: 1, shotNo: 1, previewUrl: "/old-result", thumbnailUrl: "/old-result", textContent: null, generatedAt: "2026-01-01T00:00:00Z", expiresAt: "2028-01-01T00:00:00Z", selectedForCompose: false, selectedForVideo: false, canRestore: false, restoreUnavailableReason: null, isDev: false };
  context.mock.method(creativeApi, "studioHistory", async () => ({ candidates: [candidate], total:1 }));
  context.mock.method(workbenchApi, "studioMessages", async () => [{ createdAt: new Date(Date.now()-12000).toISOString(), task: { id:31, planVersionId:3, status:"RUNNING", progressText:`正在生成${mode === "image" ? "图片" : "视频"}`, progressDone:1, progressTotal:2, generationStage:"IMAGES", candidates:[], ...task } }]);
  const pinia = createPinia(); setActivePinia(pinia); useSession(pinia).profile = { id: ++userId, nickname: "测试" };
  const router = createRouter({ history:createMemoryHistory(), routes:[{ path:"/", component:{ render:()=>null } }] }); await router.push("/");
  // The lightweight renderer does not provide browser media and resize APIs.
  const previousObserver = Object.getOwnPropertyDescriptor(globalThis, "ResizeObserver");
  Object.defineProperty(globalThis, "ResizeObserver", { configurable:true, value:class { observe() {} disconnect() {} } });
  context.after(() => { if (previousObserver) Object.defineProperty(globalThis, "ResizeObserver", previousObserver); else delete globalThis.ResizeObserver; });
  const host = await mountComponent(context, MediaStudio, { mode, projectId:8 }, { plugins:[pinia,router] }); await flush();
  const element = Object.getPrototypeOf(host.host);
  element.pause = () => {}; element.load = () => {}; element.removeAttribute = function(name) { delete this.props[name]; };
  return host;
}

for (const mode of ["image", "video"]) test(`${mode}等待界面居中显示真实状态与进度，历史可查看并返回进度`, async context => {
  const host = await setup(context, mode);
  const loading = byClass(host, "generation-loading");
  assert.ok(loading);
  assert.match(textOf(loading), mode === "image" ? /正在生成图片/ : /正在生成视频/);
  assert.match(textOf(loading), /已等待 0分\d+秒/);
  assert.match(textOf(loading), /50%/);
  assert.ok(host.nodes().find(node => node.props.role === "status" && textOf(node).includes(mode === "image" ? "正在生成图片" : "正在生成视频")));
  assert.ok(host.nodes().find(node => node.props["aria-live"] === "off" && textOf(node).includes("已等待")));
  assert.equal(byClass(host, "spinner").props["aria-hidden"], undefined);
  assert.equal(byClass(host, "spinner-frame").props["aria-hidden"], "true");
  const history = mode === "image" ? host.nodes().find(node => node.tag === "button" && node.props["aria-label"] === "历史作品") : host.nodes().find(node => node.tag === "button" && textOf(node).includes("历史作品"));
  assert.ok(history); await click(history); await flush();
  assert.equal(byClass(host, "generation-loading"), undefined);
  assert.ok(byClass(host, "loading-return"));
  assert.ok(mode === "image" ? byClass(host, "image-open") : host.nodes().some(node => node.tag === "video"));
  await click(byClass(host, "loading-return")); await flush();
  assert.ok(byClass(host, "generation-loading"));
});

test("上游已完成待下载显示真实阶段，原任务可免费找回且不提交新生成", async context => {
  let calls=0;
  const task = { status:"PARTIAL", generationStage:"SMART", outputKind:"VIDEO", canRecoverResult:true,
    progressText:"上游已完成，视频文件尚未取回", steps:[{ errorCode:"RESULT_DOWNLOAD_FAILED" }] };
  context.mock.method(workbenchApi,"recoverTaskResults",async id=>{ calls++; assert.equal(id,31);
    task.recoveredResultCount=1; task.canRecoverResult=false; task.progressDone=2; task.progressTotal=2;
    return { items:[{ status:"RECOVERED" }] }; });
  context.mock.method(workbenchApi,"confirm",async()=>{ throw Error("不应发起付费生成"); });
  const host=await setup(context,"video",task);
  assert.match(textOf(host.host),/结果待取回/);
  assert.doesNotMatch(textOf(host.host),/当前任务仍在执行/);
  const recover=host.nodes().find(node=>node.tag==="button" && textOf(node).trim()==="找回结果");
  assert.ok(recover); await click(recover); await flush();
  assert.equal(calls,1);
  assert.doesNotMatch(textOf(host.host),/已找回 1 个结果|未扣费|原任务未完成|100%/);
  assert.equal(byClass(host,"task-state"),undefined);
});

test("只取回部分结果的旧任务保留简短找回入口，UNKNOWN仍显示核实状态", async context => {
  const host = await setup(context,"video",{ status:"PARTIAL", generationStage:"SMART", outputKind:"VIDEO", recoveredResultCount:1,
    canRecoverResult:true, recoveryNote:"已找回 1 个结果，可继续原任务，未扣费" });
  assert.ok(byClass(host,"task-state"));
  assert.match(textOf(host.host),/结果待取回/);
  assert.ok(host.nodes().find(node=>node.tag==="button" && textOf(node).trim()==="找回结果"));
  assert.doesNotMatch(textOf(host.host),/已找回 1 个结果|未扣费/);
  context.mock.method(workbenchApi,"studioMessages",async()=>[{ createdAt:new Date().toISOString(),
    task:{id:31,planVersionId:3,status:"UNKNOWN",generationStage:"SMART",outputKind:"VIDEO",recoveredResultCount:1,candidates:[]} }]);
  await click(host.nodes().find(node=>node.tag==="button" && node.props.title==="刷新结果")); await flush();
  assert.ok(byClass(host,"generation-loading"));
  assert.match(textOf(host.host),/正在核实结果/);
});
