import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { effectScope, nextTick, ref } from "vue";
import { createServer } from "vite";

const root = resolve(import.meta.dirname, "..");
const server = await createServer({ root, configFile: false, appType: "custom", logLevel: "silent",
  resolve: { alias: { "@": resolve(root, "src") } }, server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true } });
after(() => server.close());
const { useWorkbenchDraft } = await server.ssrLoadModule("/src/composables/use-workbench-draft.ts");
const storage = new Map();
const originalStorage = Object.getOwnPropertyDescriptor(globalThis, "localStorage");
let unavailable = false;
Object.defineProperty(globalThis, "localStorage", { configurable: true, value: {
  getItem(key) { if (unavailable) throw new Error("storage unavailable"); return storage.get(key) ?? null; },
  setItem(key, value) { if (unavailable) throw new Error("storage unavailable"); storage.set(key, value); },
} });
after(() => { if (originalStorage) Object.defineProperty(globalThis, "localStorage", originalStorage); else delete globalThis.localStorage; });
const settle = async () => { await nextTick(); await new Promise(resolve => setImmediate(resolve)); };
const key = (user, project = null) => `vimix.workbench.draft.v1.${user}.${project === null ? "new" : `project.${project}`}`;
let nextUser = 1000;
function setup(context, { userId = ref(nextUser++), projectId = ref(null), project = ref(null), save = async () => {}, hook = useWorkbenchDraft } = {}) {
  const scope = effectScope();
  const state = scope.run(() => hook({ userId, projectId, project, saveProjectDraft: save }));
  context.after(() => scope.stop());
  return { ...state, scope, userId, projectId, project };
}

test("新建页切走再返回、组件重建后恢复未发送内容", context => {
  const userId = ref(nextUser++);
  const first = setup(context, { userId });
  first.text.value = "  保留换行\n以及两侧空格  ";
  first.scope.stop();
  const next = setup(context, { userId });
  assert.equal(next.text.value, "  保留换行\n以及两侧空格  ");
  assert.equal(storage.get(key(userId.value)), next.text.value);
});

test("首次资料尚未加载时输入，身份确定后保留且不写共享草稿", context => {
  const userId = ref(null);
  const state = setup(context, { userId });
  const before = new Set(storage.keys());
  state.text.value = "资料返回前已输入";
  assert.deepEqual(new Set(storage.keys()), before);
  userId.value = nextUser++;
  assert.equal(state.text.value, "资料返回前已输入");
  assert.equal(storage.get(key(userId.value)), state.text.value);
});

test("从持久化原始文本恢复；空字符串阻止服务器旧草稿重新填入", context => {
  const userId = ref(nextUser++);
  const projectId = ref(12);
  storage.set(key(userId.value, 12), "");
  const state = setup(context, { userId, projectId, project: ref({ id: 12, draftText: "服务端旧内容" }) });
  assert.equal(state.text.value, "");
  const otherUser = ref(nextUser++);
  storage.set(key(otherUser.value), "磁盘中已有草稿\n无需 JSON");
  assert.equal(setup(context, { userId: otherUser }).text.value, "磁盘中已有草稿\n无需 JSON");
});

test("不同项目分别恢复，切换时立即同步原项目且不写入新项目", async context => {
  const calls = [];
  const state = setup(context, { projectId: ref(21), save: async (...args) => { calls.push(args); } });
  state.text.value = "项目 21";
  state.projectId.value = 22;
  assert.equal(state.text.value, "");
  await settle();
  assert.deepEqual(calls, [[21, "项目 21"]]);
  state.text.value = "项目 22";
  state.projectId.value = 21;
  assert.equal(state.text.value, "项目 21");
  await settle();
  assert.deepEqual(calls, [[21, "项目 21"], [22, "项目 22"]]);
});

test("退出或切换账号清空显示并取消旧账号待同步请求，重新登录恢复自己的草稿", async context => {
  const calls = [];
  const state = setup(context, { projectId: ref(30), save: async (...args) => { calls.push(args); } });
  const firstUser = state.userId.value;
  state.text.value = "账号甲的文字";
  state.userId.value = null;
  assert.equal(state.text.value, "");
  state.userId.value = nextUser++;
  assert.equal(state.text.value, "");
  state.text.value = "账号乙的文字";
  state.userId.value = firstUser;
  assert.equal(state.text.value, "账号甲的文字");
  await settle();
  assert.deepEqual(calls, []);
});

test("只有匹配项目才能采用服务器草稿，且迟到或重复刷新不能覆盖用户输入", context => {
  const state = setup(context, { projectId: ref(41), project: ref({ id: 40, draftText: "别的项目" }) });
  assert.equal(state.text.value, "");
  state.project.value = { id: 41, draftText: "正确项目" };
  assert.equal(state.text.value, "正确项目");
  state.project.value = { id: 41, draftText: "后续刷新" };
  assert.equal(state.text.value, "正确项目");
  state.projectId.value = 42;
  state.text.value = "已自己编辑";
  state.project.value = { id: 42, draftText: "迟到响应" };
  assert.equal(state.text.value, "已自己编辑");
  state.text.value = "";
  state.project.value = { id: 42, draftText: "又一次旧响应" };
  assert.equal(state.text.value, "");
});

test("远程同步失败保留本地草稿并暴露错误，返回页面仍能恢复", async context => {
  context.mock.timers.enable({ apis: ["setTimeout"] });
  const state = setup(context, { projectId: ref(50), save: async () => { throw new Error("同步失败"); } });
  state.text.value = "网络失败也保留";
  context.mock.timers.tick(800);
  await settle();
  assert.equal(state.syncError.value, "同步失败");
  assert.equal(state.text.value, "网络失败也保留");
  state.scope.stop();
  assert.equal(setup(context, { userId: state.userId, projectId: ref(50) }).text.value, "网络失败也保留");
});

test("输入立即保留、远程保存等待 800ms；卸载可提前同步最后一版", async context => {
  context.mock.timers.enable({ apis: ["setTimeout"] });
  const calls = [];
  const state = setup(context, { projectId: ref(60), save: async (...args) => { calls.push(args); } });
  state.text.value = "首版";
  context.mock.timers.tick(600);
  state.text.value = "最终版";
  context.mock.timers.tick(799);
  await settle();
  assert.deepEqual(calls, []);
  assert.equal(storage.get(key(state.userId.value, 60)), "最终版");
  state.scope.stop();
  await settle();
  assert.deepEqual(calls, [[60, "最终版"]]);
});

test("提交失败不调用 complete，原始空白与内容均保留；成功才清理相应草稿", async context => {
  const state = setup(context);
  state.text.value = "  待发送原文  ";
  const snapshot = state.capture();
  assert.equal(snapshot.text, "  待发送原文  ");
  assert.equal(state.text.value, snapshot.text);
  state.complete(snapshot);
  assert.equal(state.text.value, "");
  assert.equal(storage.get(key(state.userId.value)), "");
  await settle();
});

test("发送期间继续编辑，成功返回不能清空新输入", context => {
  const state = setup(context);
  state.text.value = "已提交消息";
  const snapshot = state.capture();
  state.text.value = "接下来还想说";
  state.complete(snapshot);
  assert.equal(state.text.value, "接下来还想说");
  assert.equal(storage.get(key(state.userId.value)), "接下来还想说");
});

test("旧组件卸载后继续编辑，旧发送成功不能清除新组件保存的草稿", context => {
  const first = setup(context);
  first.text.value = "发出的消息";
  const snapshot = first.capture();
  first.scope.stop();
  const next = setup(context, { userId: first.userId });
  next.text.value = "新组件继续编辑";
  first.complete(snapshot);
  assert.equal(next.text.value, "新组件继续编辑");
  assert.equal(storage.get(key(first.userId.value)), "新组件继续编辑");
});

test("切换账号后旧项目对象不能用于恢复新账号草稿", context => {
  const state = setup(context, { projectId: ref(70), project: ref({ id: 70, draftText: "甲账号的服务端草稿" }) });
  assert.equal(state.text.value, "甲账号的服务端草稿");
  state.userId.value = null;
  state.userId.value = nextUser++;
  assert.equal(state.text.value, "");
  state.project.value = { id: 70, draftText: "乙账号的新响应" };
  assert.equal(state.text.value, "乙账号的新响应");
});

test("导航后发送成功仅清理原新建草稿，当前项目内容保持", context => {
  const state = setup(context);
  state.text.value = "新建页消息";
  const snapshot = state.capture();
  state.projectId.value = 71;
  state.text.value = "项目 71 的新输入";
  state.complete(snapshot);
  assert.equal(storage.get(key(state.userId.value)), "");
  assert.equal(state.text.value, "项目 71 的新输入");
});

test("旧保存尚未完成时发送成功，清空排在旧保存之后以免已发送文字重新出现", async context => {
  context.mock.timers.enable({ apis: ["setTimeout"] });
  let finish;
  const calls = [];
  const state = setup(context, { projectId: ref(80), save: async (id, text) => {
    calls.push([id, text]);
    if (calls.length === 1) await new Promise(resolve => { finish = resolve; });
  } });
  state.text.value = "发送的文字";
  context.mock.timers.tick(800);
  await settle();
  const snapshot = state.capture();
  state.complete(snapshot);
  await settle();
  assert.deepEqual(calls, [[80, "发送的文字"]]);
  finish();
  await settle();
  assert.deepEqual(calls, [[80, "发送的文字"], [80, ""]]);
});

test("在排队期间切换账号，旧保存和发送后的清理不能使用新身份请求", async context => {
  context.mock.timers.enable({ apis: ["setTimeout"] });
  let finish;
  const calls = [];
  const state = setup(context, { projectId: ref(90), save: async (_id, text) => {
    calls.push(text);
    await new Promise(resolve => { finish = resolve; });
  } });
  state.text.value = "旧账号";
  context.mock.timers.tick(800);
  await settle();
  const snapshot = state.capture();
  state.complete(snapshot);
  state.userId.value = nextUser++;
  finish();
  await settle();
  assert.deepEqual(calls, ["旧账号"]);
  assert.equal(state.text.value, "");
});

test("选择资料创建项目后迁移并同步当前文字；发送期间的新文字同样带入项目", async context => {
  const calls = [];
  const state = setup(context, { save: async (...args) => { calls.push(args); } });
  state.text.value = "上传素材前的文字";
  state.moveToProject(101);
  assert.equal(storage.get(key(state.userId.value)), "");
  const moved = setup(context, { userId: state.userId, projectId: ref(101) });
  assert.equal(moved.text.value, "上传素材前的文字");
  await settle();
  assert.deepEqual(calls, [[101, "上传素材前的文字"]]);
  state.text.value = "已发送";
  const snapshot = state.capture();
  state.text.value = "发送期间的新文字";
  state.complete(snapshot);
  state.moveToProject(102);
  assert.equal(setup(context, { userId: state.userId, projectId: ref(102) }).text.value, "发送期间的新文字");
});

test("旧组件卸载后不能迁移并清除新组件的输入", context => {
  const old = setup(context);
  old.text.value = "旧文字";
  old.scope.stop();
  const current = setup(context, { userId: old.userId });
  current.text.value = "新文字";
  old.moveToProject(103);
  assert.equal(storage.get(key(old.userId.value)), "新文字");
  assert.equal(storage.get(key(old.userId.value, 103)), undefined);
});

test("恢复不同于服务器的本地草稿会重试同步，同值在途请求不会重复", async context => {
  context.mock.timers.enable({ apis: ["setTimeout"] });
  const userId = ref(nextUser++);
  const project = ref({ id: 104, draftText: "旧服务器文字" });
  storage.set(key(userId.value, 104), "上次断网的本地草稿");
  let finish;
  let calls = 0;
  const save = async () => { calls++; await new Promise(resolve => { finish = resolve; }); throw new Error("仍离线"); };
  const first = setup(context, { userId, projectId: ref(104), project, save });
  context.mock.timers.tick(800);
  await settle();
  const again = setup(context, { userId, projectId: ref(104), project, save });
  context.mock.timers.tick(800);
  await settle();
  assert.equal(calls, 1);
  finish();
  await settle();
  assert.equal(again.syncError.value, "仍离线");
  first.scope.stop(); again.scope.stop();
  const retried = setup(context, { userId, projectId: ref(104), project, save: async () => { calls++; } });
  assert.equal(retried.text.value, "上次断网的本地草稿");
  await settle();
  context.mock.timers.tick(799);
  await settle();
  assert.equal(calls, 1);
  context.mock.timers.tick(1);
  await settle();
  assert.equal(calls, 2);
});

test("本机存储不可用时仍在内存保留并跨组件恢复", context => {
  unavailable = true;
  try {
    const state = setup(context);
    state.text.value = "不丢失当前草稿";
    state.scope.stop();
    assert.equal(setup(context, { userId: state.userId }).text.value, "不丢失当前草稿");
  } finally { unavailable = false; }
});
