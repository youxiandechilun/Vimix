import assert from 'node:assert/strict';
import { after, test } from 'node:test';
import { resolve } from 'node:path';
import { createPinia } from 'pinia';
import { createMemoryHistory, createRouter } from 'vue-router';
import { componentServer, mountComponent, click, textOf, settle } from './helpers/component-host.mjs';

const server = await componentServer(resolve(import.meta.dirname, '..'), { hoistStatic: false });
after(() => server.close());
const { default: ReferenceSection } = await server.ssrLoadModule('/src/components/workbench/ReferenceSection.vue');
const { default: ReferenceBrief } = await server.ssrLoadModule('/src/components/workbench/ReferenceBrief.vue');
const { referenceApi, modelApi } = await server.ssrLoadModule('/src/api/modules.ts');
const { useSession } = await server.ssrLoadModule('/src/stores/session.ts');
const video = id => ({ id, title: `参考视频 ${id}`, analysisStatus: 'DONE', coverUrl: null, mediaUrl: null,
  sourceAuthorName: '隔离示例作者', publishedAt: null, likeCount: 0, durationMs: 6000 });
const deferred = () => { let resolve; let reject; const promise = new Promise((yes, no) => { resolve = yes; reject = no; }); return { promise, resolve, reject }; };
const button = (view, label) => view.nodes().find(node => node.tag === 'button' && textOf(node).trim() === label);
const candidate = (view, id) => view.nodes().find(node => node.tag === 'button' && node.props.class === 'pick' && textOf(node).includes(`参考视频 ${id}`));
const flush = async () => { await settle(); await settle(); };

function reads(context) {
  context.mock.method(referenceApi, 'get', async id => video(id));
  context.mock.method(referenceApi, 'list', async () => ({ list: [video(11), video(12)], total: 2 }));
  context.mock.method(referenceApi, 'analyses', async id => ({ versions: [{ id: id * 10 }], latestTask: null }));
  context.mock.method(referenceApi, 'analysis', async id => ({ row: { id, referenceVideoId: id / 10 }, report: { shots: [] } }));
  context.mock.method(referenceApi, 'frames', async () => []);
}

async function mount(context, extra = {}) {
  const events = [];
  const pinia = createPinia();
  useSession(pinia).profile = { id: 8791 };
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: '/:pathMatch(.*)*', component: { render: () => null } }] });
  await router.push('/workbench/8');
  const view = await mountComponent(context, ReferenceSection, { referenceVideoId: 11, creator: null,
    onPick: id => events.push(['pick', id]), onChangeReference: () => events.push(['change']), onCancel: () => events.push(['cancel']),
    onAnalysisCompleted: () => events.push(['analyzed']), ...extra }, { plugins: [pinia, router] });
  await flush();
  return { view, events, session: useSession(pinia) };
}

test('右栏更换只请求打开选择区，不发送清空参考的pick(0)，取消不会提交替换', async context => {
  reads(context);
  const { view, events } = await mount(context);
  await click(button(view, '更换参考'));
  assert.deepEqual(events, [['change']]);
  view.props.value = { ...view.props.value, picking: true };
  await flush();
  assert.ok(candidate(view, 12));
  await click(button(view, '取消更换'));
  assert.deepEqual(events, [['change'], ['cancel']]);
  view.props.value = { ...view.props.value, picking: false };
  await flush();
  assert.ok(button(view, '更换参考'));
  assert.equal(candidate(view, 12), undefined);
  assert.match(textOf(view.host), /参考视频 11/);
});

test('顶部摘要切换参考会立即清旧数据，旧视频迟到不会覆盖新视频', async context => {
  const old = deferred();
  context.mock.method(referenceApi, 'get', async id => id === 11 ? old.promise : video(id));
  const pinia = createPinia(); useSession(pinia).profile = { id: 8791 };
  const view = await mountComponent(context, ReferenceBrief, { referenceVideoId: 11, replaceMode: 'NONE' }, { plugins: [pinia] });
  view.props.value = { referenceVideoId: 12, replaceMode: 'NONE' };
  await flush();
  assert.match(textOf(view.host), /参考视频 12/);
  old.resolve(video(11)); await flush();
  assert.match(textOf(view.host), /参考视频 12/);
  assert.doesNotMatch(textOf(view.host), /参考视频 11/);
});

test('旧参考读取晚到不恢复原视频，也不继续读取其分析', async context => {
  reads(context);
  const old = deferred(); const analyzed = [];
  context.mock.method(referenceApi, 'get', async id => id === 11 ? old.promise : video(id));
  context.mock.method(referenceApi, 'analyses', async id => { analyzed.push(id); return { versions: [{ id: id * 10 }], latestTask: null }; });
  const { view } = await mount(context);
  view.props.value = { ...view.props.value, referenceVideoId: 12 };
  await flush();
  old.resolve(video(11)); await flush();
  assert.match(textOf(view.host), /参考视频 12/);
  assert.doesNotMatch(textOf(view.host), /参考视频 11/);
  assert.deepEqual(analyzed, [12]);
});

test('旧分析报告晚到不覆盖当前视频关键片段', async context => {
  reads(context);
  const old = deferred();
  context.mock.method(referenceApi, 'analysis', async id => id === 110 ? old.promise : { row: { id, referenceVideoId: 12 }, report: { shots: [{ startSec: 0, subject: '新视频关键片段' }] } });
  const { view } = await mount(context);
  view.props.value = { ...view.props.value, referenceVideoId: 12 };
  await flush();
  old.resolve({ row: { id: 110, referenceVideoId: 11 }, report: { shots: [{ startSec: 0, subject: '旧视频迟到片段' }] } });
  await flush();
  assert.match(textOf(view.host), /新视频关键片段/);
  assert.doesNotMatch(textOf(view.host), /旧视频迟到片段/);
});

test('旧参考抽帧晚到不把新视频关键片段替换成旧缩略图', async context => {
  reads(context);
  const oldFrames = deferred();
  context.mock.method(referenceApi, 'analysis', async id => ({ row: { id }, report: { shots: [{ startSec: 0, subject: `视频片段 ${id}` }] } }));
  context.mock.method(referenceApi, 'frames', async id => id === 11 ? oldFrames.promise : [{ atMs: 200, url: 'https://example.test/new-frame.jpg' }]);
  const { view } = await mount(context);
  view.props.value = { ...view.props.value, referenceVideoId: 12 };
  await flush();
  oldFrames.resolve([{ atMs: 200, url: 'https://example.test/old-frame.jpg' }]); await flush();
  assert.ok(view.nodes().some(node => node.tag === 'img' && node.props.src === 'https://example.test/new-frame.jpg'));
  assert.equal(view.nodes().some(node => node.tag === 'img' && node.props.src === 'https://example.test/old-frame.jpg'), false);
});

test('关键片段展示全部镜头时会请求全部封面，不再只加载前12张', async context => {
  reads(context);
  const requested = [];
  context.mock.method(referenceApi, 'analysis', async () => ({ report: { shots: Array.from({ length: 81 }, (_, i) => ({ startSec: i, subject: `片段 ${i + 1}` })) } }));
  context.mock.method(referenceApi, 'frames', async (id, times) => {
    requested.push(times);
    return times.map(sec => ({ atMs: Math.round(sec * 1000), url: `https://example.test/frame/${sec}` }));
  });
  const { view } = await mount(context); await flush();
  assert.deepEqual(requested.map(batch => batch.length), [40, 40, 1]);
  assert.ok(view.nodes().find(node => node.tag === 'img' && node.props.src === 'https://example.test/frame/80.2'));
});

test('参考视频和候选读取失败可原地重试，错误不伪装为空库', async context => {
  reads(context);
  let failVideo = true; let failList = true;
  context.mock.method(referenceApi, 'get', async id => { if (failVideo) throw new Error('视频加载失败'); return video(id); });
  context.mock.method(referenceApi, 'list', async () => { if (failList) throw new Error('候选读取失败'); return { list: [video(12)], total: 1 }; });
  const { view } = await mount(context);
  assert.match(textOf(view.host), /视频加载失败/);
  failVideo = false;
  await click(button(view, '重新加载')); await flush();
  assert.match(textOf(view.host), /参考视频 11/);
  view.props.value = { ...view.props.value, picking: true };
  await flush();
  assert.match(textOf(view.host), /候选读取失败/);
  assert.doesNotMatch(textOf(view.host), /参考视频库为空/);
  failList = false;
  await click(button(view, '重新加载')); await flush();
  assert.ok(candidate(view, 12));
});

test('取消更换后迟到的链接解析不再选择新参考；当前参考播放读取晚到也不改新视频', async context => {
  reads(context);
  const parse = deferred(); const media = deferred();
  context.mock.method(referenceApi, 'add', async () => parse.promise);
  context.mock.method(referenceApi, 'playback', async () => media.promise);
  const { view, events } = await mount(context, { picking: true });
  const input = view.nodes().find(node => node.props['aria-label'] === '参考视频链接');
  input.props['onUpdate:modelValue']('https://example.test/video');
  await settle();
  await click(button(view, '解析'));
  view.props.value = { ...view.props.value, picking: false };
  await flush();
  parse.resolve(video(12)); await flush();
  assert.deepEqual(events, []);
  await click(button(view, '播放原视频'));
  view.props.value = { ...view.props.value, referenceVideoId: 12 };
  await flush();
  media.resolve({ url: 'https://example.test/old-video.mp4' }); await flush();
  assert.match(textOf(view.host), /参考视频 12/);
  assert.equal(view.nodes().some(node => node.tag === 'video'), false);
});

test('播放使用即时播放地址，失败仅自动刷新一次，不等待完整文件下载', async context => {
  reads(context);
  const calls = [];
  context.mock.method(referenceApi, 'fetchMedia', async () => { throw new Error('播放不能下载完整文件'); });
  context.mock.method(referenceApi, 'playback', async (id, refresh, signal) => {
    calls.push({ id, refresh, signal });
    return { url: `https://example.test/play-${calls.length}.mp4` };
  });
  const { view } = await mount(context);
  await click(button(view, '播放原视频'));
  assert.equal(calls.length, 1);
  assert.equal(calls[0].refresh, false);
  view.nodes().find(node => node.tag === 'video').props.onError(); await flush();
  assert.equal(calls.length, 2);
  assert.equal(calls[1].refresh, true);
  view.nodes().find(node => node.tag === 'video').props.onError(); await flush();
  assert.equal(calls.length, 2);
  assert.match(textOf(view.host), /视频暂未加载成功，请重试播放/);
  await click(button(view, '重试播放')); await flush();
  assert.equal(calls.length, 3);
});

test('账号切换立即清旧参考并中止播放，迟到的旧账号视频和候选不能回填', async context => {
  reads(context);
  const oldVideo = deferred(); const oldCandidates = deferred(); const oldPlayback = deferred();
  let videoReads = 0; let candidateReads = 0; let playbackSignal;
  context.mock.method(referenceApi, 'get', async id => ++videoReads === 1 ? oldVideo.promise : { ...video(id), title: '新账号可访问参考' });
  context.mock.method(referenceApi, 'list', async () => ++candidateReads === 1 ? oldCandidates.promise : { list: [{ ...video(12), title: '新账号候选' }], total: 1 });
  context.mock.method(referenceApi, 'playback', async (_id, _refresh, signal) => { playbackSignal = signal; return oldPlayback.promise; });
  const { view, session } = await mount(context, { picking: true });
  session.profile = { id: 8793 };
  assert.doesNotMatch(textOf(view.host), /参考视频 11/);
  await flush();
  oldVideo.resolve({ ...video(11), title: '旧账号迟到参考' });
  oldCandidates.resolve({ list: [{ ...video(11), title: '旧账号迟到候选' }], total: 1 });
  await flush();
  assert.match(textOf(view.host), /新账号候选/);
  assert.doesNotMatch(textOf(view.host), /旧账号/);
  view.props.value = { ...view.props.value, picking: false };
  await flush();
  await click(button(view, '播放原视频'));
  session.profile = { id: 8794 };
  assert.equal(playbackSignal.aborted, true);
  await flush();
  oldPlayback.resolve({ url: 'https://example.test/old-account.mp4' }); await flush();
  assert.equal(view.nodes().some(node => node.tag === 'video'), false);
  const readsBeforeLogout = videoReads;
  session.profile = null;
  await flush();
  assert.equal(videoReads, readsBeforeLogout);
  assert.doesNotMatch(textOf(view.host), /新账号可访问参考/);
});

test('顶部摘要在账号切换时清旧名称，读取失败不会恢复旧账号信息', async context => {
  const pending = deferred();
  let reads = 0;
  context.mock.method(referenceApi, 'get', async id => ++reads === 1 ? video(id) : pending.promise);
  const pinia = createPinia(); const session = useSession(pinia); session.profile = { id: 8795 };
  const view = await mountComponent(context, ReferenceBrief, { referenceVideoId: 11, replaceMode: 'NONE' }, { plugins: [pinia] });
  assert.match(textOf(view.host), /参考视频 11/);
  session.profile = { id: 8796 };
  await flush();
  assert.doesNotMatch(textOf(view.host), /参考视频 11/);
  pending.reject(new Error('新账号无权访问'));
  await flush();
  assert.doesNotMatch(textOf(view.host), /参考视频 11/);
});

test('未分析视频只在点击后提交，完成后原地刷新报告关键片段并通知顶部摘要更新', async context => {
  reads(context);
  let saved = false; let submissions = 0;
  context.mock.method(modelApi, 'preferences', async () => [{ kind: 'TRANSCRIPTION', status: 'LOCAL' }]);
  context.mock.method(referenceApi, 'get', async id => ({ ...video(id), analysisStatus: saved ? 'DONE' : 'NONE' }));
  context.mock.method(referenceApi, 'analyses', async () => ({ versions: saved ? [{ id: 110 }] : [], latestTask: null }));
  context.mock.method(referenceApi, 'analysis', async () => ({ row: { id: 110, referenceVideoId: 11 }, report: { shots: [{ startSec: 0, subject: '新保存的真实关键片段' }] } }));
  const task = { id: 301, taskType: 'ANALYSIS', status: 'QUEUED', errorCode: null, errorMessage: null,
    progressDone: null, progressTotal: null, isDev: false, createdAt: '2026-10-25T00:00:00Z' };
  context.mock.method(referenceApi, 'startAnalysis', async () => { submissions++; return task; });
  context.mock.method(referenceApi, 'task', async () => { saved = true; return { ...task, status: 'SUCCEEDED' }; });
  const { view, events } = await mount(context, { modelId: 41, modelSupportsImages: true });
  assert.equal(submissions, 0);
  assert.ok(button(view, '分析视频'));
  await click(button(view, '分析视频')); await flush(); await flush();
  assert.equal(submissions, 1);
  assert.match(textOf(view.host), /新保存的真实关键片段/);
  assert.equal(button(view, '分析视频'), undefined);
  assert.deepEqual(events, [['analyzed']]);
});

test('分析接收后打开更换再取消，重读原视频已有任务并显示进度，不再次提交分析', async context => {
  reads(context);
  let submissions = 0; let analysisReads = 0;
  context.mock.method(modelApi, 'preferences', async () => [{ kind: 'TRANSCRIPTION', status: 'LOCAL' }]);
  const task = { id: 302, taskType: 'ANALYSIS', status: 'RUNNING', errorCode: null, errorMessage: null,
    progressDone: null, progressTotal: null, isDev: false, createdAt: '2026-10-25T00:00:00Z' };
  context.mock.method(referenceApi, 'analyses', async () => {
    analysisReads++;
    return { versions: [], latestTask: submissions ? task : null };
  });
  context.mock.method(referenceApi, 'startAnalysis', async () => { submissions++; return { ...task, status: 'QUEUED' }; });
  context.mock.method(referenceApi, 'task', async () => task);
  const { view, events } = await mount(context, { modelId: 41, modelSupportsImages: true });
  await click(button(view, '分析视频')); await flush();
  assert.equal(submissions, 1);
  assert.match(textOf(view.host), /正在分析参考视频/);
  const before = analysisReads;
  await click(button(view, '更换参考'));
  view.props.value = { ...view.props.value, picking: true };
  await flush();
  await click(button(view, '取消更换'));
  view.props.value = { ...view.props.value, picking: false };
  await flush(); await flush();
  assert.deepEqual(events, [['change'], ['cancel']]);
  assert.equal(analysisReads, before + 1);
  assert.match(textOf(view.host), /正在分析参考视频/);
  assert.equal(button(view, '分析视频'), undefined);
  assert.equal(submissions, 1);
});

test('成功更换新视频后退出选择区不重复读取新视频', async context => {
  reads(context);
  const videoReads = [];
  context.mock.method(referenceApi, 'get', async id => { videoReads.push(id); return video(id); });
  const { view } = await mount(context);
  view.props.value = { ...view.props.value, picking: true };
  await flush();
  view.props.value = { ...view.props.value, referenceVideoId: 12 };
  await flush();
  view.props.value = { ...view.props.value, picking: false };
  await flush();
  assert.deepEqual(videoReads, [11, 12]);
  assert.match(textOf(view.host), /参考视频 12/);
});
