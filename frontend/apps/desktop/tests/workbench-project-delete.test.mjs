import assert from 'node:assert/strict';
import { after, test } from 'node:test';
import { resolve } from 'node:path';
import { createPinia, setActivePinia } from 'pinia';
import { createMemoryHistory, createRouter } from 'vue-router';
import { componentServer, mountComponent, click, textOf, settle } from './helpers/component-host.mjs';

const server = await componentServer(resolve(import.meta.dirname, '..'), { hoistStatic: false });
after(() => server.close());
const { default: WorkbenchPage } = await server.ssrLoadModule('/src/pages/workbench/WorkbenchPage.vue');
const { workbenchApi, creatorApi, modelApi, assetApi } = await server.ssrLoadModule('/src/api/modules.ts');
const { ApiError } = await server.ssrLoadModule('/src/api/http.ts');
const { useSession } = await server.ssrLoadModule('/src/stores/session.ts');
const { useLibrary } = await server.ssrLoadModule('/src/stores/library.ts');
const { useUi } = await server.ssrLoadModule('/src/stores/ui.ts');
const { useToast } = await server.ssrLoadModule('/src/stores/toast.ts');
const button = (view, label) => view.nodes().find(node => node.tag === 'button' && textOf(node).trim() === label);
const labeled = (view, label) => view.nodes().find(node => node.props['aria-label'] === label);
const flush = async () => { await settle(); await settle(); };
const deferred = () => { let resolve; let reject; const promise = new Promise((yes, no) => { resolve = yes; reject = no; }); return { promise, resolve, reject }; };
const detail = id => ({ project: { id, creatorId: null, mode: 'SAME_STYLE', replaceMode: 'NONE', title: `隔离项目 ${id}`,
  status: 'ACTIVE', referenceVideoId: null, ruleVersionId: null, draftText: '', textModelId: 41, reasoningEffort: null }, selections: [], latestPlan: null });
let ownerSequence = 9100;

async function mount(context, options = {}) {
  const previous = new Map(); const storage = new Map([['vimix.token', 'isolated-project-delete']]);
  for (const [key, value] of Object.entries({ localStorage: { getItem: key => storage.get(key) ?? null, setItem: (key, value) => storage.set(key, value), removeItem: key => storage.delete(key) },
    ResizeObserver: class { constructor() { globalThis.HTMLElement.prototype.scrollTo = function () {}; globalThis.HTMLElement.prototype.scrollIntoView = function () {}; } observe() {} disconnect() {} },
    cancelAnimationFrame: handle => clearImmediate(handle) })) {
    previous.set(key, Object.getOwnPropertyDescriptor(globalThis, key)); Object.defineProperty(globalThis, key, { configurable: true, writable: true, value });
  }
  context.after(() => { for (const [key, value] of previous) { if (value) Object.defineProperty(globalThis, key, value); else delete globalThis[key]; } });
  const calls = { remove: [], refresh: 0, confirm: [], send: [] }; const errors = [], successes = [];
  context.mock.method(globalThis, 'fetch', async () => { throw new Error('Unexpected external request'); });
  context.mock.method(modelApi, 'preferences', async () => [{ kind: 'TEXT', selectedModelId: 41, reasoningEffort: null,
    options: [{ id: 41, displayName: '隔离模型', priceReady: true, reasoningEfforts: [], acceptsImages: false }] }]);
  context.mock.method(creatorApi, 'list', async () => []);
  context.mock.method(workbenchApi, 'get', async id => detail(id));
  context.mock.method(workbenchApi, 'messages', async () => []);
  context.mock.method(workbenchApi, 'context', async () => null);
  context.mock.method(workbenchApi, 'draft', async () => null);
  context.mock.method(workbenchApi, 'send', async (...args) => { calls.send.push(args); return []; });
  context.mock.method(assetApi, 'list', async () => ({ list: [], total: 0 }));
  context.mock.method(workbenchApi, 'remove', async id => { calls.remove.push(id); return options.remove?.(id); });
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: '/workbench/new', component: { render: () => null } },
    { path: '/workbench/:projectId(\\d+)', component: { render: () => null } }] });
  await router.push('/workbench/8');
  const pinia = createPinia(); setActivePinia(pinia);
  const session = useSession(pinia); session.profile = { id: ++ownerSequence, nickname: '隔离用户', avatarUrl: null };
  const library = useLibrary(pinia); library.loaded = true;
  context.mock.method(library, 'refresh', async () => { calls.refresh++; await options.refresh?.(); });
  const ui = useUi(pinia); ui.sidePanelOpen = false;
  const toast = useToast(pinia);
  context.mock.method(toast, 'error', value => errors.push(value));
  context.mock.method(toast, 'success', value => successes.push(value));
  const view = await mountComponent(context, WorkbenchPage, {}, { plugins: [pinia, router] });
  window.confirm = () => { throw new Error('不允许原生确认框'); };
  await flush();
  return { view, router, session, calls, errors, successes, storage, confirm: options.confirm };
}

async function remove(state) {
  await click(labeled(state.view, '更多操作'));
  await click(button(state.view, '删除本会话'));
  const dialog = state.view.nodes().find(node => node.props.role === 'dialog' && node.props['aria-label'] === '删除本会话');
  state.calls.confirm.push(textOf(dialog));
  await click(button(state.view, state.confirm === false ? '取消' : '确认删除'));
  await flush();
}

test('工作台应用内弹窗取消删除不请求，确认文案明确删除和已保存内容保留', async context => {
  const state = await mount(context, { confirm: false });
  await remove(state);
  assert.deepEqual(state.calls.remove, []);
  assert.match(state.calls.confirm[0], /确认删除本会话、聊天记录和创作方案/);
  assert.match(state.calls.confirm[0], /已保存作品、任务和账单保留/);
  assert.equal(state.router.currentRoute.value.path, '/workbench/8');
});

test('工作台删除409显示服务端原因，保留会话与输入并允许重试', async context => {
  let fail = true;
  const state = await mount(context, { remove: async () => { if (fail) throw new ApiError('CONFLICT', '聊天仍有结果待核实，请先处理相关任务', 409, null, 'isolated'); } });
  labeled(state.view, '对话输入').props.onInput({ target: { value: '删除失败后保留的草稿' } }); await flush();
  await remove(state);
  assert.deepEqual(state.errors, ['聊天仍有结果待核实，请先处理相关任务']);
  assert.equal(state.calls.refresh, 0);
  assert.equal(state.router.currentRoute.value.path, '/workbench/8');
  assert.equal(labeled(state.view, '对话输入').props.value, '删除失败后保留的草稿');
  fail = false; await remove(state);
  assert.deepEqual(state.calls.remove, [8, 8]);
  assert.equal(state.router.currentRoute.value.path, '/workbench/new');
  assert.deepEqual(state.successes, ['聊天已删除']);
});

test('删除期间按钮显示忙态且防重，同时不发送聊天或修改来源', async context => {
  const pending = deferred();
  const state = await mount(context, { remove: () => pending.promise });
  await remove(state);
  await click(labeled(state.view, '更多操作'));
  const busy = button(state.view, '删除中…');
  assert.equal(busy.props.disabled, true);
  assert.equal(labeled(state.view, '发送').props.disabled, true);
  assert.equal(button(state.view, '参考视频复刻').props.disabled, true);
  busy.props.onClick(); labeled(state.view, '发送').props.onClick();
  await flush();
  assert.deepEqual(state.calls.remove, [8]);
  assert.equal(state.calls.confirm.length, 1);
  assert.deepEqual(state.calls.send, []);
  pending.resolve(); await flush(); await flush();
  assert.equal(state.router.currentRoute.value.path, '/workbench/new');
});

test('工作台删除成功但侧栏刷新失败仍离开已删会话，并明确删除已完成', async context => {
  const state = await mount(context, { refresh: async () => { throw new Error('侧栏读取失败'); } });
  await remove(state);
  assert.equal(state.router.currentRoute.value.path, '/workbench/new');
  assert.deepEqual(state.calls.remove, [8]);
  assert.deepEqual(state.errors, ['聊天已删除，侧栏刷新失败，请重新进入工作台查看']);
  assert.deepEqual(state.successes, []);
});

for (const transition of ['切换项目', '切换账号', 'Token变化', '离开项目再返回']) {
  test(`工作台删除期间${transition}，迟到结果不导航、不刷新侧栏或提示`, async context => {
    const pending = deferred();
    const state = await mount(context, { remove: () => pending.promise });
    await remove(state);
    if (transition === '切换项目') await state.router.push('/workbench/9');
    else if (transition === '切换账号') state.session.profile = { ...state.session.profile, id: ++ownerSequence };
    else if (transition === 'Token变化') state.storage.set('vimix.token', 'another-session');
    else { await state.router.push('/workbench/9'); await state.router.push('/workbench/8'); }
    await flush();
    const current = state.router.currentRoute.value.fullPath;
    pending.resolve(); await flush(); await flush();
    assert.equal(state.router.currentRoute.value.fullPath, current);
    assert.equal(state.calls.refresh, 0);
    assert.deepEqual(state.successes, []);
    assert.deepEqual(state.errors, []);
  });
}

test('旧项目删除晚到不能清掉新项目删除忙态，当前失败原因正常展示', async context => {
  const old = deferred(); const current = deferred();
  const state = await mount(context, { remove: id => id === 8 ? old.promise : current.promise });
  await remove(state);
  await state.router.push('/workbench/9'); await flush();
  await remove(state);
  old.resolve(); await flush();
  await click(labeled(state.view, '更多操作'));
  assert.equal(button(state.view, '删除中…').props.disabled, true);
  current.reject(new Error('当前聊天还有运行任务'));
  await flush(); await flush();
  assert.deepEqual(state.calls.remove, [8, 9]);
  assert.deepEqual(state.errors, ['当前聊天还有运行任务']);
  assert.equal(state.router.currentRoute.value.path, '/workbench/9');
});

test('侧栏刷新期间切换项目，已完成删除也不把用户带离新项目', async context => {
  const pending = deferred();
  const state = await mount(context, { refresh: () => pending.promise });
  await remove(state);
  assert.equal(state.calls.refresh, 1);
  await state.router.push('/workbench/9'); await flush();
  pending.resolve(); await flush(); await flush();
  assert.equal(state.router.currentRoute.value.path, '/workbench/9');
  assert.deepEqual(state.errors, []); assert.deepEqual(state.successes, []);
});
