import assert from 'node:assert/strict';
import { after, test } from 'node:test';
import { resolve } from 'node:path';
import { createMemoryHistory, createRouter } from 'vue-router';
import { createPinia } from 'pinia';
import { componentServer, mountComponent, click, textOf, settle } from './helpers/component-host.mjs';

const server = await componentServer(resolve(import.meta.dirname, '..'), { hoistStatic: false });
after(() => server.close());
const { default: AssetGrid } = await server.ssrLoadModule('/src/components/workbench/AssetGrid.vue');
const { default: ProfileGrid } = await server.ssrLoadModule('/src/components/workbench/ProfileGrid.vue');
const { default: SidePanel } = await server.ssrLoadModule('/src/components/workbench/SidePanel.vue');
const { useSession } = await server.ssrLoadModule('/src/stores/session.ts');
const { assetApi, creatorApi, referenceApi } = await server.ssrLoadModule('/src/api/modules.ts');
const { DRAG_MIME } = await server.ssrLoadModule('/src/components/canvas/elementTypes.ts');
const button = (view, label) => view.nodes().find(node => node.tag === 'button' && textOf(node).trim() === label);
const byLabel = (view, label) => view.nodes().find(node => node.props['aria-label'] === label);
const asset = (id, name = `素材 ${id}`, assetType = 'IMAGE') => ({ id, name, assetType, url: `/asset-${id}.png`, durationMs: null, textPreview: null });
const profile = (id, type = 'PERSON', name = `人物 ${id}`) => ({ profile: { id, profileType: type, name, description: '资料说明', factsText: '独立事实' },
  items: [{ assetId: 9, assetType: 'AUDIO', url: '/audio.mp3' }, { assetId: 10, assetType: 'IMAGE', url: '/portrait.png' }] });
const deferred = () => { let resolve; const promise = new Promise(yes => { resolve = yes; }); return { promise, resolve }; };
async function mount(context, component, extra = {}) {
  const pinia = createPinia(); const session = useSession(pinia); session.profile = { id: 502 };
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: '/:pathMatch(.*)*', component: { render: () => null } }] });
  await router.push('/workbench/8');
  const events = [];
  const view = await mountComponent(context, component, { selections: [], onToggle: (...args) => events.push(args), ...extra }, { plugins: [pinia, router] });
  return { view, events, session };
}
async function drag(node) {
  const writes = new Map(); let prevented = false;
  const dataTransfer = { setData: (type, value) => writes.set(type, value), effectAllowed: '' };
  await node.props.onDragstart({ dataTransfer, preventDefault() { prevented = true; } });
  return { writes, dataTransfer, prevented };
}

test('素材分页追加第40条之后内容，搜索向服务端提交并重新从第一页读取', async context => {
  const reads = [];
  context.mock.method(assetApi, 'list', async (type, keyword, page, pageSize) => {
    reads.push({ type, keyword, page, pageSize });
    return keyword ? { list: [asset(80, '搜索结果')], total: 1 }
      : { list: Array.from({ length: page === 1 ? 40 : 2 }, (_, i) => asset((page - 1) * 40 + i + 1)), total: 42 };
  });
  const { view } = await mount(context, AssetGrid);
  assert.ok(byLabel(view, '选择 素材 40')); assert.equal(byLabel(view, '选择 素材 41'), undefined);
  await click(button(view, '加载更多（已显示 40 / 42）'));
  assert.ok(byLabel(view, '选择 素材 42')); assert.ok(byLabel(view, '选择 素材 1'));
  assert.equal(view.nodes().filter(node => node.props.draggable === true).length, 42);
  byLabel(view, '搜索我的素材').props['onUpdate:modelValue'](' 搜索结果 ');
  await settle();
  await view.nodes().find(node => node.tag === 'form').props.onSubmit({ preventDefault() {} }); await settle();
  assert.ok(byLabel(view, '选择 搜索结果')); assert.equal(byLabel(view, '选择 素材 1'), undefined);
  assert.deepEqual(reads.map(row => [row.keyword, row.page, row.pageSize]), [['', 1, 40], ['', 2, 40], ['搜索结果', 1, 40]]);
});

test('素材可点击选用并按既有DragSource协议拖出，忙态阻止选用和拖出', async context => {
  context.mock.method(assetApi, 'list', async () => ({ list: [asset(8, '完整竖图')], total: 1 }));
  const { view, events } = await mount(context, AssetGrid);
  const tile = view.nodes().find(node => node.props.draggable === true);
  const transfer = await drag(tile);
  assert.deepEqual(JSON.parse(transfer.writes.get(DRAG_MIME)), { kind: 'ASSET', id: 8, type: 'IMAGE', name: '完整竖图', url: '/asset-8.png' });
  assert.equal(transfer.dataTransfer.effectAllowed, 'copy');
  assert.equal(view.nodes().find(node => node.tag === 'img').props.draggable, false);
  await click(byLabel(view, '选择 完整竖图')); assert.deepEqual(events, [[8, true]]);
  view.props.value = { ...view.props.value, selectionBusy: true, selections: [{ itemType: 'ASSET', itemId: 8 }] }; await settle();
  assert.equal(await click(byLabel(view, '移除 完整竖图')), false);
  assert.equal((await drag(view.nodes().find(node => node.props.class === 'resource-tile'))).prevented, true);
  assert.equal(events.length, 1);
});

test('失败可重试，换分类及换账号后的迟到素材不会覆盖当前列表', async context => {
  const pending = deferred(); let reads = 0;
  context.mock.method(assetApi, 'list', async type => {
    reads++; if (reads === 1) throw new Error('素材暂不可用');
    if (reads === 2) return pending.promise;
    return { list: [asset(reads, type === 'VIDEO' ? '新分类素材' : '新账号素材', type ?? 'IMAGE')], total: 1 };
  });
  const { view, session } = await mount(context, AssetGrid);
  assert.match(textOf(view.host), /素材暂不可用/);
  await click(button(view, '重试')); await click(button(view, '视频'));
  assert.match(textOf(view.host), /新分类素材/);
  pending.resolve({ list: [asset(90, '过时素材')], total: 1 }); await settle();
  assert.doesNotMatch(textOf(view.host), /过时素材/);
  session.profile = { id: 503 }; await settle(); assert.equal(reads, 4);
  session.profile = null; await settle(); assert.equal(byLabel(view, '选择 新分类素材'), undefined);
});

test('人物资料搜索可找到首40条之外内容，拖放保留PROFILE身份及首张图片而非音频封面', async context => {
  const rows = Array.from({ length: 42 }, (_, i) => profile(i + 1));
  context.mock.method(assetApi, 'profiles', async () => rows);
  const { view, events } = await mount(context, ProfileGrid, { type: 'PERSON' });
  assert.equal(byLabel(view, '选择 人物 42'), undefined);
  await click(button(view, '加载更多（已显示 40 / 42）')); assert.ok(byLabel(view, '选择 人物 42'));
  byLabel(view, '搜索人物资料').props['onUpdate:modelValue']('人物 42'); await settle();
  assert.equal(view.nodes().filter(node => node.props.draggable === true).length, 1);
  const transfer = await drag(view.nodes().find(node => node.props.draggable === true));
  assert.deepEqual(JSON.parse(transfer.writes.get(DRAG_MIME)), { kind: 'PROFILE', id: 42, type: 'PERSON', name: '人物 42', url: '/portrait.png' });
  await click(byLabel(view, '选择 人物 42')); assert.deepEqual(events, [[42, true]]);
});

test('切换人物商品和删除事件刷新目录，旧响应及登出不恢复资料', async context => {
  const pending = deferred(); let reads = 0;
  context.mock.method(assetApi, 'profiles', async type => {
    if (++reads === 1) return pending.promise;
    return reads === 2 ? [profile(61, type, '当前商品')] : [];
  });
  const { view, session } = await mount(context, ProfileGrid, { type: 'PERSON' });
  view.props.value = { ...view.props.value, type: 'PRODUCT' }; await settle();
  pending.resolve([profile(51, 'PERSON', '旧人物')]); await settle();
  assert.match(textOf(view.host), /当前商品/); assert.doesNotMatch(textOf(view.host), /旧人物/);
  view.windowEvent('vimix:profile-deleted'); await settle();
  assert.equal(reads, 3); assert.doesNotMatch(textOf(view.host), /当前商品/);
  session.profile = null; await settle(); assert.equal(reads, 3);
});

test('右侧人物商品独立于博主资料，沿用PROFILE选用事件并在博主切换时保留资源标签', async context => {
  context.mock.method(assetApi, 'list', async () => ({ list: [], total: 0 }));
  context.mock.method(assetApi, 'profiles', async type => [profile(type === 'PERSON' ? 71 : 72, type, type === 'PERSON' ? '我的人物' : '我的商品')]);
  context.mock.method(referenceApi, 'list', async () => ({ list: [], total: 0 }));
  context.mock.method(creatorApi, 'rules', async () => []);
  context.mock.method(creatorApi, 'transcripts', async () => []);
  const { view, events } = await mount(context, SidePanel, { creator: null, mode: 'SAME_STYLE', referenceVideoId: null, ruleVersionId: null });
  await click(button(view, '人物')); await click(byLabel(view, '选择 我的人物'));
  assert.deepEqual(events, [['PROFILE', 71, true]]);
  await click(button(view, '商品'));
  view.props.value = { ...view.props.value, creator: { id: 3, nickname: '更换博主', tags: [] } }; await settle();
  assert.equal(button(view, '商品').props['aria-selected'], true); assert.ok(byLabel(view, '选择 我的商品'));
  await click(byLabel(view, '选择 我的商品')); assert.deepEqual(events.at(-1), ['PROFILE', 72, true]);
});
