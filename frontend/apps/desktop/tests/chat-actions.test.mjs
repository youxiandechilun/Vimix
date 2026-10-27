import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { ref } from "vue";
import { createServer } from "vite";
import { createPinia } from "pinia";
import { mountComposableHost } from "./helpers/composable-host.mjs";

const root = resolve(import.meta.dirname, "..");
const server = await createServer({ root, configFile: false, appType: "custom", logLevel: "silent",
  resolve: { alias: { "@": resolve(root, "src") } }, server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true } });
after(() => server.close());
const { useChatActions } = await server.ssrLoadModule("/src/composables/use-chat-actions.ts");
const { workbenchApi, creatorApi } = await server.ssrLoadModule("/src/api/modules.ts");
const { ApiError } = await server.ssrLoadModule("/src/api/http.ts");
const { useLibrary } = await server.ssrLoadModule("/src/stores/library.ts");
let nextOwner = 700;
function setup(context) {
  const saved = new Map([["vimix.token", "test-token"]]);
  const previous = Object.getOwnPropertyDescriptor(globalThis, "localStorage");
  Object.defineProperty(globalThis, "localStorage", { configurable: true, value: {
    getItem: key => saved.get(key) ?? null, setItem: (key, value) => saved.set(key, value), removeItem: key => saved.delete(key),
  } });
  context.after(() => { if (previous) Object.defineProperty(globalThis, "localStorage", previous); else delete globalThis.localStorage; });
  const ownerId = ref(nextOwner++); const routePath = ref("/workbench/12"); const currentProjectId = ref(12);
  const navigations = []; const notices = []; let refreshes = 0;
  const options = { ownerId, routePath, currentProjectId, refresh: async () => { refreshes++; },
    navigate: async path => { navigations.push(path); }, notify: (...args) => notices.push(args) };
  const host = mountComposableHost(context, () => useChatActions(options));
  return { ...host.state, host, options, ownerId, routePath, currentProjectId, navigations, notices, saved, refreshes: () => refreshes };
}

test("归档当前聊天只提交一次，成功刷新并返回新建页，原未发送草稿保留", async context => {
  let release; const calls = [];
  context.mock.method(workbenchApi, "archive", async (...args) => { calls.push(args); await new Promise(resolve => { release = resolve; }); return { id: 12, archived: true }; });
  const state = setup(context);
  const draftKey = `vimix.workbench.draft.v1.${state.ownerId.value}.project.12`;
  state.saved.set(draftKey, "尚未发送的文字");
  const request = state.archive(12);
  await state.archive(12); await state.fork(12);
  assert.deepEqual(calls, [[12, true]]);
  assert.deepEqual(state.busyIds.value, [12]);
  release(); await request;
  assert.deepEqual(state.navigations, ["/workbench/new"]);
  assert.equal(state.refreshes(), 1);
  assert.equal(state.saved.get(draftKey), "尚未发送的文字");
  assert.deepEqual(state.busyIds.value, []);
});

test("归档失败保留聊天和当前位置，非当前聊天归档不切页", async context => {
  context.mock.method(workbenchApi, "archive", async () => { throw new ApiError("ACTIVE_CHAT", "请等待当前对话结束", 409, null, ""); });
  const state = setup(context);
  await state.archive(12);
  assert.equal(state.refreshes(), 0);
  assert.deepEqual(state.navigations, []);
  assert.deepEqual(state.notices[0], ["请等待当前对话结束", true]);
  workbenchApi.archive = async id => ({ id, archived: true });
  await state.archive(15);
  assert.equal(state.refreshes(), 1);
  assert.deepEqual(state.navigations, []);
});

test("分叉未知响应保留 UUID，组件重建后重试同请求，成功后下一次分叉才换 UUID", async context => {
  const keys = [];
  context.mock.method(workbenchApi, "fork", async (id, key) => { keys.push(key); throw new ApiError("NETWORK", "网络中断", 0, null, ""); });
  const state = setup(context);
  await state.fork(12);
  assert.match(keys[0], /^[0-9a-f-]{36}$/);
  assert.match(state.notices[0][0], /不会重复创建/);
  state.host.unmount();
  const retry = mountComposableHost(context, () => useChatActions(state.options)).state;
  workbenchApi.fork = async (id, key) => { keys.push(key); return { id: 99 }; };
  await retry.fork(12);
  assert.equal(keys[1], keys[0]);
  assert.deepEqual(state.navigations, ["/workbench/99"]);
  await retry.fork(12);
  assert.notEqual(keys[2], keys[0]);
});

for (const transition of ["路由切换", "账号切换", "卸载"]) test(`分叉期间${transition}，晚到结果不导航或提示`, async context => {
  let release;
  context.mock.method(workbenchApi, "fork", async () => { await new Promise(resolve => { release = resolve; }); return { id: 99 }; });
  const state = setup(context); const request = state.fork(12);
  if (transition === "路由切换") state.routePath.value = "/settings/general";
  else if (transition === "账号切换") state.ownerId.value++;
  else state.host.unmount();
  release(); await request;
  assert.deepEqual(state.navigations, []);
  assert.deepEqual(state.notices, []);
  assert.equal(state.refreshes(), transition === "路由切换" ? 1 : 0);
});

test("分叉成功但列表刷新失败仍打开已创建对话，不把成功伪装成可重新创建", async context => {
  context.mock.method(workbenchApi, "fork", async () => ({ id: 99 }));
  const state = setup(context);
  state.options.refresh = async () => { throw new Error("列表读取失败"); };
  await state.fork(12);
  assert.deepEqual(state.navigations, ["/workbench/99"]);
  assert.match(state.notices[0][0], /操作已完成/);
});

test("已分叉但导航被阻止时保留请求 UUID，下次重试打开同一对话", async context => {
  const keys = [];
  context.mock.method(workbenchApi, "fork", async (_id, key) => { keys.push(key); return { id: 99 }; });
  const state = setup(context);
  state.options.navigate = async () => ({ type: "aborted" });
  await state.fork(12);
  assert.match(state.notices[0][0], /操作已完成，页面未切换/);
  state.options.navigate = async path => { state.navigations.push(path); };
  await state.fork(12);
  assert.equal(keys[0], keys[1]);
  assert.deepEqual(state.navigations, ["/workbench/99"]);
});

test("导航等待期间切换账号，成功操作不向新账号发送提示", async context => {
  let release;
  context.mock.method(workbenchApi, "fork", async () => ({ id: 99 }));
  const state = setup(context);
  state.options.navigate = async () => { await new Promise(resolve => { release = resolve; }); };
  const request = state.fork(12);
  await new Promise(resolve => setImmediate(resolve));
  state.ownerId.value++;
  release(); await request;
  assert.deepEqual(state.notices, []);
});

test("聊天与创作空间独立刷新，只接受最新请求且令牌切换后不写回旧账号两类项目", async context => {
  const state = setup(context); const resolvers = { workbench: [], studio: [] };
  context.mock.method(creatorApi, "list", async () => []);
  context.mock.method(workbenchApi, "projects", async workspace => new Promise(resolve => resolvers[workspace === "STUDIO" ? "studio" : "workbench"].push(resolve)));
  const library = useLibrary(createPinia());
  const first = library.refresh(); const second = library.refresh();
  resolvers.workbench[1]([{ id: 2, workspace: "WORKBENCH" }, { id: 20, workspace: "STUDIO" }]);
  resolvers.studio[1]([{ id: 20, workspace: "STUDIO" }, { id: 2, workspace: "WORKBENCH" }]); await second;
  resolvers.workbench[0]([{ id: 1 }]); resolvers.studio[0]([{ id: 10 }]); await first;
  assert.deepEqual(library.projects.map(project => project.id), [2]);
  assert.deepEqual(library.studioProjects.map(project => project.id), [20]);
  assert.equal(library.projects[0].id, 2);
  const third = library.refresh();
  state.saved.set("vimix.token", "new-account-token");
  resolvers.workbench[2]([{ id: 3 }]); resolvers.studio[2]([{ id: 30 }]); await third;
  assert.equal(library.projects[0].id, 2);
  assert.equal(library.studioProjects[0].id, 20);
});
