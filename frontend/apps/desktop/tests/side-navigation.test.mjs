import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { createMemoryHistory, createRouter } from "vue-router";
import { createPinia, setActivePinia } from "pinia";
import { componentServer, mountComponent, click, textOf, settle, walk } from "./helpers/component-host.mjs";

const server = await componentServer(resolve(import.meta.dirname, ".."), { hoistStatic: false });
after(() => server.close());
const { default: SideNav } = await server.ssrLoadModule("/src/layouts/SideNav.vue");
const { useLibrary } = await server.ssrLoadModule("/src/stores/library.ts");
const { useSession } = await server.ssrLoadModule("/src/stores/session.ts");
const { workbenchApi, creatorApi, workApi } = await server.ssrLoadModule("/src/api/modules.ts");
const classHas = (node, name) => String(node.props.class ?? "").split(" ").includes(name);
const labeled = (view, label) => view.nodes().find(node => node.props["aria-label"] === label);
const button = (view, label) => view.nodes().find(node => node.tag === "button" && textOf(node).trim() === label);
const link = (view, label) => view.nodes().find(node => node.tag === "a" && textOf(node).trim() === label);

async function mount(context, preferences) {
  const previous = Object.getOwnPropertyDescriptor(globalThis, "localStorage");
  const saved = new Map([["vimix.token", "navigation-test"]]);
  if (preferences) saved.set("vimix.workbench.creators.91", JSON.stringify(preferences));
  Object.defineProperty(globalThis, "localStorage", { configurable: true, value: {
    getItem: key => saved.get(key) ?? null, setItem: (key, value) => saved.set(key, value), removeItem: key => saved.delete(key),
  } });
  context.after(() => { if (previous) Object.defineProperty(globalThis, "localStorage", previous); else delete globalThis.localStorage; });
  const router = createRouter({ history: createMemoryHistory(), routes: [
    ["/workbench/new", "workbench"], ["/workbench/:projectId(\\d+)", "workbench"],
    ["/tasks", "tasks"], ["/creators", "creators"], ["/references", "creators"], ["/rules", "creators"],
    ["/assets", "assets"], ["/assets/profiles", "assets"], ["/works", "works"], ["/works/recovery", "works"],
    ["/membership", "billing"], ["/credits", "billing"], ["/source-accounts", "source-accounts"], ["/settings/:section", "settings"],
  ].map(([path, nav]) => ({ path, component: { render: () => null }, meta: { nav } })) });
  await router.push("/workbench/10");
  const pinia = createPinia(); setActivePinia(pinia);
  const session = useSession(pinia); session.profile = { id: 91, nickname: "测试用户" };
  const library = useLibrary(pinia);
  library.creators = [{ id: 2, nickname: "示例博主", avatarUrl: null }, { id: 3, nickname: "另一博主", avatarUrl: null }];
  library.projects = [{ id: 10, title: "原聊天", creatorId: 2 }]; library.loaded = true;
  context.mock.method(workApi, "groups", async () => [{ sourceGroupKey: "creator:2", sourceGroupName: "示例博主作品", sourceCreatorId: 2 }]);
  const view = await mountComponent(context, SideNav, {}, { plugins: [pinia, router] });
  return { view, router, library, session, saved };
}

test("博主与会话在工作台、任务、库、设置和账号页面常驻，离开工作台不重建聊天控件", async context => {
  const { view, router } = await mount(context);
  const creators = labeled(view, "工作台博主");
  const chat = link(view, "原聊天");
  assert.ok(chat); assert.ok(classHas(chat.parent, "active"));
  for (const path of ["/tasks", "/creators", "/assets", "/works", "/membership", "/settings/account", "/source-accounts"]) {
    await router.push(path); await settle();
    assert.equal(labeled(view, "工作台博主"), creators);
    assert.equal(link(view, "原聊天"), chat);
    assert.ok(view.nodes().find(node => node.props["aria-haspopup"] === "menu"));
    assert.match(textOf(creators), /原聊天/);
  }
  await click(chat);
  assert.equal(router.currentRoute.value.path, "/workbench/10");
});

test("保留原一级分组展开交互、二级入口和设置导航结构", async context => {
  const { view, router } = await mount(context);
  await router.push("/tasks"); await settle();
  const creators = button(view, "博主库");
  assert.ok(creators); assert.equal(link(view, "我的博主"), undefined);
  await click(creators);
  assert.equal(router.currentRoute.value.path, "/tasks");
  for (const [label, path] of [["我的博主", "/creators"], ["参考视频", "/references"], ["创作规则", "/rules"]]) {
    await click(link(view, label)); assert.equal(router.currentRoute.value.path, path);
    assert.ok(classHas(link(view, label), "active"));
  }
  await click(button(view, "素材库"));
  await click(link(view, "人物与商品")); assert.equal(router.currentRoute.value.path, "/assets/profiles");
  await click(link(view, "全部素材")); assert.equal(router.currentRoute.value.path, "/assets");
  await router.push("/works"); await settle();
  assert.ok(link(view, "全部博主"));
  await click(link(view, "未归属博主")); assert.equal(router.currentRoute.value.query.group, "unassigned");
  await click(link(view, "恢复区")); assert.equal(router.currentRoute.value.path, "/works/recovery");
  await click(button(view, "会员与积分"));
  await click(link(view, "积分流水")); assert.equal(router.currentRoute.value.path, "/credits");
  await click(link(view, "会员订阅")); assert.equal(router.currentRoute.value.path, "/membership");
  await click(view.nodes().find(node => classHas(node, "me")));
  assert.equal(router.currentRoute.value.path, "/settings/account");
  const settings = labeled(view, "设置分区");
  assert.deepEqual(walk(settings).filter(node => node.tag === "a").map(textOf),
    ["账号资料", "通用", "账号安全", "生成模型", "已归档聊天"]);
  assert.ok(view.nodes().find(node => classHas(node, "settings-group")));
  await click(link(view, "已归档聊天"));
  assert.equal(router.currentRoute.value.path, "/settings/archived");
  assert.ok(link(view, "原聊天"));
});

test("跨页面保留博主收起和隐藏偏好，不要求返回工作台才能展开会话", async context => {
  const { view, router, saved } = await mount(context, { collapsed: true, hiddenCreatorIds: [3] });
  await router.push("/tasks"); await settle();
  assert.ok(labeled(view, "展开博主菜单")); assert.equal(link(view, "原聊天"), undefined);
  await click(labeled(view, "展开博主菜单"));
  assert.ok(link(view, "原聊天"));
  assert.doesNotMatch(textOf(labeled(view, "工作台博主")), /另一博主/);
  assert.deepEqual(JSON.parse(saved.get("vimix.workbench.creators.91")), { collapsed: false, hiddenCreatorIds: [3] });
  await router.push("/settings/account"); await settle();
  assert.ok(labeled(view, "收起博主菜单")); assert.ok(link(view, "原聊天"));
});

test("常驻聊天的三点菜单在任务页仍可分叉，回到聊天后可归档", async context => {
  const { view, router, library } = await mount(context);
  const calls = [];
  context.mock.method(creatorApi, "list", async () => library.creators);
  context.mock.method(workbenchApi, "projects", async () => library.projects);
  context.mock.method(workbenchApi, "fork", async id => { calls.push(["fork", id]); return { id: 11 }; });
  context.mock.method(workbenchApi, "archive", async (id, archived) => { calls.push(["archive", id, archived]); return { id, archived }; });
  await router.push("/tasks"); await settle();
  await click(view.nodes().find(node => node.props["aria-haspopup"] === "menu"));
  await click(button(view, "分叉对话")); await settle(); await settle();
  assert.equal(router.currentRoute.value.path, "/workbench/11");
  await router.push("/workbench/10"); await settle();
  await click(view.nodes().find(node => node.props["aria-haspopup"] === "menu"));
  await click(button(view, "归档")); await settle(); await settle();
  assert.equal(router.currentRoute.value.path, "/workbench/new");
  assert.deepEqual(calls, [["fork", 10], ["archive", 10, true]]);
});
