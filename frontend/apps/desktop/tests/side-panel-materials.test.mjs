import assert from 'node:assert/strict';
import { after, test } from 'node:test';
import { resolve } from 'node:path';
import { ref } from 'vue';
import { createMemoryHistory, createRouter } from 'vue-router';
import { createPinia } from 'pinia';
import { componentServer, mountComponent, click, textOf, settle } from './helpers/component-host.mjs';
import { mountComposableHost } from './helpers/composable-host.mjs';

const server = await componentServer(resolve(import.meta.dirname, '..'), { hoistStatic: false });
after(() => server.close());
const { default: SidePanel } = await server.ssrLoadModule('/src/components/workbench/SidePanel.vue');
const { default: TranscriptPreviewDialog } = await server.ssrLoadModule('/src/components/workbench/TranscriptPreviewDialog.vue');
const { useCreatorMaterials } = await server.ssrLoadModule('/src/components/workbench/use-creator-materials.ts');
const { useSession } = await server.ssrLoadModule('/src/stores/session.ts');
const { asrTranscriptText } = await server.ssrLoadModule('/src/components/workbench/transcript-text.ts');
const { creatorApi, referenceApi, assetApi, parseCreatorTranscripts } = await server.ssrLoadModule('/src/api/modules.ts');
const transcript = { referenceVideoId: 11, analysisId: 51, title: '视频来源标题', versionNo: 2, text: '真实的口播第一句。\n这是语音转写的第二句。', truncated: false };
const video = { id: 11, title: '视频来源标题', description: '发布标题和描述不能冒充口播正文', analysisStatus: 'DONE', durationMs: 6000, publishedAt: '2026-01-01T00:00:00Z', coverUrl: null };
const rule = { rule: { id: 20, seriesName: '已采用规则', creatorId: 3 }, current: { id: 71, versionNo: 2, sampleCount: 4 }, versions: [] };
const button = (view, label) => view.nodes().find(node => node.tag === 'button' && textOf(node).trim() === label);
const sourceButton = (view, label) => view.nodes().find(node => node.tag === 'button' && node.props['aria-label'] === label);
const deferred = () => { let resolve; const promise = new Promise(accept => { resolve = accept; }); return { promise, resolve }; };
async function router() {
  const result = createRouter({ history: createMemoryHistory(), routes: [{ path: '/:pathMatch(.*)*', component: { render: () => null } }] });
  await result.push('/workbench/8');
  return result;
}
function reads(context, transcripts = [transcript]) {
  context.mock.method(referenceApi, 'list', async () => ({ list: [video], total: 1 }));
  context.mock.method(creatorApi, 'rules', async () => [rule]);
  context.mock.method(creatorApi, 'transcripts', async () => transcripts);
  context.mock.method(assetApi, 'list', async () => ({ list: [{ id: 91, assetType: 'TEXT', name: '我的文字素材', textPreview: '素材实际内容', url: null }], total: 1 }));
}
async function mount(context, extra = {}) {
  reads(context);
  const events = [];
  const pinia = createPinia(); useSession(pinia).profile = { id: 8792 };
  const view = await mountComponent(context, SidePanel, { creator: { id: 3, nickname: '示例博主', tags: [], avatarUrl: null }, mode: 'SAME_STYLE',
    selections: [], referenceVideoId: null, ruleVersionId: null, onToggle: (...args) => events.push(args), ...extra }, { plugins: [pinia, await router()] });
  return { view, events };
}

test('视频文案展示真实转写与视频来源，不拿发布描述充正文，选用分析版本并可移除', async context => {
  const { view, events } = await mount(context);
  await click(button(view, '视频文案'));
  assert.match(textOf(view.host), /真实的口播第一句/);
  assert.match(textOf(view.host), /视频来源标题/);
  assert.doesNotMatch(textOf(view.host), /发布标题和描述不能冒充口播正文/);
  const select = sourceButton(view, '选用视频文案：视频来源标题');
  assert.equal(select.props['aria-pressed'], false);
  await click(select);
  assert.deepEqual(events, [['ANALYSIS', 51, true]]);
  view.props.value = { ...view.props.value, selections: [{ projectId: 8, itemType: 'ANALYSIS', itemId: 51 }] };
  await settle();
  const remove = sourceButton(view, '移除视频文案：视频来源标题');
  assert.equal(remove.props['aria-pressed'], true);
  await click(remove);
  assert.deepEqual(events.at(-1), ['ANALYSIS', 51, false]);
});
test('规则只在ruleVersionId选中时也能取消；selection同步后按钮仍一致，无底部常驻确认条', async context => {
  const { view, events } = await mount(context, { ruleVersionId: 71 });
  await click(button(view, '创作规则'));
  assert.equal(button(view, '取消选用').props['aria-pressed'], true);
  await click(button(view, '取消选用'));
  assert.deepEqual(events, [['RULE', 71, false]]);
  view.props.value = { ...view.props.value, ruleVersionId: null, selections: [{ projectId: 8, itemType: 'RULE', itemId: 71 }] };
  await settle();
  assert.equal(button(view, '取消选用').props['aria-pressed'], true);
  view.props.value = { ...view.props.value, selections: [] };
  await settle();
  await click(button(view, '选用'));
  assert.deepEqual(events.at(-1), ['RULE', 71, true]);
  assert.doesNotMatch(textOf(view.host), /已选规则：/);
});
test('参考、规则、文案和素材在选择提交中禁用，不能触发重复选择', async context => {
  const { view, events } = await mount(context, { selectionBusy: true, selections: [{ projectId: 8, itemType: 'REFERENCE', itemId: 11 }] });
  assert.equal(button(view, '移除').props['aria-pressed'], true);
  assert.equal(await click(button(view, '移除')), false);
  assert.equal(await click(sourceButton(view, '选择 我的文字素材')), false);
  await click(button(view, '创作规则'));
  assert.equal(await click(button(view, '选用')), false);
  await click(button(view, '视频文案'));
  assert.equal(await click(sourceButton(view, '选用视频文案：视频来源标题')), false);
  assert.deepEqual(events, []);
});
test('未截断文案主动查看全文只打开弹窗，不拉分析报告、不自动跳页面', async context => {
  const { view } = await mount(context);
  let detailReads = 0;
  context.mock.method(referenceApi, 'analysis', async () => { detailReads++; throw new Error('不应主动读取'); });
  await click(button(view, '视频文案'));
  assert.equal(detailReads, 0);
  await click(button(view, '查看全文'));
  assert.match(textOf(view.body), /真实的口播第一句/);
  assert.match(textOf(view.body), /分析 v2/);
  assert.equal(detailReads, 0);
  const report = view.nodes().find(node => node.tag === 'a' && textOf(node) === '查看分析报告');
  assert.equal(report.props.href, '/references/11/analysis?version=51');
  await click(button(view, '关闭'));
  await settle(); await settle();
  assert.equal(view.nodes().some(node => node.props.role === 'dialog'), false);
});
test('复刻模式候选参考在selectionBusy期间禁用，不能另发pickReference', async context => {
  const picked = [];
  const { view } = await mount(context, { mode: 'REFERENCE', selectionBusy: true, onPickReference: id => picked.push(id) });
  const candidate = view.nodes().find(node => node.tag === 'button' && String(node.props.class ?? '') === 'pick');
  assert.ok(candidate);
  assert.equal(await click(candidate), false);
  assert.deepEqual(picked, []);
});
test('截断文案仅在主动打开时取全文，核对分析版本，排除标题和非ASR段', async context => {
  let detailReads = 0;
  context.mock.method(referenceApi, 'analysis', async id => { detailReads++; return { row: { id, referenceVideoId: 11 }, report: { transcription: { available: true },
    transcript: [{ source: 'TITLE', text: '标题充数' }, { source: 'ASR', text: '完整真实口播' }, { source: null, text: '无来源不能冒充ASR' }] } }; });
  const view = await mountComponent(context, TranscriptPreviewDialog, { transcript: { ...transcript, truncated: true } }, { plugins: [await router()] });
  assert.equal(detailReads, 1);
  assert.match(textOf(view.body), /完整真实口播/);
  assert.doesNotMatch(textOf(view.body), /标题充数|无来源不能冒充ASR/);
});
test('关闭或切换全文弹窗后晚到的旧转写不能覆盖当前视频', async context => {
  const pending = deferred();
  context.mock.method(referenceApi, 'analysis', async () => pending.promise);
  const view = await mountComponent(context, TranscriptPreviewDialog, { transcript: { ...transcript, truncated: true } }, { plugins: [await router()] });
  view.props.value = { transcript: { ...transcript, analysisId: 61, text: '新视频的真实文案', truncated: false } };
  await settle();
  pending.resolve({ row: { id: 51, referenceVideoId: 11 }, report: { transcript: [{ source: 'ASR', text: '旧文案迟到' }] } });
  await settle();
  assert.match(textOf(view.body), /新视频的真实文案/);
  assert.doesNotMatch(textOf(view.body), /旧文案迟到/);
});
test('全文版本不匹配或缺少真实ASR时显示读取失败，保留部分文案且不采用标题', async context => {
  context.mock.method(referenceApi, 'analysis', async () => ({ row: { id: 999, referenceVideoId: 11 }, report: { transcript: [{ source: 'ASR', text: '其他分析内容' }] } }));
  const view = await mountComponent(context, TranscriptPreviewDialog, { transcript: { ...transcript, truncated: true } }, { plugins: [await router()] });
  assert.match(textOf(view.body), /分析版本与该视频不匹配/);
  assert.match(textOf(view.body), /真实的口播第一句/);
  assert.doesNotMatch(textOf(view.body), /其他分析内容/);
  assert.equal(asrTranscriptText({ transcript: [{ source: 'TITLE', text: '标题' }] }), '');
  assert.equal(asrTranscriptText({ transcription: { available: false }, transcript: [{ source: 'ASR', text: '旧文字' }] }), '');
});
test('文案读取失败不清空已分析视频与规则；切换博主后取消旧读取并忽略迟到结果', async context => {
  const first = deferred();
  const signals = [];
  context.mock.method(referenceApi, 'list', async ({ creatorId }) => ({ list: [{ ...video, id: creatorId }], total: 1 }));
  context.mock.method(creatorApi, 'rules', async () => [rule]);
  context.mock.method(creatorApi, 'transcripts', async (id, signal) => { signals.push(signal); if (id === 3) return first.promise; throw new Error('文案暂时读取失败'); });
  const creatorId = ref(3);
  const host = mountComposableHost(context, () => useCreatorMaterials(creatorId));
  creatorId.value = 4;
  await settle();
  assert.equal(signals[0].aborted, true);
  assert.equal(host.state.videos.value[0].id, 4);
  assert.equal(host.state.rules.value.length, 1);
  assert.match(host.state.errors.value.copy, /文案暂时读取失败/);
  first.resolve([transcript]); await settle();
  assert.deepEqual(host.state.transcripts.value, []);
  assert.equal(host.state.videos.value[0].id, 4);
  host.unmount();
});
test('转写响应边界不以标题填空，拒绝不完整/重复/超过30条及错误字段', () => {
  assert.deepEqual(parseCreatorTranscripts([{ ...transcript, text: '  ' }]), []);
  assert.deepEqual(parseCreatorTranscripts([{ ...transcript, extra: '忽略扩展元数据' }]), [transcript]);
  for (const value of [{}, [{ ...transcript, analysisId: '51' }], [{ ...transcript, truncated: null }], [{ ...transcript, referenceVideoId: -1 }],
    [{ title: '只有标题' }], [transcript, transcript], Array.from({ length: 31 }, (_, i) => ({ ...transcript, analysisId: i + 1 }))]) {
    assert.throws(() => parseCreatorTranscripts(value), { code: 'BAD_RESPONSE' });
  }
});
test('视频文案API调用真实博主转写路由并解析响应，不访问发布标题接口充数', async () => {
  const previous = globalThis.fetch;
  const calls = [];
  globalThis.fetch = async (url, options) => {
    calls.push({ path: new URL(url).pathname, method: options.method });
    return Response.json({ code: 'OK', message: '成功', data: [transcript], traceId: 'transcript-contract' });
  };
  try {
    assert.deepEqual(await creatorApi.transcripts(3, new AbortController().signal), [transcript]);
    assert.deepEqual(calls, [{ path: '/api/v1/creators/3/transcripts', method: 'GET' }]);
  } finally { globalThis.fetch = previous; }
});
