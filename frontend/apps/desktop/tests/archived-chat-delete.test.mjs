import assert from 'node:assert/strict';
import { after, test } from 'node:test';
import { resolve } from 'node:path';
import { ref } from 'vue';
import { createPinia, setActivePinia } from 'pinia';
import { componentServer, mountComponent, click, textOf, settle } from './helpers/component-host.mjs';
import { mountComposableHost } from './helpers/composable-host.mjs';

const server = await componentServer(resolve(import.meta.dirname, '..'));
after(() => server.close());
const { default: ArchivedChatsSection } = await server.ssrLoadModule('/src/components/settings/ArchivedChatsSection.vue');
const { useArchivedChats } = await server.ssrLoadModule('/src/composables/use-archived-chats.ts');
const { workbenchApi, creatorApi } = await server.ssrLoadModule('/src/api/modules.ts');
const { useSession } = await server.ssrLoadModule('/src/stores/session.ts');
const { useLibrary } = await server.ssrLoadModule('/src/stores/library.ts');
const row = (id = 1) => ({ id, title: `隔离归档聊天${id}`, creatorId: 2, mode: 'SAME_STYLE', updatedAt: '2026-10-25T03:00:00Z', archivedAt: '2026-10-25T04:00:00Z' });
const result = (list, total = list.length, page = 1, pageSize = 20) => ({ list, total, page, pageSize });
const deferred = () => { let resolve; let reject; const promise = new Promise((yes, no) => { resolve = yes; reject = no; }); return { promise, resolve, reject }; };
const dialogs = view => view.nodes().filter(node => node.props.role === 'dialog');
const button = (view, label, within = null) => view.nodes().find(node => node.tag === 'button' && textOf(node).trim() === label && (!within || within.contains(node)));
const flush = async () => { await settle(); await settle(); };
const closeSettled = async view => { for (let count = 0; count < 6 && dialogs(view).length; count++) await settle(); };

function storage(context) {
  const previous = Object.getOwnPropertyDescriptor(globalThis, 'localStorage');
  const saved = new Map([['vimix.token', 'archive-delete-isolated']]);
  Object.defineProperty(globalThis, 'localStorage', { configurable: true, value: {
    getItem: key => saved.get(key) ?? null, setItem: (key, value) => saved.set(key, value), removeItem: key => saved.delete(key),
  } });
  context.after(() => { if (previous) Object.defineProperty(globalThis, 'localStorage', previous); else delete globalThis.localStorage; });
  return saved;
}

async function mount(context) {
  const saved = storage(context);
  const pinia = createPinia(); setActivePinia(pinia);
  const session = useSession(pinia); session.profile = { id: 91 };
  useLibrary(pinia).creators = [{ id: 2, nickname: '示例博主' }];
  const view = await mountComponent(context, ArchivedChatsSection, {}, { plugins: [pinia] });
  return { view, session, saved };
}

function setup(context, pageSize = ref(20), cached = false) {
  const saved = storage(context); const ownerId = ref(70); const notices = []; let refreshes = 0;
  const host = mountComposableHost(context, () => useArchivedChats({ ownerId, pageSize,
    refreshLibrary: async () => { refreshes++; }, notify: (...args) => notices.push(args) }), cached);
  return { ...host.state, host, ownerId, saved, notices, refreshes: () => refreshes };
}

test('删除复用项目DELETE接口，不发送归档或恢复请求', async context => {
  storage(context);
  const calls = [];
  context.mock.method(globalThis, 'fetch', async (url, options) => {
    calls.push({ path: new URL(url).pathname, method: options.method, body: options.body });
    return Response.json({ code: 'OK', data: null });
  });
  await workbenchApi.remove(17);
  assert.deepEqual(calls, [{ path: '/api/v1/projects/17', method: 'DELETE', body: undefined }]);
});

test('归档行提供删除，居中弹窗显示准确影响；取消、Escape、关闭、遮罩都不请求删除', async context => {
  let calls = 0;
  context.mock.method(workbenchApi, 'archived', async () => result([row()]));
  context.mock.method(workbenchApi, 'remove', async () => { calls++; });
  const { view } = await mount(context);
  assert.ok(button(view, '恢复'));
  const remove = view.nodes().find(node => node.props['aria-label'] === '删除聊天：隔离归档聊天1');
  for (const close of ['取消', 'Escape', '关闭', '遮罩']) {
    await click(remove);
    const dialog = dialogs(view)[0];
    assert.equal(dialogs(view).length, 1);
    assert.match(textOf(dialog), /隔离归档聊天1/);
    assert.match(textOf(dialog), /将永久删除这条聊天、消息和创作方案，无法撤销/);
    assert.match(textOf(dialog), /请先保存需要保留的生成结果。已保存作品、任务和账单保留/);
    if (close === 'Escape') view.key('Escape');
    else if (close === '关闭') await click(view.nodes().find(node => node.tag === 'button' && node.props['aria-label'] === '关闭'));
    else if (close === '遮罩') { const mask = dialog.parent; mask.props.onMousedown({ target: mask, currentTarget: mask }); }
    else await click(button(view, '取消', dialog));
    await closeSettled(view);
    assert.equal(dialogs(view).length, 0);
    assert.equal(calls, 0);
    assert.match(textOf(view.host), /隔离归档聊天1/);
  }
});

test('后端拒绝删除时保留行与弹窗并显示原因，成功重试后刷新归档和侧栏', async context => {
  let deleted = false; let fail = true; let calls = 0; let sidebarReads = 0; let studioReads = 0;
  context.mock.method(workbenchApi, 'archived', async () => result(deleted ? [] : [row()]));
  context.mock.method(workbenchApi, 'remove', async id => { calls++; assert.equal(id, 1); if (fail) throw new Error('聊天仍有结果待核实，请先处理相关任务'); deleted = true; return null; });
  context.mock.method(creatorApi, 'list', async () => []);
  context.mock.method(workbenchApi, 'projects', async workspace => { if (workspace === 'STUDIO') studioReads++; else sidebarReads++; return []; });
  const { view } = await mount(context);
  await click(button(view, '删除'));
  await click(button(view, '确认删除'));
  assert.equal(dialogs(view).length, 1);
  assert.match(textOf(dialogs(view)[0]), /聊天仍有结果待核实，请先处理相关任务/);
  assert.match(textOf(view.host), /隔离归档聊天1/);
  assert.equal(sidebarReads, 0);
  fail = false;
  await click(button(view, '确认删除'));
  await closeSettled(view);
  assert.equal(calls, 2);
  assert.equal(sidebarReads, 1);
  assert.equal(studioReads, 1);
  assert.equal(dialogs(view).length, 0);
  assert.match(textOf(view.host), /暂无已归档聊天/);
});

test('删除提交防重，期间关闭和恢复都不可触发；成功后关闭弹窗', async context => {
  const pending = deferred(); let calls = 0; let deleted = false; let restores = 0;
  context.mock.method(workbenchApi, 'archived', async () => result(deleted ? [] : [row()]));
  context.mock.method(workbenchApi, 'remove', async () => { calls++; await pending.promise; deleted = true; });
  context.mock.method(workbenchApi, 'archive', async () => { restores++; });
  context.mock.method(creatorApi, 'list', async () => []);
  context.mock.method(workbenchApi, 'projects', async () => []);
  const { view } = await mount(context);
  await click(button(view, '删除')); await click(button(view, '确认删除'));
  const dialog = dialogs(view)[0];
  assert.match(textOf(dialog), /正在删除，请稍候/);
  assert.equal(button(view, '删除中…').props.disabled, true);
  assert.equal(button(view, '取消').props.disabled, true);
  assert.equal(button(view, '恢复').props.disabled, true);
  button(view, '删除中…').props.onClick();
  button(view, '恢复').props.onClick();
  await click(view.nodes().find(node => node.tag === 'button' && node.props['aria-label'] === '关闭'));
  view.key('Escape'); await flush();
  assert.equal(dialogs(view).length, 1);
  assert.equal(calls, 1); assert.equal(restores, 0);
  pending.resolve(); await flush(); await closeSettled(view);
  assert.equal(dialogs(view).length, 0);
  assert.match(textOf(view.host), /暂无已归档聊天/);
});

test('删除末页唯一记录回退有效页，保留每页条数，确认前不请求', async context => {
  let deleted = false; let writes = 0; const queries = [];
  context.mock.method(workbenchApi, 'archived', async (page, size) => { queries.push([page, size]); return result([row(page)], deleted ? 50 : 51, page, size); });
  context.mock.method(workbenchApi, 'remove', async () => { writes++; deleted = true; });
  const state = setup(context, ref(50)); await flush();
  state.page.value = 2; await flush();
  state.requestDelete(row(2));
  assert.equal(writes, 0);
  await state.confirmDelete(); await flush();
  assert.equal(writes, 1);
  assert.equal(state.page.value, 1);
  assert.deepEqual(queries, [[1, 50], [2, 50], [2, 50], [1, 50]]);
  assert.equal(state.refreshes(), 1);
});

test('确认前Token变化清空旧确认且不发送DELETE', async context => {
  let writes = 0;
  context.mock.method(workbenchApi, 'archived', async () => result([row()]));
  context.mock.method(workbenchApi, 'remove', async () => { writes++; });
  const state = setup(context); await flush();
  state.requestDelete(row());
  state.saved.set('vimix.token', 'other-session');
  await state.confirmDelete();
  assert.equal(writes, 0);
  assert.equal(state.deleteTarget.value, null);
  assert.equal(state.refreshes(), 0);
});

for (const transition of ['切换账号', '退出账号', '卸载', '缓存离开再返回', 'Token变化']) {
  test(`删除期间${transition}，迟到响应不移除新列表、不刷新侧栏或显示旧反馈`, async context => {
    const pending = deferred(); let changed = false;
    context.mock.method(workbenchApi, 'archived', async () => result([row(changed ? 2 : 1)]));
    context.mock.method(workbenchApi, 'remove', async () => pending.promise);
    const state = setup(context, ref(20), transition === '缓存离开再返回'); await flush();
    state.requestDelete(row()); const request = state.confirmDelete(); changed = true;
    if (transition === '切换账号') state.ownerId.value = 71;
    else if (transition === '退出账号') state.ownerId.value = null;
    else if (transition === '卸载') state.host.unmount();
    else if (transition === '缓存离开再返回') { await state.host.deactivate(); await state.host.activate(); }
    else state.saved.set('vimix.token', 'other-session');
    await flush();
    const currentIds = state.chats.value.map(chat => chat.id);
    pending.resolve(); await request;
    assert.deepEqual(state.chats.value.map(chat => chat.id), currentIds);
    assert.equal(state.refreshes(), 0);
    assert.deepEqual(state.notices, []);
    assert.equal(state.deleteTarget.value, null);
    assert.equal(state.deleting.value, false);
  });
}

test('旧账号删除晚到不能清掉新账号同ID的确认和忙态', async context => {
  const pending = [deferred(), deferred()]; let calls = 0;
  context.mock.method(workbenchApi, 'archived', async () => result([row()]));
  context.mock.method(workbenchApi, 'remove', async () => pending[calls++].promise);
  const state = setup(context); await flush();
  state.requestDelete(row()); const old = state.confirmDelete();
  state.ownerId.value = 71; await flush();
  state.requestDelete(row()); const current = state.confirmDelete();
  pending[0].resolve(); await old;
  assert.equal(state.deleting.value, true);
  assert.equal(state.deleteTarget.value.id, 1);
  assert.equal(state.refreshes(), 0);
  pending[1].reject(new Error('新账号任务尚未结束')); await current;
  assert.equal(state.deleting.value, false);
  assert.equal(state.deleteTarget.value.id, 1);
  assert.equal(state.deleteError.value, '新账号任务尚未结束');
});

test('删除成功但侧栏刷新失败不伪装成删除失败，保留明确完成反馈', async context => {
  storage(context);
  let deleted = false; const notices = [];
  context.mock.method(workbenchApi, 'archived', async () => result(deleted ? [] : [row()]));
  context.mock.method(workbenchApi, 'remove', async () => { deleted = true; });
  const host = mountComposableHost(context, () => useArchivedChats({ ownerId: ref(70), pageSize: ref(20),
    refreshLibrary: async () => { throw new Error('侧栏读取失败'); }, notify: (...args) => notices.push(args) }));
  await flush();
  host.state.requestDelete(row()); await host.state.confirmDelete();
  assert.equal(host.state.deleteTarget.value, null);
  assert.equal(host.state.deleteError.value, null);
  assert.deepEqual(host.state.chats.value, []);
  assert.deepEqual(notices, [['聊天已删除，侧栏刷新失败，请重新进入工作台查看', true]]);
});
