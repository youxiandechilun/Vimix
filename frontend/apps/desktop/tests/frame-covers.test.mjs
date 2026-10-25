import assert from 'node:assert/strict';
import { after, test } from 'node:test';
import { resolve } from 'node:path';
import { effectScope, h, provide, ref } from 'vue';
import { NodeIdInjection, useVueFlow } from '@vue-flow/core';
import { createPinia } from 'pinia';
import { createMemoryHistory, createRouter } from 'vue-router';
import { componentServer, mountComponent, click, settle } from './helpers/component-host.mjs';

const server = await componentServer(resolve(import.meta.dirname, '..'), { hoistStatic: false });
after(() => server.close());
const { useFrames } = await server.ssrLoadModule('/src/composables/useFrames.ts');
const { referenceApi } = await server.ssrLoadModule('/src/api/modules.ts');
const { default: FrameThumbnail } = await server.ssrLoadModule('/src/components/common/FrameThumbnail.vue');
const { default: AnalysisReportPage } = await server.ssrLoadModule('/src/pages/references/AnalysisReportPage.vue');
const { default: ShotNode } = await server.ssrLoadModule('/src/components/canvas/ShotNode.vue');
const { default: ElementNode } = await server.ssrLoadModule('/src/components/canvas/ElementNode.vue');
const frame = (id, sec) => ({ atMs: Math.round(sec * 1000), url: `https://example.test/frames/${id}/${Math.round(sec * 1000)}?sig=stable` });
const deferred = () => { let resolve; const promise = new Promise(done => { resolve = done; }); return { promise, resolve }; };
const mount = (context, id, times) => {
  const scope = effectScope(); context.after(() => scope.stop());
  return { scope, state: scope.run(() => useFrames(id, times)) };
};
const flush = async () => { await settle(); await settle(); await settle(); };

test('一百个片段分成40/40/20串行请求，按atMs映射乱序响应，不截断后续封面', async context => {
  const calls = []; let active = 0; let maxActive = 0;
  context.mock.method(referenceApi, 'frames', async (id, times, signal) => {
    calls.push(times); active++; maxActive = Math.max(maxActive, active);
    assert.equal(signal.aborted, false);
    await settle(); active--;
    return times.map(sec => frame(id, sec)).reverse();
  });
  const times = Array.from({ length: 100 }, (_, i) => i * 2 + .2);
  const { state } = mount(context, ref(24), ref(times));
  await flush();
  assert.deepEqual(calls.map(batch => batch.length), [40, 40, 20]);
  assert.equal(maxActive, 1);
  for (const sec of [times[0], times[39], times[40], times[99]]) assert.equal(state.at(sec), frame(24, sec).url);
  assert.equal(state.preview(times[99]).status, 'loading', '签名成功尚不代表图片加载成功');
});

test('毫秒归一去重、过滤非法时刻；同一时间表重建不重复请求', async context => {
  const calls = [];
  context.mock.method(referenceApi, 'frames', async (id, times) => { calls.push(times); return times.map(sec => frame(id, sec)); });
  const times = ref([0, .20001, .20002, -1, NaN, Infinity]);
  const { state } = mount(context, ref(24), times);
  await flush();
  assert.deepEqual(calls, [[0, .2]]);
  times.value = [0, .20002]; await flush();
  assert.equal(calls.length, 1);
  assert.equal(state.at(.20001), frame(24, .2).url);
});

test('中间批次失败仍继续后续批次；只重试失败时刻并保留已经成功的封面', async context => {
  let fail = true; const calls = [];
  context.mock.method(referenceApi, 'frames', async (id, times) => {
    calls.push(times);
    if (fail && times[0] === 40) throw new Error('网络暂不可用');
    return times.map(sec => frame(id, sec));
  });
  const { state } = mount(context, ref(24), ref(Array.from({ length: 81 }, (_, i) => i)));
  await flush();
  state.preview(0).loaded();
  assert.equal(state.failedCount.value, 40);
  assert.equal(state.at(80), frame(24, 80).url);
  fail = false; await state.retry();
  assert.deepEqual(calls.map(batch => batch.length), [40, 40, 1, 40]);
  assert.equal(state.failedCount.value, 0);
  assert.equal(state.preview(0).status, 'ready');
  assert.equal(new URL(state.at(40)).searchParams.get('previewAttempt'), '2');
});

test('省略响应时刻不让相邻封面错位，缺失项明确失败并允许单独重试', async context => {
  const calls = [];
  context.mock.method(referenceApi, 'frames', async (id, times) => {
    calls.push(times);
    return times.filter(sec => calls.length > 1 || sec !== 1).map(sec => frame(id, sec)).reverse();
  });
  const { state } = mount(context, ref(24), ref([0, 1, 2]));
  await flush();
  assert.equal(state.at(1), null);
  assert.equal(state.preview(1).status, 'failed');
  assert.equal(state.at(2), frame(24, 2).url);
  await state.retry(1);
  assert.deepEqual(calls, [[0, 1, 2], [1]]);
  assert.match(state.at(1), /\/1000\?/);
});

test('切换视频会取消旧请求和剩余批次，旧响应与旧图片事件均不能覆盖当前帧', async context => {
  const old = deferred(); const calls = []; let oldSignal;
  context.mock.method(referenceApi, 'frames', async (id, times, signal) => {
    calls.push(id);
    if (id === 24) { oldSignal = signal; return old.promise; }
    return times.map(sec => frame(id, sec));
  });
  const id = ref(24);
  const { state } = mount(context, id, ref(Array.from({ length: 42 }, (_, i) => i)));
  const oldPreview = state.preview(0);
  id.value = 25; await flush();
  assert.equal(oldSignal.aborted, true);
  assert.deepEqual(calls, [24, 25, 25]);
  old.resolve([frame(24, 0)]); await flush(); oldPreview.failed();
  assert.equal(state.at(0), frame(25, 0).url);
  assert.equal(state.preview(0).status, 'loading');
});

test('卸载后中止请求，不继续下一批，也不发布迟到的结果', async context => {
  const pending = deferred(); let signal; let calls = 0;
  context.mock.method(referenceApi, 'frames', async (id, times, currentSignal) => { signal = currentSignal; calls++; return pending.promise; });
  const { scope, state } = mount(context, ref(24), ref(Array.from({ length: 42 }, (_, i) => i)));
  scope.stop(); assert.equal(signal.aborted, true);
  pending.resolve([frame(24, 0)]); await flush();
  assert.equal(calls, 1);
  assert.equal(state.at(0), null);
});

test('实际img失败显示紧凑重试按钮，重新签名后加载成功才记为ready，旧错误不影响新尝试', async context => {
  const calls = [];
  context.mock.method(referenceApi, 'frames', async (id, times) => { calls.push(times); return times.map(sec => frame(id, sec)); });
  let state;
  const component = { setup() { state = useFrames(ref(24), ref([.2]));
    return () => h(FrameThumbnail, { frame: state.preview(.2), label: '片段 41 封面' }); } };
  const view = await mountComponent(context, component, {}); await flush();
  let image = view.nodes().find(node => node.tag === 'img');
  assert.equal(image.props.loading, 'lazy');
  const oldError = image.props.onError;
  oldError(); await flush();
  const retry = view.nodes().find(node => node.props['aria-label'] === '重试片段 41 封面');
  assert.ok(retry); assert.equal(state.failedCount.value, 1);
  await click(retry); await flush();
  assert.deepEqual(calls, [[.2], [.2]]);
  image = view.nodes().find(node => node.tag === 'img');
  assert.match(image.props.src, /previewAttempt=2/);
  oldError(); await flush();
  assert.equal(state.preview(.2).status, 'loading');
  image.props.onLoad(); await flush();
  assert.equal(state.preview(.2).status, 'ready');
  assert.equal(state.failedCount.value, 0);
  assert.equal(view.nodes().find(node => node.props['aria-label'] === '重试片段 41 封面'), undefined);
});

test('已成功封面重新挂载后真实加载失败仍能重试，不因历史ready状态忽略新错误', async context => {
  const calls = [];
  context.mock.method(referenceApi, 'frames', async (id, times) => { calls.push(times); return times.map(sec => frame(id, sec)); });
  const shown = ref(true); let state;
  const component = { setup() {
    state = useFrames(ref(24), ref([.2]));
    return () => shown.value ? h(FrameThumbnail, { frame: state.preview(.2), label: '片段 41 封面' }) : null;
  } };
  const view = await mountComponent(context, component, {}); await flush();
  const originalImage = view.nodes().find(node => node.tag === 'img');
  originalImage.props.onLoad(); await flush();
  assert.equal(state.preview(.2).status, 'ready');
  shown.value = false; await flush();
  shown.value = true; await flush();
  const remountedImage = view.nodes().find(node => node.tag === 'img');
  assert.notEqual(remountedImage, originalImage);
  assert.equal(remountedImage.props.src, originalImage.props.src);
  remountedImage.props.onError(); await flush();
  assert.equal(state.preview(.2).status, 'failed');
  const retry = view.nodes().find(node => node.props['aria-label'] === '重试片段 41 封面');
  assert.ok(retry); await click(retry); await flush();
  assert.deepEqual(calls, [[.2], [.2]]);
  const retriedImage = view.nodes().find(node => node.tag === 'img');
  assert.match(retriedImage.props.src, /previewAttempt=2/);
  remountedImage.props.onError(); await flush();
  assert.equal(state.preview(.2).status, 'loading', '旧加载尝试的事件仍不能覆盖重试');
  retriedImage.props.onLoad(); await flush();
  assert.equal(state.preview(.2).status, 'ready');
});

test('同一时刻被片段和证据同时引用时，后加载图片真实失败也会显示重试', async context => {
  context.mock.method(referenceApi, 'frames', async (id, times) => times.map(sec => frame(id, sec)));
  let state;
  const component = { setup() {
    state = useFrames(ref(24), ref([.2]));
    return () => h('div', [h(FrameThumbnail, { frame: state.preview(.2), label: '片段封面' }),
      h(FrameThumbnail, { frame: state.preview(.2), label: '证据封面' })]);
  } };
  const view = await mountComponent(context, component, {}); await flush();
  const first = view.nodes().find(node => node.tag === 'img' && node.props.alt === '片段封面');
  first.props.onLoad(); await flush();
  assert.equal(state.preview(.2).status, 'ready');
  const second = view.nodes().find(node => node.tag === 'img' && node.props.alt === '证据封面');
  second.props.onError(); await flush();
  assert.equal(state.preview(.2).status, 'failed');
  assert.ok(view.nodes().find(node => node.props['aria-label'] === '重试证据封面'));
});

test('分析报告一百个片段和独立证据时刻都有封面，41至100不再被页面截断', async context => {
  const requested = [];
  const version = { id: 13, referenceVideoId: 24, versionNo: 1, status: 'COMPLETE', summary: '隔离分析摘要' };
  context.mock.method(referenceApi, 'get', async () => ({ id: 24, title: '隔离长视频', sourceAuthorName: '隔离作者',
    creatorId: null, coverUrl: null, mediaUrl: 'https://example.test/media.mp4', durationMs: 350000 }));
  context.mock.method(referenceApi, 'analyses', async () => ({ versions: [version], latestTask: null }));
  context.mock.method(referenceApi, 'analysis', async () => ({ row: version, report: {
    coverage: '隔离覆盖说明', shots: Array.from({ length: 100 }, (_, i) => ({ startSec: i * 3, endSec: (i + 1) * 3 })),
    findings: [{ basis: 'OBSERVED', claim: '独立证据', evidence: '05:20' }],
  } }));
  context.mock.method(referenceApi, 'frames', async (id, times) => {
    requested.push(times); return times.map(sec => frame(id, sec));
  });
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: '/references/:videoId/report', component: { render: () => null } },
    { path: '/:pathMatch(.*)*', component: { render: () => null } }] });
  await router.push('/references/24/report');
  const view = await mountComponent(context, AnalysisReportPage, {}, { plugins: [createPinia(), router] }); await flush();
  assert.deepEqual(requested.map(batch => batch.length), [40, 40, 21]);
  for (const sec of [120.2, 297.2, 320.2]) {
    assert.ok(view.nodes().find(node => node.tag === 'img' && node.props.src === frame(24, sec).url), `${sec}秒封面应被实际渲染`);
  }
  const image = view.nodes().find(node => node.tag === 'img' && node.props.alt === '片段 41 封面');
  image.props.onError(); await flush();
  assert.ok(view.nodes().find(node => node.props['aria-label'] === '重试片段 41 封面'));
});

test('元素画布镜头和元素卡片都展示时间对应封面，真实图片失败可单独原位重试', async context => {
  const calls = [];
  context.mock.method(referenceApi, 'frames', async (id, times) => { calls.push(times); return times.map(sec => frame(id, sec)); });
  const element = { element: { id: 'person-1', type: 'CHARACTER', name: '隔离人物', description: '隔离元素', shots: [41] },
    action: 'KEEP', replacement: null, stale: false };
  const component = { setup() {
    useVueFlow('frame-node-test').addNodes([{ id: 'preview-node', position: { x: 0, y: 0 }, data: {} }]);
    provide(NodeIdInjection, 'preview-node');
    const state = useFrames(ref(24), ref([187, 300]));
    return () => h('div', [h(ShotNode, { data: { no: 41, start: 186, end: 201, frame: state.preview(187), caption: null } }),
      h(ElementNode, { data: { view: element, frame: state.preview(300), active: false, onDropSource() {} } })]);
  } };
  const view = await mountComponent(context, component, {}); await flush();
  assert.ok(view.nodes().find(node => node.tag === 'img' && node.props.src === frame(24, 187).url));
  const elementImage = view.nodes().find(node => node.tag === 'img' && node.props.src === frame(24, 300).url);
  assert.ok(elementImage);
  elementImage.props.onError(); await flush();
  const retry = view.nodes().find(node => node.props['aria-label'] === '重试隔离人物封面');
  assert.ok(retry); await click(retry); await flush();
  assert.deepEqual(calls, [[187, 300], [300]]);
  assert.ok(view.nodes().find(node => node.tag === 'img' && node.props.src === frame(24, 187).url));
  assert.ok(view.nodes().find(node => node.tag === 'img' && /300000.*previewAttempt=2/.test(node.props.src)));
});
