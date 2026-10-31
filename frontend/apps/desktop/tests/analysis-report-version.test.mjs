import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { effectScope, nextTick, ref } from "vue";
import { createPinia } from "pinia";
import { createMemoryHistory, createRouter } from "vue-router";
import { componentServer, mountComponent, click, textOf } from "./helpers/component-host.mjs";

const root = resolve(import.meta.dirname, "..");
const server = await componentServer(root);
after(() => server.close());
const { requestedAnalysisVersion, selectAnalysisVersion } = await server.ssrLoadModule("/src/pages/references/analysis-version.ts");
const { useAnalysisReport } = await server.ssrLoadModule("/src/pages/references/use-analysis-report.ts");
const { referenceApi } = await server.ssrLoadModule("/src/api/modules.ts");
const { ApiError } = await server.ssrLoadModule("/src/api/http.ts");
const version = (id, referenceVideoId = 4) => ({ id, referenceVideoId, versionNo: id, status: "COMPLETE" });
const detail = (id, referenceVideoId = 4) => ({ row: version(id, referenceVideoId), report: { coverage: `版本${id}` } });
const settle = async () => { await nextTick(); await new Promise(resolve => setImmediate(resolve)); };

test("版本参数只接受正安全整数；指定版本必须属于当前视频，缺失不会退回最新", () => {
  assert.equal(requestedAnalysisVersion(undefined), null);
  assert.equal(requestedAnalysisVersion("37"), 37);
  for (const value of [null, "", "0", "-1", "01", "1.5", "1e3", "9007199254740992", ["37"]]) {
    assert.throws(() => requestedAnalysisVersion(value), /参数无效/);
  }
  const versions = [version(50), version(37)];
  assert.equal(selectAnalysisVersion(versions, 4, null), 50);
  assert.equal(selectAnalysisVersion(versions, 4, 37), 37);
  assert.equal(selectAnalysisVersion([], 4, null), null);
  assert.throws(() => selectAnalysisVersion(versions, 4, 99), /不属于当前视频/);
  assert.throws(() => selectAnalysisVersion([version(37, 5)], 4, 37), /不属于当前视频/);
});

test("指定版本不在当前视频列表中时显示明确错误，不读取最新正文", async context => {
  let detailReads = 0;
  context.mock.method(referenceApi, "get", async id => ({ id }));
  context.mock.method(referenceApi, "analyses", async () => ({ versions: [version(50)], latestTask: null }));
  context.mock.method(referenceApi, "analysis", async id => { detailReads++; return detail(id); });
  const scope = effectScope(); context.after(() => scope.stop());
  const state = scope.run(() => useAnalysisReport(ref(4), ref("37")));
  await settle();
  assert.match(state.error.value, /不属于当前视频/);
  assert.equal(state.row.value, null);
  assert.equal(detailReads, 0);
});

test("正文返回错误视频或错误版本时拒绝展示", async context => {
  context.mock.method(referenceApi, "get", async id => ({ id }));
  context.mock.method(referenceApi, "analyses", async () => ({ versions: [version(37)], latestTask: null }));
  context.mock.method(referenceApi, "analysis", async id => detail(id, 5));
  const scope = effectScope(); context.after(() => scope.stop());
  const state = scope.run(() => useAnalysisReport(ref(4), ref("37")));
  await settle();
  assert.match(state.error.value, /不匹配/);
  assert.equal(state.report.value, null);
  context.mock.method(referenceApi, "analysis", async () => detail(50));
  await state.load();
  assert.match(state.error.value, /不匹配/);
  assert.equal(state.row.value, null);
});

test("切换版本参数后旧正文迟到不会覆盖新选择", async context => {
  let finishOld;
  context.mock.method(referenceApi, "get", async id => ({ id }));
  context.mock.method(referenceApi, "analyses", async () => ({ versions: [version(50), version(37)], latestTask: null }));
  context.mock.method(referenceApi, "analysis", async id => id === 37 ? new Promise(resolve => { finishOld = resolve; }) : detail(id));
  const scope = effectScope(); context.after(() => scope.stop());
  const selected = ref("37");
  const state = scope.run(() => useAnalysisReport(ref(4), selected));
  await settle(); selected.value = "50"; await settle();
  assert.equal(state.row.value.id, 50);
  finishOld(detail(37)); await settle();
  assert.equal(state.row.value.id, 50);
  assert.equal(state.report.value.coverage, "版本50");
});

test("切换视频和卸载都会使未完成的读取失效", async context => {
  const pending = new Map(); const readDetails = [];
  context.mock.method(referenceApi, "get", async id => new Promise(resolve => { pending.set(id, resolve); }));
  context.mock.method(referenceApi, "analyses", async id => ({ versions: [version(id * 10, id)], latestTask: null }));
  context.mock.method(referenceApi, "analysis", async id => { readDetails.push(id); return detail(id, id / 10); });
  const scope = effectScope(); context.after(() => scope.stop());
  const videoId = ref(4);
  const state = scope.run(() => useAnalysisReport(videoId, ref(undefined)));
  videoId.value = 5;
  pending.get(5)({ id: 5 }); await settle();
  pending.get(4)({ id: 4 }); await settle();
  assert.equal(state.row.value.id, 50);
  assert.deepEqual(readDetails, [50]);
  videoId.value = 6;
  scope.stop(); pending.get(6)({ id: 6 }); await settle();
  assert.equal(state.row.value, null);
  assert.deepEqual(readDetails, [50]);
});

test("轮询保留明确版本，编辑保存 load(newVersionId) 后继续保留新版本", async context => {
  const timers = new Map(); let timerId = 0; const detailReads = [];
  const originalSetTimeout = globalThis.setTimeout; const originalClearTimeout = globalThis.clearTimeout;
  context.mock.method(globalThis, "setTimeout", (callback, ms, ...args) => {
    if (ms === 2500) { const id = ++timerId; timers.set(id, callback); return id; }
    return originalSetTimeout(callback, ms, ...args);
  });
  context.mock.method(globalThis, "clearTimeout", id => { if (timers.has(id)) timers.delete(id); else originalClearTimeout(id); });
  context.mock.method(referenceApi, "get", async id => ({ id }));
  context.mock.method(referenceApi, "analyses", async () => ({ versions: [version(50), version(37)], latestTask: { status: "RUNNING" } }));
  context.mock.method(referenceApi, "analysis", async id => { detailReads.push(id); return detail(id); });
  const scope = effectScope(); context.after(() => scope.stop());
  const state = scope.run(() => useAnalysisReport(ref(4), ref("37")));
  await settle();
  const poll = [...timers.values()][0]; poll(); await settle();
  assert.deepEqual(detailReads, [37, 37]);
  await state.load(50);
  const next = [...timers.values()][0]; next(); await settle();
  assert.equal(state.row.value.id, 50);
  assert.deepEqual(detailReads, [37, 37, 50, 50]);
});

test("删除当前版本后显式加载最新剩余版本，最后一版删除后清空正文", async context => {
  let remaining = [version(50), version(37)];
  context.mock.method(referenceApi, "get", async id => ({ id }));
  context.mock.method(referenceApi, "analyses", async () => ({ versions: remaining, latestTask: null }));
  context.mock.method(referenceApi, "analysis", async id => detail(id));
  const scope = effectScope(); context.after(() => scope.stop());
  const state = scope.run(() => useAnalysisReport(ref(4), ref("50")));
  await settle(); assert.equal(state.row.value.id, 50);
  remaining = [version(37)]; await state.loadLatest();
  assert.equal(state.row.value.id, 37); assert.equal(state.error.value, null);
  remaining = []; await state.loadLatest();
  assert.equal(state.row.value, null); assert.equal(state.report.value, null); assert.equal(state.error.value, null);
});

test("删除后刷新期间切换账号立即清空报告，旧正文迟到不能覆盖新账号", async context => {
  const identity = ref(1); let delayOld = false; let finishOld;
  context.mock.method(referenceApi, "get", async id => ({ id, title: `账号${identity.value}的视频` }));
  context.mock.method(referenceApi, "analyses", async () => ({ versions: [version(identity.value === 1 ? 50 : 37)], latestTask: null }));
  context.mock.method(referenceApi, "analysis", async id => delayOld && id === 50
    ? new Promise(resolve => { finishOld = resolve; }) : detail(id));
  const scope = effectScope(); context.after(() => scope.stop());
  const state = scope.run(() => useAnalysisReport(ref(4), ref(undefined), identity));
  await settle(); assert.equal(state.row.value.id, 50);
  delayOld = true; const pending = state.loadLatest(); await settle();
  identity.value = 2;
  assert.equal(state.video.value, null); assert.equal(state.row.value, null); assert.equal(state.report.value, null);
  await settle(); assert.equal(state.row.value.id, 37);
  finishOld(detail(50)); await pending; await settle();
  assert.equal(state.row.value.id, 37); assert.equal(state.video.value.title, "账号2的视频");
  assert.equal(state.report.value.coverage, "版本37"); assert.equal(state.error.value, null);
});

for (const change of ["账号", "路径", "保持当前页面"]) {
  test(`删除后目录刷新失败：${change}时仅当前上下文收到错误提示`, async context => {
    const { default: ReportPage } = await server.ssrLoadModule("/src/pages/references/AnalysisReportPage.vue");
    const { useSession } = await server.ssrLoadModule("/src/stores/session.ts");
    const { useLibrary } = await server.ssrLoadModule("/src/stores/library.ts");
    const { useToast } = await server.ssrLoadModule("/src/stores/toast.ts");
    const pinia = createPinia();
    const session = useSession(pinia); session.profile = { id: 1 };
    const toast = useToast(pinia); const library = useLibrary(pinia);
    let remaining = [version(50), version(37)]; let failRefresh;
    context.mock.method(referenceApi, "get", async id => ({ id, title: "异步删除报告", mediaUrl: null, creatorId: null }));
    context.mock.method(referenceApi, "analyses", async () => ({ versions: remaining, latestTask: null }));
    context.mock.method(referenceApi, "analysis", async id => detail(id));
    context.mock.method(referenceApi, "deleteAnalysis", async id => { remaining = remaining.filter(row => row.id !== id); });
    context.mock.method(library, "refresh", () => new Promise((_, reject) => { failRefresh = reject; }));
    const router = createRouter({ history: createMemoryHistory(), routes: [
      { path: "/references/:videoId/analysis", component: { render: () => null } },
      { path: "/references/:videoId", component: { render: () => null } },
      { path: "/:pathMatch(.*)*", component: { render: () => null } },
    ] });
    await router.push("/references/4/analysis?version=50");
    const view = await mountComponent(context, ReportPage, {}, { plugins: [pinia, router] });
    const button = label => view.nodes().find(node => node.tag === "button" && textOf(node) === label);
    await settle();
    await click(button("删除当前版本")); await click(button("确认删除"));
    for (let tick = 0; tick < 6 && !failRefresh; tick++) await settle();
    assert.equal(typeof failRefresh, "function");
    assert.equal(router.currentRoute.value.query.version, undefined);
    if (change === "账号") session.profile = { id: 2 };
    if (change === "路径") await router.push("/references/4");
    await settle(); failRefresh(new Error("目录加载中断")); await settle();
    const errors = toast.items.filter(item => item.kind === "error").map(item => item.text);
    assert.deepEqual(errors, change === "保持当前页面" ? ["报告已删除，刷新失败：目录加载中断"] : []);
  });
}

test("分析报告刷新短暂断线保留已读正文并后台恢复，不把未知结果当空报告", async context => {
  context.mock.timers.enable({ apis: ["setTimeout"] });
  let offline = false;
  context.mock.method(referenceApi, "get", async id => { if (offline) throw new ApiError("NETWORK", "断线", 0, null, ""); return { id }; });
  context.mock.method(referenceApi, "analyses", async () => ({ versions: [version(37)], latestTask: null }));
  context.mock.method(referenceApi, "analysis", async id => detail(id));
  const scope = effectScope(); context.after(() => scope.stop());
  const state = scope.run(() => useAnalysisReport(ref(4), ref("37"))); await settle();
  assert.equal(state.row.value.id, 37);
  offline = true; await state.load();
  assert.equal(state.row.value.id, 37); assert.equal(state.report.value.coverage, "版本37");
  assert.equal(state.error.value, null); assert.match(state.connectionMessage.value, /已显示的报告保留/);
  offline = false; context.mock.timers.tick(2500); await settle();
  assert.equal(state.connectionMessage.value, null); assert.equal(state.row.value.id, 37);
});
