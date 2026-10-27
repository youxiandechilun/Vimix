import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { ref } from "vue";
import { createPinia, setActivePinia } from "pinia";
import { componentServer, mountComponent, click, textOf, settle } from "./helpers/component-host.mjs";
import { mountComposableHost } from "./helpers/composable-host.mjs";

const server = await componentServer(resolve(import.meta.dirname, ".."));
after(() => server.close());
const { default: ArchivedChatsSection } = await server.ssrLoadModule("/src/components/settings/ArchivedChatsSection.vue");
const { useArchivedChats } = await server.ssrLoadModule("/src/composables/use-archived-chats.ts");
const { workbenchApi, creatorApi } = await server.ssrLoadModule("/src/api/modules.ts");
const { useSession } = await server.ssrLoadModule("/src/stores/session.ts");
const { useLibrary } = await server.ssrLoadModule("/src/stores/library.ts");
const row = (id = 1) => ({ id, title: `已归档对话${id}`, creatorId: 2, mode: "SAME_STYLE", updatedAt: "2026-10-25T03:00:00Z", archivedAt: "2026-10-25T04:00:00Z" });
const result = (list, total = list.length, page = 1) => ({ list, total, page, pageSize: 20 });
const button = (view, label) => view.nodes().find(node => node.tag === "button" && textOf(node).trim() === label);

function storage(context) {
  const previous = Object.getOwnPropertyDescriptor(globalThis, "localStorage");
  const saved = new Map([["vimix.token", "archive-test"]]);
  Object.defineProperty(globalThis, "localStorage", { configurable: true, value: { getItem: key => saved.get(key) ?? null,
    setItem: (key, value) => saved.set(key, value), removeItem: key => saved.delete(key) } });
  context.after(() => { if (previous) Object.defineProperty(globalThis, "localStorage", previous); else delete globalThis.localStorage; });
  return saved;
}

async function mount(context) {
  storage(context);
  const pinia = createPinia(); setActivePinia(pinia);
  useSession(pinia).profile = { id: 91 };
  useLibrary(pinia).creators = [{ id: 2, nickname: "示例博主" }];
  return mountComponent(context, ArchivedChatsSection, {}, { plugins: [pinia] });
}

test("已归档聊天读取真实组件列表，恢复失败保留条目，重试成功刷新侧栏并留在设置", async context => {
  let restored = false; let shouldFail = true; let archiveCalls = 0; let listRefreshes = 0; let studioRefreshes = 0;
  context.mock.method(workbenchApi, "archived", async () => result(restored ? [] : [row()]));
  context.mock.method(workbenchApi, "archive", async (id, archived) => {
    archiveCalls++; assert.equal(id, 1); assert.equal(archived, false);
    if (shouldFail) throw new Error("暂时无法恢复"); restored = true; return { id, archived: false, archivedAt: null };
  });
  context.mock.method(creatorApi, "list", async () => [{ id: 2, nickname: "示例博主" }]);
  context.mock.method(workbenchApi, "projects", async workspace => { if (workspace === "STUDIO") { studioRefreshes++; return []; } listRefreshes++; return [{ id: 1, title: "已恢复", workspace: "WORKBENCH" }]; });
  const view = await mount(context);
  assert.match(textOf(view.host), /已归档对话1/);
  assert.match(textOf(view.host), /示例博主/);
  await click(button(view, "恢复"));
  assert.match(textOf(view.host), /已归档对话1/);
  assert.equal(listRefreshes, 0);
  shouldFail = false;
  await click(button(view, "恢复"));
  assert.match(textOf(view.host), /暂无已归档聊天/);
  assert.equal(listRefreshes, 1);
  assert.equal(studioRefreshes, 1);
  assert.equal(archiveCalls, 2);
  assert.ok(view.nodes().some(node => node.tag === "h2" && textOf(node) === "已归档聊天"));
});

test("读取失败显示重试，重试后展示分页并通过下一页查询", async context => {
  const queries = []; let failed = true;
  context.mock.method(workbenchApi, "archived", async (page, size) => {
    queries.push([page, size]); if (failed) throw new Error("列表读取失败"); return result([row(page)], 21, page);
  });
  const view = await mount(context);
  assert.match(textOf(view.host), /列表读取失败/);
  assert.ok(button(view, "重试"));
  assert.doesNotMatch(textOf(view.host), /暂无已归档聊天/);
  failed = false;
  await click(button(view, "重试"));
  assert.match(textOf(view.host), /共 21 条/);
  await click(button(view, "下一页"));
  assert.deepEqual(queries, [[1, 20], [1, 20], [2, 20]]);
  assert.match(textOf(view.host), /已归档对话2/);
});

test("恢复进行中按钮禁用，重复点击仅发送一次", async context => {
  let release; let calls = 0;
  context.mock.method(workbenchApi, "archived", async () => result([row()]));
  context.mock.method(workbenchApi, "archive", async id => { calls++; await new Promise(resolve => { release = resolve; }); return { id, archived: false }; });
  context.mock.method(creatorApi, "list", async () => []);
  context.mock.method(workbenchApi, "projects", async () => []);
  const view = await mount(context);
  const first = click(button(view, "恢复")); await settle();
  const restoring = button(view, "恢复中…");
  assert.ok(restoring); assert.equal(restoring.props.disabled, true);
  assert.equal(await click(restoring), false);
  release(); await first; await settle();
  assert.equal(calls, 1);
});

function setup(context, pageSize = ref(20), cached = false) {
  const saved = storage(context); const ownerId = ref(70); const notices = []; let refreshes = 0;
  const host = mountComposableHost(context, () => useArchivedChats({ ownerId, pageSize,
    refreshLibrary: async () => { refreshes++; }, notify: (...args) => notices.push(args) }), cached);
  return { ...host.state, host, ownerId, saved, notices, refreshes: () => refreshes };
}

test("账号切换取消旧列表读取，晚到旧响应不能覆盖新列表", async context => {
  const resolvers = []; const signals = [];
  context.mock.method(workbenchApi, "archived", async (_page, _size, signal) => { signals.push(signal); return new Promise(resolve => resolvers.push(resolve)); });
  const state = setup(context);
  state.ownerId.value = 71;
  assert.equal(signals[0].aborted, true);
  resolvers[1](result([row(2)])); await settle();
  resolvers[0](result([row(1)])); await settle();
  assert.deepEqual(state.chats.value.map(chat => chat.id), [2]);
});

test("恢复期间切换账号，晚到结果不刷新新账号或提示", async context => {
  let release;
  context.mock.method(workbenchApi, "archived", async () => result([row()]));
  context.mock.method(workbenchApi, "archive", async id => { await new Promise(resolve => { release = resolve; }); return { id, archived: false }; });
  const state = setup(context); await settle();
  const request = state.restore(row()); state.ownerId.value = 71;
  release(); await request;
  assert.equal(state.refreshes(), 0);
  assert.deepEqual(state.notices, []);
});

test("缓存分区离开取消查询，重新进入静默刷新", async context => {
  let calls = 0;
  context.mock.method(workbenchApi, "archived", async () => { calls++; return result([row(calls)]); });
  const state = setup(context, ref(20), true); await settle();
  assert.equal(calls, 1);
  await state.host.deactivate(); await state.host.activate(); await settle();
  assert.equal(calls, 2);
  assert.equal(state.chats.value[0].id, 2);
});

test("恢复最后一页唯一聊天后退回有效页，不显示空白越界页", async context => {
  let restored = false; const queries = [];
  context.mock.method(workbenchApi, "archived", async page => { queries.push(page); return result([row(page)], restored ? 20 : 21, page); });
  context.mock.method(workbenchApi, "archive", async id => { restored = true; return { id, archived: false }; });
  const state = setup(context); await settle();
  state.page.value = 2; await settle();
  await state.restore(row(2)); await settle();
  assert.equal(state.page.value, 1);
  assert.deepEqual(queries, [1, 2, 2, 1]);
  assert.equal(state.chats.value[0].id, 1);
});
