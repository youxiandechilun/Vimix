import assert from 'node:assert/strict';
import { after, test } from 'node:test';
import { resolve } from 'node:path';
import { createPinia } from 'pinia';
import { createMemoryHistory, createRouter } from 'vue-router';
import { componentServer, mountComponent, click, textOf, settle } from './helpers/component-host.mjs';

const server = await componentServer(resolve(import.meta.dirname, '..'), { hoistStatic: false });
after(() => server.close());
const { default: CreatorProfilePanel } = await server.ssrLoadModule('/src/components/workbench/CreatorProfilePanel.vue');
const { default: SidePanel } = await server.ssrLoadModule('/src/components/workbench/SidePanel.vue');
const { creatorApi, referenceApi, assetApi, modelApi, workbenchApi } = await server.ssrLoadModule('/src/api/modules.ts');
const { useSession } = await server.ssrLoadModule('/src/stores/session.ts');
const creator = (id = 3, extra = {}) => ({ id, nickname: `博主 ${id}`, signature: '真实保存的简介', homeUrl: 'https://example.test/creator', avatarUrl: null,
  followerCount: 12500, videoCount: null, category: '生活记录', syncStatus: 'DONE', syncedAt: '2026-10-25T03:00:00Z', isDev: false,
  referenceCount: 12, analyzedCount: 8, ruleCount: 2, tags: ['日常'], ...extra });
const detail = value => ({ creator: value, syncJobs: [], series: ['城市日常'] });
const button = (view, label) => view.nodes().find(node => node.tag === 'button' && textOf(node).trim() === label);
const deferred = () => { let resolve; let reject; const promise = new Promise((yes, no) => { resolve = yes; reject = no; }); return { promise, resolve, reject }; };
const flush = async () => { await settle(); await settle(); };

async function mount(context, value = creator()) {
  const pinia = createPinia(); const session = useSession(pinia); session.profile = { id: 8201 };
  const view = await mountComponent(context, CreatorProfilePanel, { creator: value }, { plugins: [pinia] });
  return { view, session };
}

test('资料面板只读展示博主详情，缺少计数显示未获取而不填0', async context => {
  const reads = [];
  context.mock.method(creatorApi, 'get', async id => { reads.push(id); return detail(creator(id)); });
  const { view } = await mount(context);
  assert.deepEqual(reads, [3]);
  assert.match(textOf(view.host), /真实保存的简介/);
  assert.match(textOf(view.host), /1.3万/);
  assert.match(textOf(view.host), /主页作品未获取/);
  assert.match(textOf(view.host), /已收录视频12/);
  assert.match(textOf(view.host), /创作规则2/);
  assert.match(textOf(view.host), /城市日常/);
  assert.ok(button(view, '返回创作资料'));
});

test('加载与刷新失败仍保留已有资料，显示原因并允许原地重试', async context => {
  const pending = deferred(); let reads = 0;
  context.mock.method(creatorApi, 'get', async id => ++reads === 1 ? pending.promise : detail(creator(id, { signature: '刷新后的简介' })));
  const { view } = await mount(context);
  assert.match(textOf(view.host), /正在读取博主资料/);
  assert.match(textOf(view.host), /真实保存的简介/);
  pending.reject(new Error('详情服务暂时不可用')); await flush();
  assert.match(textOf(view.host), /资料刷新失败：详情服务暂时不可用/);
  assert.match(textOf(view.host), /真实保存的简介/);
  await click(button(view, '重新加载')); await flush();
  assert.equal(reads, 2);
  assert.match(textOf(view.host), /刷新后的简介/);
  assert.doesNotMatch(textOf(view.host), /详情服务暂时不可用/);
});

test('无博主不发请求，切换博主后的旧响应不会覆盖当前资料', async context => {
  const pending = deferred(); const reads = [];
  context.mock.method(creatorApi, 'get', async id => { reads.push(id); return id === 3 ? pending.promise : detail(creator(id)); });
  const { view } = await mount(context, null);
  assert.deepEqual(reads, []);
  assert.match(textOf(view.host), /尚未选择博主/);
  view.props.value = { creator: creator(3) }; await flush();
  view.props.value = { creator: creator(4) }; await flush();
  pending.resolve(detail(creator(3, { signature: '旧博主迟到内容' }))); await flush();
  assert.match(textOf(view.host), /博主 4/);
  assert.doesNotMatch(textOf(view.host), /旧博主迟到内容/);
  assert.deepEqual(reads, [3, 4]);
});

test('同博主已读详情在摘要更新后刷新失败仍保留，包含已保存系列', async context => {
  let reads = 0;
  context.mock.method(creatorApi, 'get', async id => {
    if (++reads > 1) throw new Error('详情刷新暂不可用');
    return { ...detail(creator(id, { signature: '已读的详细简介' })), series: ['已读系列'] };
  });
  const { view } = await mount(context);
  view.props.value = { creator: creator(3, { signature: '摘要新值' }) }; await flush();
  assert.equal(reads, 2);
  assert.match(textOf(view.host), /已读的详细简介/);
  assert.match(textOf(view.host), /已读系列/);
  assert.match(textOf(view.host), /详情刷新暂不可用/);
});

test('换账号清掉旧展示，迟到结果和登出后的读取均不能恢复旧资料', async context => {
  const pending = [deferred(), deferred()]; let reads = 0;
  context.mock.method(creatorApi, 'get', async () => pending[reads++].promise);
  const { view, session } = await mount(context);
  session.profile = { id: 8202 }; await flush();
  assert.doesNotMatch(textOf(view.host), /真实保存的简介/);
  pending[0].resolve(detail(creator(3, { signature: '旧账号迟到详情' }))); await flush();
  assert.doesNotMatch(textOf(view.host), /旧账号迟到详情/);
  session.profile = null; await flush();
  pending[1].resolve(detail(creator(3, { signature: '退出后迟到详情' }))); await flush();
  assert.equal(reads, 2);
  assert.doesNotMatch(textOf(view.host), /退出后迟到详情|真实保存的简介/);
});

async function mountSide(context, extra = {}) {
  const pinia = createPinia(); useSession(pinia).profile = { id: 8203 };
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: '/:pathMatch(.*)*', component: { render: () => null } }] });
  await router.push('/workbench/8');
  const writes = [], events = [], reads = [];
  context.mock.method(creatorApi, 'get', async id => { reads.push(id); return detail(creator(id)); });
  context.mock.method(creatorApi, 'rules', async () => []);
  context.mock.method(creatorApi, 'transcripts', async () => [{ referenceVideoId: 11, analysisId: 51, title: '文案来源', versionNo: 1, text: '真实口播内容', truncated: false }]);
  context.mock.method(referenceApi, 'list', async () => ({ list: [], total: 0 }));
  context.mock.method(referenceApi, 'get', async id => ({ id, title: '参考视频', durationMs: 3000, coverUrl: null, mediaUrl: null }));
  context.mock.method(referenceApi, 'analyses', async () => ({ versions: [], latestTask: null }));
  context.mock.method(modelApi, 'preferences', async () => []);
  context.mock.method(assetApi, 'list', async () => ({ list: [{ id: 91, assetType: 'TEXT', name: '原有素材', textPreview: '素材内容', url: null }], total: 1 }));
  for (const [api, action] of [[creatorApi, 'sync'], [referenceApi, 'startAnalysis'], [workbenchApi, 'create']]) context.mock.method(api, action, async () => { writes.push(action); });
  const view = await mountComponent(context, SidePanel, { creator: creator(), mode: 'SAME_STYLE', selections: [], referenceVideoId: null, ruleVersionId: null,
    onViewCreator: () => events.push('open'), onCloseCreatorProfile: () => events.push('back'), ...extra }, { plugins: [pinia, router] });
  await flush();
  return { view, router, writes, events, reads };
}

test('右栏查看资料不跳转，返回保留文案页签和下区素材，不触发写请求', async context => {
  const { view, router, writes, events, reads } = await mountSide(context);
  await click(button(view, '视频文案'));
  const asset = view.nodes().find(node => node.props['aria-label'] === '选择 原有素材');
  await click(button(view, '查看博主资料'));
  assert.deepEqual(events, ['open']);
  assert.equal(router.currentRoute.value.fullPath, '/workbench/8');
  view.props.value = { ...view.props.value, creatorProfileOpen: true }; await flush();
  const materials = view.nodes().find(node => node.props.class === 'materials-view');
  assert.equal(materials.props.hidden, true); assert.equal(materials.props.inert, true);
  assert.match(textOf(view.host), /真实保存的简介/);
  assert.deepEqual(reads, [3]);
  await click(button(view, '返回创作资料'));
  view.props.value = { ...view.props.value, creatorProfileOpen: false }; await flush();
  assert.equal(button(view, '视频文案').props['aria-selected'], true);
  assert.match(textOf(view.host), /真实口播内容/);
  assert.equal(view.nodes().find(node => node.props['aria-label'] === '选择 原有素材'), asset);
  assert.deepEqual(events, ['open', 'back']); assert.deepEqual(writes, []);
});

test('资料视图隐藏参考区但不卸载，返回保留链接草稿和参考选择状态', async context => {
  const { view, writes } = await mountSide(context, { mode: 'REFERENCE', referenceVideoId: 11, pickingReference: true });
  const input = view.nodes().find(node => node.props['aria-label'] === '参考视频链接');
  input.props['onUpdate:modelValue']('https://example.test/unsent-reference'); await flush();
  view.props.value = { ...view.props.value, creatorProfileOpen: true }; await flush();
  view.props.value = { ...view.props.value, creatorProfileOpen: false }; await flush();
  const restored = view.nodes().find(node => node.props['aria-label'] === '参考视频链接');
  assert.equal(restored, input);
  assert.equal(restored.value, 'https://example.test/unsent-reference');
  assert.ok(button(view, '取消更换')); assert.deepEqual(writes, []);
});
