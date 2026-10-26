import assert from 'node:assert/strict';
import { after, test } from 'node:test';
import { resolve } from 'node:path';
import { createPinia } from 'pinia';
import { createMemoryHistory, createRouter } from 'vue-router';
import { componentServer, mountComponent, click, textOf, settle } from './helpers/component-host.mjs';

const server = await componentServer(resolve(import.meta.dirname, '..'), { hoistStatic: false });
after(() => server.close());
const { default: WorksPage } = await server.ssrLoadModule('/src/pages/works/WorksPage.vue');
const { default: WorkDetailPage } = await server.ssrLoadModule('/src/pages/works/WorkDetailPage.vue');
const { default: PendingWorkResults } = await server.ssrLoadModule('/src/pages/works/PendingWorkResults.vue');
const { workApi, workbenchApi, billingApi } = await server.ssrLoadModule('/src/api/modules.ts');
const { useLibrary } = await server.ssrLoadModule('/src/stores/library.ts');
const work = (id = 1, type = 'VIDEO') => ({ id, workType: type, title: `作品${id}`, previewUrl: `/preview/${id}`, textContent: null,
  sourceGroupKey: 'unassigned', sourceGroupName: '未归属', projectId: 10, savedAt: '2026-10-01T00:00:00Z',
  expiresAt: '2099-10-01T00:00:00Z', permanent: false, graceDays: 30, status: 'ACTIVE', isDev: false });
const candidate = (id = 11, kind = 'IMAGE') => ({ id, kind, projectId: 10, projectTitle: '原始会话', title: `结果${id}`, previewUrl: `/result/${id}`,
  expiresAt: '2099-10-01T00:00:00Z', generatedAt: '2026-10-01T00:00:00Z', shotNo: 1, canSave: true, canDiscard: true });
const page = (list, q = {}) => ({ list, total: list.length, page: q.page ?? 1, pageSize: q.pageSize ?? 6 });
const label = (view, value) => view.nodes().find(n => n.props['aria-label'] === value);
const button = (view, value, scope) => view.nodes().find(n => n.tag === 'button' && textOf(n).trim() === value && (!scope || scope.contains(n)));
const dialog = view => view.nodes().find(n => n.props.role === 'dialog' && !n.props.inert);
const flush = async () => { for (let i = 0; i < 8; i++) await settle(); };
const deferred = () => { let resolve, reject; const promise = new Promise((a, b) => { resolve = a; reject = b; }); return { promise, resolve, reject }; };

async function mount(context, component = WorksPage, path = '/works', props = {}) {
  const original = Object.getOwnPropertyDescriptor(globalThis, 'localStorage');
  const data = new Map([['vimix.token', 'work-test'], ['vimix.works.pageSize', '10']]);
  Object.defineProperty(globalThis, 'localStorage', { configurable: true, value: { getItem: key => data.get(key) ?? null,
    setItem: (key, value) => data.set(key, value), removeItem: key => data.delete(key) } });
  context.after(() => { if (original) Object.defineProperty(globalThis, 'localStorage', original); else delete globalThis.localStorage; });
  const pinia = createPinia(), library = useLibrary(pinia); let refreshes = 0;
  context.mock.method(library, 'refreshWorkGroups', async () => { refreshes++; });
  context.mock.method(billingApi, 'membership', async () => ({ plan: { workPermanent: false, workRetentionDays: 7, recoveryDays: 30 } }));
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: '/works', component: WorksPage },
    { path: '/works/:workId', component: WorkDetailPage }, { path: '/workbench/:projectId', component: { template: '<div />' } }] });
  await router.push(path); await router.isReady();
  const view = await mountComponent(context, component, props, { plugins: [pinia, router] });
  const events = []; window.dispatchEvent = event => { events.push(event); return true; };
  await flush();
  return { view, router, events, library, refreshes: () => refreshes };
}

function emptyPending(context) { context.mock.method(workApi, 'candidates', async q => page([], q)); }

test('作品卡片直接提供删除，居中确认且取消/关闭/遮罩不提交', async context => {
  emptyPending(context); context.mock.method(workApi, 'list', async q => page([work()], q));
  let deletes = 0; context.mock.method(workApi, 'remove', async () => deletes++);
  const { view, router } = await mount(context);
  for (const action of ['取消', 'Escape', '关闭', '遮罩']) {
    await click(label(view, '删除作品：作品1')); await flush();
    const modal = dialog(view); assert.ok(modal); assert.equal(modal.props['aria-label'], '删除作品');
    assert.match(textOf(modal), /作品1/); assert.match(textOf(modal), /原始素材和进行中任务/);
    if (action === 'Escape') view.key('Escape');
    else if (action === '遮罩') modal.parent.props.onMousedown({ target: modal.parent, currentTarget: modal.parent });
    else await click(action === '关闭' ? label(view, '关闭') : button(view, '取消', modal));
    await flush(); assert.equal(dialog(view), undefined); assert.equal(deletes, 0);
    assert.equal(router.currentRoute.value.path, '/works');
  }
});

test('删除期间防重、失败保留作品和弹窗；成功即使分组刷新失败也不会复活', async context => {
  emptyPending(context); let rows = [work(), work(2)], calls = 0; const gate = deferred();
  context.mock.method(workApi, 'list', async q => page(rows, q));
  context.mock.method(workApi, 'remove', async id => { calls++; if (calls === 1) await gate.promise; rows = rows.filter(w => w.id !== id); });
  const { view, library, events } = await mount(context);
  await click(label(view, '删除作品：作品1')); await click(button(view, '确认删除'));
  assert.equal(button(view, '删除中…').props.disabled, true);
  button(view, '删除中…').props.onClick(); await click(label(view, '关闭')); view.key('Escape'); await flush();
  assert.equal(calls, 1); assert.ok(dialog(view));
  gate.reject(new Error('作品正在处理，请稍后重试')); await flush();
  assert.match(textOf(dialog(view)), /作品正在处理/); assert.ok(label(view, '删除作品：作品1'));
  context.mock.method(library, 'refreshWorkGroups', async () => { throw new Error('分组读取失败'); });
  await click(button(view, '确认删除')); await flush();
  assert.equal(dialog(view), undefined); assert.equal(label(view, '删除作品：作品1'), undefined);
  assert.ok(label(view, '删除作品：作品2')); assert.equal(calls, 2);
  assert.equal(events[0].type, 'vimix:work-deleted');
});

test('删除末页最后一条会退回上一页并保持当前类型', async context => {
  emptyPending(context); let total = 11; const requests = [];
  context.mock.method(workApi, 'list', async q => { requests.push({ ...q }); return { ...page(q.page === 2 ? (total === 11 ? [work(11)] : []) : Array.from({ length: 10 }, (_, i) => work(i + 1)), q), total }; });
  context.mock.method(workApi, 'remove', async () => { total--; });
  const { view } = await mount(context);
  await click(label(view, '第 2 页')); await flush();
  await click(label(view, '删除作品：作品11')); await click(button(view, '确认删除')); await flush();
  assert.ok(label(view, '删除作品：作品1')); assert.equal(label(view, '删除作品：作品11'), undefined);
  assert.equal(requests.at(-1).page, 1); assert.equal(requests.at(-1).type, 'VIDEO');
});

test('详情路由复用不保留旧确认，迟到详情不能覆盖新作品；删除返回其分组类型', async context => {
  const old = deferred(); let calls = 0;
  context.mock.method(workApi, 'get', async id => id === 1 ? old.promise : ({ work: work(id, 'IMAGE'), events: [] }));
  context.mock.method(workApi, 'remove', async () => calls++);
  const { view, router, refreshes } = await mount(context, WorkDetailPage, '/works/1');
  await router.push('/works/2'); await flush();
  old.resolve({ work: work(1), events: [] }); await flush();
  assert.ok(view.nodes().some(n => n.tag === 'h2' && textOf(n) === '作品2'));
  await click(button(view, '删除作品')); await router.push('/works/3'); await flush();
  assert.equal(dialog(view), undefined); assert.equal(calls, 0);
  await click(button(view, '删除作品')); await click(button(view, '确认删除')); await flush();
  assert.equal(calls, 1); assert.equal(router.currentRoute.value.path, '/works');
  assert.equal(router.currentRoute.value.query.type, 'IMAGE'); assert.equal(router.currentRoute.value.query.group, 'unassigned');
  assert.equal(refreshes(), 1);
});

test('删除确认后换账号不会把旧作品请求发给新账号；缺失详情呈现可返回状态', async context => {
  context.mock.method(workApi, 'get', async id => { if (id === 2) throw new Error('作品不存在或已删除'); return { work: work(id), events: [] }; });
  let calls = 0; context.mock.method(workApi, 'remove', async () => calls++);
  const { view, router } = await mount(context, WorkDetailPage, '/works/1');
  await click(button(view, '删除作品')); localStorage.setItem('vimix.token', 'new-account');
  await click(button(view, '确认删除')); await flush(); assert.equal(calls, 0); assert.equal(dialog(view), undefined);
  await router.push('/works/2'); await flush();
  assert.match(textOf(view.host), /作品不存在或已删除/); assert.ok(button(view, '重新加载'));
  assert.equal(button(view, '删除作品'), undefined);
});

test('作品页跨类型展示待保存图片，只有主动保存才进入已保存图片标签', async context => {
  let pending = [candidate()], saved = [], saves = 0; const queries = [];
  context.mock.method(workApi, 'candidates', async q => { queries.push({ ...q }); return page(pending, q); });
  context.mock.method(workApi, 'list', async q => page(saved.filter(w => w.workType === q.type), q));
  context.mock.method(workbenchApi, 'saveCandidate', async id => { saves++; assert.equal(id, 11); const result = work(11, 'IMAGE'); saved = [result]; pending = []; return result; });
  const { view } = await mount(context);
  assert.equal(queries[0].type, ''); assert.ok(label(view, '预览临时图片：结果11')); assert.equal(saves, 0);
  await click(label(view, '预览临时图片：结果11')); await flush(); assert.ok(dialog(view));
  await click(label(view, '关闭')); await flush(); assert.equal(saves, 0);
  await click(button(view, '保存到作品库')); await flush();
  assert.equal(saves, 1); assert.equal(label(view, '预览临时图片：结果11'), undefined);
  assert.ok(label(view, '删除作品：作品11'));
  assert.equal(view.nodes().find(n => n.props.role === 'tab' && n.props['aria-selected']).text, '图片');
});

test('待保存操作防重，失败保留结果；筛选新响应不能被旧响应覆盖', async context => {
  const old = deferred(), save = deferred(); let calls = 0, saves = 0;
  context.mock.method(workApi, 'candidates', async q => { calls++; return calls === 1 ? old.promise : page([candidate(22, 'VIDEO')], q); });
  context.mock.method(workbenchApi, 'saveCandidate', async () => { saves++; return save.promise; });
  const { view } = await mount(context, PendingWorkResults, '/works', { group: null, keyword: '' });
  const select = label(view, '待保存结果类型'); select.props['onUpdate:modelValue']('VIDEO'); await flush();
  old.resolve(page([candidate()])); await flush();
  assert.equal(label(view, '预览临时图片：结果11'), undefined); assert.ok(label(view, '预览临时视频：结果22'));
  await click(button(view, '保存到作品库')); button(view, '保存中…').props.onClick(); await flush(); assert.equal(saves, 1);
  save.reject(new Error('保存失败')); await flush(); assert.ok(button(view, '保存到作品库')); assert.ok(label(view, '预览临时视频：结果22'));
});

test('临时结果丢弃居中确认可取消，防重且依赖冲突保留；成功移除不请求作品删除', async context => {
  let rows = [candidate()], calls = 0, deleted = 0; const gate = deferred();
  context.mock.method(workApi, 'candidates', async q => page(rows, q));
  context.mock.method(workApi, 'remove', async () => deleted++);
  context.mock.method(workbenchApi, 'discard', async () => { calls++; if (calls === 1) await gate.promise; rows = []; });
  const { view } = await mount(context, PendingWorkResults, '/works', { group: null, keyword: '' });
  await click(label(view, '丢弃临时结果：结果11')); await flush();
  assert.equal(dialog(view).props['aria-label'], '丢弃临时结果'); assert.match(textOf(dialog(view)), /原会话.*前找回/);
  await click(button(view, '取消')); await flush(); assert.equal(calls, 0);
  await click(label(view, '丢弃临时结果：结果11')); await click(button(view, '确认丢弃'));
  assert.equal(button(view, '丢弃中…').props.disabled, true); button(view, '丢弃中…').props.onClick();
  await click(label(view, '关闭')); view.key('Escape'); await flush(); assert.ok(dialog(view)); assert.equal(calls, 1);
  gate.reject(new Error('这个结果正在被生成任务使用')); await flush();
  assert.match(textOf(dialog(view)), /正在被生成任务使用/); assert.ok(label(view, '预览临时图片：结果11'));
  await click(button(view, '确认丢弃')); await flush();
  assert.equal(dialog(view), undefined); assert.equal(label(view, '预览临时图片：结果11'), undefined); assert.equal(deleted, 0);
});

test('进行中依赖的临时结果显示原因并禁用丢弃', async context => {
  context.mock.method(workApi, 'candidates', async q => page([{ ...candidate(), canDiscard: false, discardUnavailableReason: '正在被生成任务使用' }], q));
  let calls = 0; context.mock.method(workbenchApi, 'discard', async () => calls++);
  const { view } = await mount(context, PendingWorkResults, '/works', { group: null, keyword: '' });
  const control = label(view, '丢弃临时结果：结果11'); assert.equal(control.props.disabled, true);
  assert.match(textOf(view.host), /正在被生成任务使用/); control.props.onClick(); await flush();
  assert.equal(dialog(view), undefined); assert.equal(calls, 0);
});
