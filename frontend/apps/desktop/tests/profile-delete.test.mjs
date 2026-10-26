import assert from 'node:assert/strict';
import { after, test } from 'node:test';
import { resolve } from 'node:path';
import { createPinia } from 'pinia';
import { createMemoryHistory, createRouter } from 'vue-router';
import { componentServer, mountComponent, click, textOf, settle } from './helpers/component-host.mjs';

const server = await componentServer(resolve(import.meta.dirname, '..'), { hoistStatic: false });
after(() => server.close());
const { default: ProfilesPage } = await server.ssrLoadModule('/src/pages/assets/ProfilesPage.vue');
const { assetApi } = await server.ssrLoadModule('/src/api/modules.ts');
const { useLibrary } = await server.ssrLoadModule('/src/stores/library.ts');
const profile = (id = 1, type = 'PERSON') => ({ profile: { id, profileType: type, name: `测试资料${id}`, description: '已保存说明', factsText: '真实特征' },
  items: [{ assetId: 101, assetType: 'IMAGE', assetName: '原始素材', url: null, angleLabel: '正面' }] });
const button = (view, label, within) => view.nodes().find(node => node.tag === 'button' && textOf(node).trim() === label && (!within || within.contains(node)));
const labelled = (view, label) => view.nodes().find(node => node.props['aria-label'] === label);
const dialogs = view => view.nodes().filter(node => node.props.role === 'dialog' && !node.props.inert);
const flush = async () => { for (let i = 0; i < 6; i++) await settle(); };
const deferred = () => { let resolve; let reject; const promise = new Promise((yes, no) => { resolve = yes; reject = no; }); return { promise, resolve, reject }; };

async function mount(context, path = '/assets/profiles', rows = [profile(), profile(2, 'PRODUCT')]) {
  const previous = Object.getOwnPropertyDescriptor(globalThis, 'localStorage');
  const saved = new Map([['vimix.token', 'isolated-profile-delete']]);
  Object.defineProperty(globalThis, 'localStorage', { configurable: true, value: {
    getItem: key => saved.get(key) ?? null, setItem: (key, value) => saved.set(key, value), removeItem: key => saved.delete(key),
  } });
  context.after(() => { if (previous) Object.defineProperty(globalThis, 'localStorage', previous); else delete globalThis.localStorage; });
  context.mock.method(assetApi, 'profiles', async () => rows);
  const pinia = createPinia(); const library = useLibrary(pinia); let refreshes = 0;
  context.mock.method(library, 'refresh', async () => { refreshes++; });
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: '/assets/profiles/:profileId?', component: ProfilesPage }] });
  await router.push(path); await router.isReady();
  const view = await mountComponent(context, ProfilesPage, {}, { plugins: [pinia, router] });
  const events = []; window.dispatchEvent = event => { events.push(event); return true; };
  await flush();
  return { view, router, library, events, refreshes: () => refreshes };
}

test('卡片提供独立删除按钮，居中确认且取消、Escape、关闭、遮罩不请求', async context => {
  let calls = 0;
  context.mock.method(assetApi, 'removeProfile', async () => { calls++; });
  const { view } = await mount(context);
  for (const action of ['取消', 'Escape', '关闭', '遮罩']) {
    const remove = labelled(view, '删除人物资料：测试资料1');
    assert.equal(remove.parent.tag, 'article'); // 删除按钮与进入详情的按钮是同级，不能嵌套触发。
    await click(remove); await flush();
    assert.equal(dialogs(view).length, 1);
    const dialog = dialogs(view)[0];
    assert.equal(dialog.props['aria-label'], '删除资料');
    assert.match(textOf(dialog), /测试资料1/);
    assert.match(textOf(dialog), /原始素材和已生成结果会保留/);
    if (action === 'Escape') view.key('Escape');
    else if (action === '关闭') await click(labelled(view, '关闭'));
    else if (action === '遮罩') { const mask = dialog.parent; mask.props.onMousedown({ target: mask, currentTarget: mask }); }
    else await click(button(view, '取消', dialog));
    await flush();
    assert.equal(dialogs(view).length, 0);
    assert.equal(calls, 0);
    assert.ok(labelled(view, '编辑人物资料：测试资料1'));
  }
});

test('详情删除取消保留未保存表单；失败保留资料和确认框，成功同步列表路由与库', async context => {
  let fail = true; const deleted = []; let assetsDeleted = 0;
  context.mock.method(assetApi, 'removeProfile', async id => { deleted.push(id); if (fail) throw new Error('资料仍被进行中的创作任务使用'); });
  context.mock.method(assetApi, 'remove', async () => { assetsDeleted++; });
  const { view, router, refreshes, events } = await mount(context, '/assets/profiles/1?type=PERSON');
  const name = view.nodes().find(node => node.tag === 'input' && node.props.maxlength === '50');
  name.props['onUpdate:modelValue']('未保存的新名称');
  await click(button(view, '删除资料')); await flush();
  assert.equal(dialogs(view).length, 1);
  await click(button(view, '取消')); await flush();
  assert.match(dialogs(view)[0].props['aria-label'], /编辑人物资料/);
  assert.ok(view.nodes().some(node => node.tag === 'input' && node.value === '未保存的新名称'));
  assert.deepEqual(deleted, []);
  await click(button(view, '删除资料')); await flush();
  await click(button(view, '确认删除')); await flush();
  assert.match(textOf(dialogs(view)[0]), /资料仍被进行中的创作任务使用/);
  assert.ok(labelled(view, '编辑人物资料：测试资料1'));
  assert.equal(refreshes(), 0);
  fail = false;
  await click(button(view, '确认删除')); await flush();
  assert.equal(dialogs(view).length, 0);
  assert.equal(labelled(view, '编辑人物资料：测试资料1'), undefined);
  assert.equal(router.currentRoute.value.path, '/assets/profiles');
  assert.equal(router.currentRoute.value.query.type, 'PERSON');
  assert.equal(refreshes(), 1);
  assert.equal(assetsDeleted, 0);
  assert.deepEqual(deleted, [1, 1]);
  assert.equal(events[0].type, 'vimix:profile-deleted');
  assert.deepEqual(events[0].detail, { profileId: 1 });
});

test('删除提交期间防重并禁止关闭，成功只移除目标且保留商品卡片', async context => {
  const pending = deferred(); let calls = 0;
  context.mock.method(assetApi, 'removeProfile', async () => { calls++; await pending.promise; });
  const { view, refreshes } = await mount(context);
  await click(labelled(view, '删除人物资料：测试资料1'));
  await click(button(view, '确认删除'));
  assert.equal(button(view, '删除中…').props.disabled, true);
  button(view, '删除中…').props.onClick();
  assert.equal(button(view, '取消').props.disabled, true);
  await click(labelled(view, '关闭')); view.key('Escape'); await flush();
  assert.equal(dialogs(view).length, 1);
  assert.equal(calls, 1);
  pending.resolve(); await flush();
  assert.equal(dialogs(view).length, 0);
  assert.equal(labelled(view, '编辑人物资料：测试资料1'), undefined);
  assert.ok(labelled(view, '编辑商品资料：测试资料2'));
  assert.equal(refreshes(), 1);
});

test('删除成功而导航库刷新失败时仍保持删除结果，不把成功显示成删除失败', async context => {
  context.mock.method(assetApi, 'removeProfile', async () => null);
  const { view, library, events } = await mount(context);
  library.refresh = async () => { throw new Error('刷新暂不可用'); };
  await click(labelled(view, '删除商品资料：测试资料2'));
  await click(button(view, '确认删除')); await flush();
  assert.equal(dialogs(view).length, 0);
  assert.equal(labelled(view, '编辑商品资料：测试资料2'), undefined);
  assert.equal(events.length, 1);
});

test('打开确认后账号凭据变化时不发送旧资料删除请求', async context => {
  let calls = 0;
  context.mock.method(assetApi, 'removeProfile', async () => { calls++; });
  const { view } = await mount(context);
  await click(labelled(view, '删除人物资料：测试资料1'));
  localStorage.setItem('vimix.token', 'another-account');
  await click(button(view, '确认删除')); await flush();
  assert.equal(calls, 0);
  assert.equal(dialogs(view).length, 0);
});
