import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { effectScope, ref } from "vue";
import { createPinia, setActivePinia } from "pinia";
import { createMemoryHistory, createRouter } from "vue-router";
import { componentServer, mountComponent, click, textOf, settle, walk } from "./helpers/component-host.mjs";

const server = await componentServer(resolve(import.meta.dirname, ".."));
after(() => server.close());
const { usePlanEditorMedia } = await server.ssrLoadModule("/src/composables/use-plan-editor-media.ts");
const PlanEditor = (await server.ssrLoadModule("/src/pages/workbench/PlanEditorPage.vue")).default;
const { workbenchApi, assetApi } = await server.ssrLoadModule("/src/api/modules.ts");
const { useSession } = await server.ssrLoadModule("/src/stores/session.ts");
const deferred = () => { let resolve, reject; const promise = new Promise((yes, no) => { resolve = yes; reject = no; }); return { promise, resolve, reject }; };
const labeled = (view, label) => view.nodes().find(node => node.props["aria-label"] === label);
const button = (view, label) => view.nodes().find(node => node.tag === "button" && textOf(node).trim() === label);
const shot = id => ({ id, planVersionId: 6, shotNo: id - 50, durationMs: 3000, visual: `镜头${id}的完整画面描述，后续动作继续发生`, copyText: `口播${id}`,
  subtitle: "字幕", audioNote: "环境声", generationMethod: "IMAGE_TO_VIDEO", prompt: "明确的镜头提示词", sourceRange: null, needsUpdate: id === 52 });
const plan = (id = 6, projectId = 8) => ({ plan: { id, projectId, versionNo: id - 5, status: "DRAFT", outputKind: "VIDEO", aspectRatio: "16:9", title: "分镜预览检查", scriptText: "完整口播", voicePlan: "配音安排", subtitlePlan: "字幕样式", changeNotes: "说明" },
  shots: [51, 52, 53, 54].map(shot), shotAssets: { 51: [901], 52: [901], 53: [901, 9999] } });
const asset = id => ({ asset: { id, assetType: "IMAGE", name: `参考素材${id}`, url: `/reference-${id}.png` } });
const candidate = (id, shotId, kind, changes = {}) => ({ id, shotId, kind, planVersionId: 6, status: "AVAILABLE", url: `/result-${id}.${kind === "VIDEO" ? "mp4" : "png"}`,
  title: `实际结果${id}`, selectedForCompose: false, selectedForVideo: false, ...changes });
const messages = candidates => [{ task: { candidates } }];
function mountMedia(context, initial = plan()) {
  const scope = effectScope(), detail = ref(initial), owner = ref(1);
  const media = scope.run(() => usePlanEditorMedia(detail, owner));
  context.after(() => scope.stop());
  return { ...media, detail, owner };
}

test("每镜严格关联当前版本结果，视频优先且保留明确选用，参考素材与未生成不冒充结果", async context => {
  const reads = [];
  context.mock.method(assetApi, "get", async id => { reads.push(id); return asset(id); });
  context.mock.method(assetApi, "list", async () => { throw new Error("不能扫描素材库前100条代替精确引用"); });
  context.mock.method(workbenchApi, "messages", async () => messages([
    candidate(1, 51, "IMAGE"), candidate(2, 51, "VIDEO", { selectedForCompose: true }), candidate(3, 51, "VIDEO"),
    candidate(4, 52, "IMAGE"), candidate(5, 53, "IMAGE", { status: "EXPIRED" }),
    candidate(6, 53, "IMAGE", { planVersionId: 5 }), candidate(7, null, "VIDEO"), candidate(8, 54, "IMAGE", { status: "DISCARDED" }),
  ]));
  const state = mountMedia(context); await settle();
  assert.equal(state.media(51, [901]).url, "/result-2.mp4");
  assert.equal(state.media(51, [901]).label, "已生成片段");
  assert.equal(state.media(52, [901]).url, "/result-4.png");
  assert.equal(state.media(52, [901]).label, "已生成首帧");
  assert.equal(state.media(53, [901, 9999]).label, "参考素材 · 非生成结果");
  assert.equal(state.media(54, []).label, "暂无可用生成结果");
  assert.deepEqual(reads, [901, 9999]);
  assert.equal(assetApi.list.mock.calls.length, 0);
});

test("版本或账号切换取消旧结果，迟到素材与候选不能替换当前镜头", async context => {
  const oldMessages = deferred(), oldAsset = deferred(); let oldSignal;
  context.mock.method(workbenchApi, "messages", async (_id, signal) => {
    if (!oldSignal) { oldSignal = signal; return oldMessages.promise; }
    return messages([candidate(20, 51, "IMAGE", { planVersionId: 7 })]);
  });
  context.mock.method(assetApi, "get", async id => oldSignal.aborted ? asset(id) : oldAsset.promise);
  const state = mountMedia(context); await settle();
  state.owner.value = 2;
  state.detail.value = plan(7);
  await settle();
  assert.equal(oldSignal.aborted, true);
  oldMessages.resolve(messages([candidate(1, 51, "IMAGE")])); oldAsset.resolve({ asset: { ...asset(901).asset, url: "/old-account.png" } });
  await settle(); await settle();
  assert.equal(state.media(51, [901]).url, "/result-20.png");
  assert.equal(state.media(53, [901]).url, "/reference-901.png");
});

test("结果读取失败保持参考身份，刷新后使用实际结果，不把读取失败写成未生成", async context => {
  let failed = true;
  context.mock.method(assetApi, "get", async id => asset(id));
  context.mock.method(workbenchApi, "messages", async () => { if (failed) throw new Error("读取失败"); return messages([candidate(3, 53, "VIDEO")]); });
  const state = mountMedia(context); await settle();
  assert.equal(state.failed.value, true);
  assert.equal(state.media(53, [901]).label, "参考素材 · 结果读取失败");
  failed = false; await state.reload();
  assert.equal(state.failed.value, false);
  assert.equal(state.media(53, [901]).url, "/result-3.mp4");
});

async function mountPage(context, options = {}) {
  context.mock.method(globalThis, "fetch", async () => { throw new Error("禁止真实接口"); });
  context.mock.method(assetApi, "get", async id => asset(id));
  context.mock.method(workbenchApi, "plan", async (id, signal) => options.read ? options.read(id, signal) : plan(id));
  context.mock.method(workbenchApi, "messages", async () => messages([candidate(11, 51, "VIDEO"), candidate(12, 52, "IMAGE")]));
  context.mock.method(workbenchApi, "confirm", async () => { throw new Error("浏览不得生成"); });
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: "/workbench/:projectId/plan", component: { render: () => null } }, { path: "/workbench/:projectId", component: { render: () => null } }] });
  await router.push("/workbench/8/plan?plan=6");
  const pinia = createPinia(); setActivePinia(pinia);
  const session = useSession(pinia); session.profile = { id: 1 };
  const view = await mountComponent(context, PlanEditor, {}, { plugins: [pinia, router] });
  await settle();
  return { view, router, session };
}

test("真实编辑页各镜头显示不同结果或参考标注，删除前镜头不串图，全部编辑区域可访问", async context => {
  const { view } = await mountPage(context);
  assert.equal(walk(labeled(view, "编辑镜头 1")).find(node => node.tag === "video").props.src, "/result-11.mp4");
  assert.equal(walk(labeled(view, "编辑镜头 2")).find(node => node.tag === "img").props.src, "/result-12.png");
  assert.match(textOf(labeled(view, "编辑镜头 3")), /参考素材 · 非生成结果/);
  assert.match(textOf(labeled(view, "编辑镜头 4")), /暂无可用生成结果/);
  await click(labeled(view, "编辑镜头 3"));
  assert.match(textOf(labeled(view, "镜头内容编辑")), /仅用于人物、商品或风格参考，不是本镜生成结果/);
  assert.ok(labeled(view, "本段生成提示词")); assert.ok(labeled(view, "全片配音安排")); assert.ok(labeled(view, "关联修改说明"));
  await click(labeled(view, "编辑镜头 1")); await click(button(view, "删除镜头"));
  assert.equal(walk(labeled(view, "编辑镜头 1")).find(node => node.tag === "img").props.src, "/result-12.png");
  assert.match(textOf(labeled(view, "编辑镜头 1")), /内容已修改/);
  assert.equal(workbenchApi.confirm.mock.calls.length, 0);
});

test("真实编辑页切换账号和版本时忽略迟到方案，不把旧用户分镜覆盖到当前页", async context => {
  const old = deferred(); let oldSignal;
  const { view, router, session } = await mountPage(context, { read: async (id, signal) => { if (id === 6) { oldSignal = signal; return old.promise; } return { ...plan(id), shots: [{ ...shot(71), visual: "新账号的方案" }] }; } });
  session.profile = { id: 2 };
  await router.replace("/workbench/8/plan?plan=7"); await settle();
  assert.equal(oldSignal.aborted, true);
  old.resolve(plan()); await settle();
  assert.match(textOf(view.host), /新账号的方案/);
  assert.doesNotMatch(textOf(view.host), /镜头51的完整画面描述/);
});

test("镜头修改仅发送本镜文字，显式空音频列表不转写历史素材，失败保留修改意见", async context => {
  let failed = true; const requests = [];
  context.mock.method(workbenchApi, "send", async (id, body) => { requests.push([id, body]); if (failed) throw new Error("发送失败"); });
  const { view, router } = await mountPage(context);
  await click(labeled(view, "编辑镜头 2"));
  labeled(view, "镜头修改意见").props["onUpdate:modelValue"]("让人物走近镜头"); await settle();
  await click(labeled(view, "发送到对话"));
  assert.equal(labeled(view, "镜头修改意见").props.value, "让人物走近镜头");
  assert.deepEqual(requests[0][1].audioAssetIds, []); assert.equal(requests[0][1].audioIntent, "ARRANGE");
  assert.equal(requests[0][1].text, "【镜头 2】让人物走近镜头");
  failed = false; await click(labeled(view, "发送到对话"));
  assert.equal(router.currentRoute.value.path, "/workbench/8");
});
