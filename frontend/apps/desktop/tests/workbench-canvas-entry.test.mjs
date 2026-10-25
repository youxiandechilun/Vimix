import assert from 'node:assert/strict';
import { after, test } from 'node:test';
import { resolve } from 'node:path';
import { h } from 'vue';
import { createPinia, setActivePinia } from 'pinia';
import { createMemoryHistory, createRouter, RouterView } from 'vue-router';
import { componentServer, mountComponent, click, textOf, settle } from './helpers/component-host.mjs';

const server = await componentServer(resolve(import.meta.dirname, '..'), { hoistStatic: false });
after(() => server.close());
const { default: WorkbenchPage } = await server.ssrLoadModule('/src/pages/workbench/WorkbenchPage.vue');
const { creatorApi, referenceApi, assetApi, modelApi, workbenchApi, canvasApi } = await server.ssrLoadModule('/src/api/modules.ts');
const { useSession } = await server.ssrLoadModule('/src/stores/session.ts');
const { useLibrary } = await server.ssrLoadModule('/src/stores/library.ts');
const { useUi } = await server.ssrLoadModule('/src/stores/ui.ts');
const { useToast } = await server.ssrLoadModule('/src/stores/toast.ts');
const button = (view, label) => view.nodes().find(node => node.tag === 'button' && textOf(node).trim() === label);
const labeled = (view, label) => view.nodes().find(node => node.props['aria-label'] === label);
const flush = async () => { for (let tick = 0; tick < 5; tick++) await settle(); };
const deferred = () => { let resolve; let reject; const promise = new Promise((yes, no) => { resolve = yes; reject = no; }); return { promise, resolve, reject }; };
const detail = (id, mode = 'SAME_STYLE') => ({ project: { id, creatorId: null, mode, replaceMode: 'NONE', title: `项目 ${id}`,
  status: 'ACTIVE', referenceVideoId: null, ruleVersionId: null, draftText: '', textModelId: null, reasoningEffort: null }, selections: [], latestPlan: null });
let ownerSequence = 12000;

async function mount(context, options = {}) {
  const previous = new Map(); const storage = new Map([['vimix.token', 'isolated-canvas-entry']]);
  for (const [key, value] of Object.entries({ localStorage: { getItem: key => storage.get(key) ?? null, setItem: (key, value) => storage.set(key, value), removeItem: key => storage.delete(key) },
    ResizeObserver: class { constructor() { globalThis.HTMLElement.prototype.scrollTo = function () {}; globalThis.HTMLElement.prototype.scrollIntoView = function () {}; } observe() {} disconnect() {} },
    cancelAnimationFrame: handle => clearImmediate(handle) })) {
    previous.set(key, Object.getOwnPropertyDescriptor(globalThis, key)); Object.defineProperty(globalThis, key, { configurable: true, writable: true, value });
  }
  context.after(() => { for (const [key, value] of previous) { if (value) Object.defineProperty(globalThis, key, value); else delete globalThis[key]; } });
  context.mock.method(globalThis, 'fetch', async () => { throw new Error('Unexpected external request'); });
  const calls = { create: [], get: [], send: [], setup: [], select: [], upload: [], remove: [], refresh: 0, drafts: [], canvas: [] };
  const errors = []; const snapshots = new Map([[8, detail(8, options.mode)], [9, detail(9)]]);
  context.mock.method(modelApi, 'preferences', async () => options.preferences ? options.preferences() : []);
  context.mock.method(creatorApi, 'list', async () => []);
  context.mock.method(referenceApi, 'list', async () => ({ list: [], total: 0 }));
  context.mock.method(referenceApi, 'get', async id => ({ id, title: '参考视频', analysisStatus: 'DONE', coverUrl: null }));
  context.mock.method(referenceApi, 'analyses', async () => ({ versions: [], latestTask: null }));
  context.mock.method(assetApi, 'list', async () => ({ list: [], total: 0 }));
  context.mock.method(assetApi, 'profiles', async () => []);
  context.mock.method(canvasApi, 'get', async id => { calls.canvas.push(id); return new Promise(() => {}); });
  context.mock.method(workbenchApi, 'get', async id => {
    calls.get.push(id);
    if (options.failGet) throw new Error('暂时读取失败');
    return options.get ? options.get(id, calls.get.length) : structuredClone(snapshots.get(id));
  });
  context.mock.method(workbenchApi, 'messages', async () => []);
  context.mock.method(workbenchApi, 'context', async () => null);
  context.mock.method(workbenchApi, 'draft', async (id, value) => { calls.drafts.push([id, value]); return null; });
  for (const key of ['send', 'setup', 'select', 'remove']) context.mock.method(workbenchApi, key, async (...args) => { calls[key].push(args); return []; });
  context.mock.method(assetApi, 'upload', async (...args) => { calls.upload.push(args); return null; });
  context.mock.method(workbenchApi, 'create', async input => {
    calls.create.push(input);
    const created = options.create ? await options.create(input) : detail(55, input.mode);
    snapshots.set(created.project.id, created);
    return structuredClone(created);
  });
  const router = createRouter({ history: createMemoryHistory(), routes: [
    { path: '/workbench/new', component: WorkbenchPage }, { path: '/workbench/:projectId(\\d+)', component: WorkbenchPage },
    { path: '/workbench/:projectId(\\d+)/canvas', component: { render: () => h('div', '画布页面') } },
  ] });
  await router.push(options.path ?? '/workbench/8');
  const pinia = createPinia(); setActivePinia(pinia);
  const session = useSession(pinia); session.profile = { id: ++ownerSequence, nickname: '隔离用户', avatarUrl: null };
  const library = useLibrary(pinia); library.loaded = true;
  context.mock.method(library, 'refresh', async () => { calls.refresh++; await options.refresh?.(); });
  const ui = useUi(pinia); ui.sidePanelOpen = false;
  context.mock.method(useToast(pinia), 'error', value => errors.push(value));
  // 与 AppShell 相同，route.path 变化会销毁旧的工作台实例，不能只用静态宿主模拟。
  const shell = { setup: () => () => h(RouterView, null, { default: ({ Component, route }) => Component && h(Component, { key: route.path }) }) };
  const view = await mountComponent(context, shell, {}, { plugins: [pinia, router] });
  await flush();
  return { view, router, session, ui, calls, errors, storage };
}
async function type(view, value) { labeled(view, '对话输入').props.onInput({ target: { value } }); await settle(); }

for (const mode of ['SAME_STYLE', 'REFERENCE']) test(`已有${mode}会话始终显示画布入口，无模型、无方案也可进入当前项目并保留输入`, async context => {
  const state = await mount(context, { mode });
  await type(state.view, '浏览画布后继续写的内容');
  const input = labeled(state.view, '对话输入');
  assert.equal(button(state.view, '元素画布').props.disabled, false);
  await click(button(state.view, '元素画布')); await flush();
  assert.equal(state.router.currentRoute.value.path, '/workbench/8');
  assert.equal(state.ui.canvasOpen, true);
  assert.equal(labeled(state.view, '对话输入'), input);
  assert.deepEqual(state.calls.create, []);
  await click(button(state.view, '元素画布')); await flush();
  assert.equal(state.ui.canvasOpen, false);
  assert.equal(labeled(state.view, '对话输入').props.value, '浏览画布后继续写的内容');
  assert.deepEqual(state.errors, []);
});

test('详情和模型仍在读取时同屏打开及切换布局，保留同一聊天输入与画布实例', async context => {
  const pendingDetail = deferred(); const pendingModels = deferred();
  const state = await mount(context, {
    get: () => pendingDetail.promise, preferences: () => pendingModels.promise,
  });
  await type(state.view, '切换布局仍保留的草稿');
  const input = labeled(state.view, '对话输入');
  await click(button(state.view, '元素画布')); await flush();
  const pane = state.view.nodes().find(node => node.props.class === 'canvas-pane');
  assert.ok(pane);
  state.session.profile = { ...state.session.profile, nickname: '相同账号的新资料' };
  for (const [label, placement] of [['画布居中，聊天在右', 'center'], ['聊天居中，画布在右', 'right']]) {
    await click(labeled(state.view, '元素画布布局'));
    await click(button(state.view, label)); await flush();
    assert.equal(state.ui.canvasPlacement, placement);
    assert.equal(state.router.currentRoute.value.path, '/workbench/8');
    assert.equal(labeled(state.view, '对话输入'), input);
    assert.equal(state.view.nodes().find(node => node.props.class === 'canvas-pane'), pane);
    assert.equal(input.props.value, '切换布局仍保留的草稿');
  }
  await click(button(state.view, '元素画布')); await click(button(state.view, '元素画布')); await flush();
  assert.equal(state.view.nodes().find(node => node.props.class === 'canvas-pane'), pane);
  assert.deepEqual(state.calls.canvas, [8]);
  assert.equal(state.view.nodes().filter(node => node.props['aria-label'] === '对话输入').length, 1);
  assert.deepEqual(state.errors, []);
  pendingDetail.resolve(detail(8)); pendingModels.resolve([]); await flush();
  assert.equal(state.router.currentRoute.value.path, '/workbench/8');
  assert.equal(input.props.value, '切换布局仍保留的草稿');
});

for (const path of ['/workbench/new?creator=3', '/workbench/new?creator=3&reference=11']) test(`新建 ${path} 进入画布先保存当前来源，经过会话实例交接并保留草稿`, async context => {
  const state = await mount(context, { path });
  await type(state.view, '进入画布前的未发送创意');
  await click(button(state.view, '元素画布')); await flush();
  assert.equal(state.calls.create.length, 1);
  assert.equal(state.calls.create[0].creatorId, 3);
  assert.equal(state.calls.create[0].mode, path.includes('reference') ? 'REFERENCE' : 'SAME_STYLE');
  assert.equal(state.calls.create[0].referenceVideoId, path.includes('reference') ? 11 : null);
  assert.equal(state.calls.refresh, 1);
  assert.equal(state.router.currentRoute.value.path, '/workbench/55');
  assert.equal(state.ui.canvasOpen, true);
  assert.equal(state.storage.get(`vimix.workbench.draft.v1.${state.session.profile.id}.project.55`), '进入画布前的未发送创意');
  await state.router.push('/workbench/55'); await flush();
  assert.equal(labeled(state.view, '对话输入').props.value, '进入画布前的未发送创意');
  await click(button(state.view, '元素画布')); await flush();
  assert.equal(state.calls.create.length, 1);
});

test('新建画布请求期间入口、来源、上传、删除与发送互斥；重复触发只创建一份会话', async context => {
  const pending = deferred();
  const state = await mount(context, { path: '/workbench/new', create: () => pending.promise });
  await type(state.view, '创建中仍可继续输入');
  const entry = button(state.view, '元素画布');
  await click(entry);
  assert.equal(button(state.view, '正在打开…').props.disabled, true);
  assert.equal(labeled(state.view, '发送').props.disabled, true);
  assert.equal(labeled(state.view, '添加素材').props.disabled, true);
  assert.equal(button(state.view, '参考视频复刻').props.disabled, true);
  entry.props.onClick(); button(state.view, '参考视频复刻').props.onClick(); labeled(state.view, '发送').props.onClick();
  const upload = state.view.nodes().find(node => node.tag === 'input' && node.props.type === 'file');
  upload.props.onChange({ target: { files: [new File(['fixture'], 'image.png', { type: 'image/png' })], value: 'image.png' } });
  await settle();
  assert.equal(state.calls.create.length, 1);
  for (const key of ['setup', 'send', 'select', 'upload', 'remove']) assert.deepEqual(state.calls[key], []);
  await type(state.view, '创建期间新增的文字也保留');
  pending.resolve(detail(55)); await flush();
  assert.equal(state.router.currentRoute.value.path, '/workbench/55');
  assert.equal(state.ui.canvasOpen, true);
  await state.router.push('/workbench/55'); await flush();
  assert.equal(labeled(state.view, '对话输入').props.value, '创建期间新增的文字也保留');
});

for (const transition of ['换项目', '离开后返回', '换账号', '换Token']) test(`创建请求期间${transition}，迟到结果不导航、不迁移新页面草稿`, async context => {
  const pending = deferred();
  const state = await mount(context, { path: '/workbench/new', create: () => pending.promise });
  await type(state.view, '原页面草稿');
  await click(button(state.view, '元素画布'));
  if (transition === '换项目') await state.router.push('/workbench/9');
  else if (transition === '离开后返回') { await state.router.push('/workbench/9'); await state.router.push('/workbench/new'); }
  else if (transition === '换账号') state.session.profile = { ...state.session.profile, id: ++ownerSequence };
  else state.storage.set('vimix.token', 'changed-session');
  await flush(); await type(state.view, '当前页面的新草稿');
  const current = state.router.currentRoute.value.fullPath;
  pending.resolve(detail(55)); await flush();
  assert.equal(state.router.currentRoute.value.fullPath, current);
  assert.equal(labeled(state.view, '对话输入').props.value, '当前页面的新草稿');
  assert.equal(state.calls.refresh, 0);
  assert.equal(state.storage.get(`vimix.workbench.draft.v1.${state.session.profile.id}.project.55`), undefined);
  assert.deepEqual(state.errors, []);
});

test('创建失败保留输入并可重试；创建已成功后会话读取和侧栏失败仍进入同一画布', async context => {
  let attempts = 0;
  const state = await mount(context, { path: '/workbench/new', failGet: true,
    create: async () => { if (++attempts === 1) throw new Error('创建暂时失败'); return detail(55); },
    refresh: async () => { throw new Error('侧栏读取失败'); } });
  await type(state.view, '失败也保留的内容');
  await click(button(state.view, '元素画布')); await flush();
  assert.equal(state.router.currentRoute.value.path, '/workbench/new');
  assert.equal(labeled(state.view, '对话输入').props.value, '失败也保留的内容');
  assert.deepEqual(state.errors, ['创建暂时失败']);
  await click(button(state.view, '元素画布')); await flush();
  assert.equal(state.router.currentRoute.value.path, '/workbench/55');
  assert.equal(state.ui.canvasOpen, true);
  await state.router.push('/workbench/55'); await flush();
  await click(button(state.view, '元素画布')); await flush();
  assert.equal(state.router.currentRoute.value.path, '/workbench/55');
  assert.equal(state.calls.create.length, 2);
});

test('创建成功等待侧栏刷新时离开又返回，旧请求不转移草稿、不进入画布', async context => {
  const pending = deferred();
  const state = await mount(context, { path: '/workbench/new', refresh: () => pending.promise });
  await type(state.view, '原始草稿');
  await click(button(state.view, '元素画布')); await settle();
  assert.equal(state.calls.refresh, 1);
  await state.router.push('/workbench/9'); await state.router.push('/workbench/new'); await flush();
  await type(state.view, '回到新建后的草稿');
  pending.resolve(); await flush();
  assert.equal(state.router.currentRoute.value.path, '/workbench/new');
  assert.equal(labeled(state.view, '对话输入').props.value, '回到新建后的草稿');
  assert.equal(state.storage.get(`vimix.workbench.draft.v1.${state.session.profile.id}.project.55`), undefined);
});
