import assert from 'node:assert/strict';
import { after, test } from 'node:test';
import { resolve } from 'node:path';
import { createServer } from 'vite';
import { effectScope, ref } from 'vue';

const server = await createServer({ root: resolve(import.meta.dirname, '..'), server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true } });
after(() => server.close());
const { useProviderCatalog } = await server.ssrLoadModule('/src/modules/models/providers/use-provider-catalog.ts');
const { useProviderModelWorkflow } = await server.ssrLoadModule('/src/modules/models/providers/use-provider-model-workflow.ts');
const { catalogProtocols, normalizeCatalogProtocol, providerProtocols } = await server.ssrLoadModule('/src/modules/models/providers/provider-form.ts');
const { blankModel } = await server.ssrLoadModule('/src/modules/models/types.ts');
const provider = { id: 21, displayName: '供应商', baseUrl: 'https://provider.invalid/v1', hasApiKey: true, modelCount: 1, updatedAt: null };
const saved = { model: { ...blankModel('TEXT'), id: 1, modelId: 'stored', displayName: '已存模型', connectionId: 21, enabled: true }, prices: [] };
const envelope = data => Response.json({ code: 'OK', message: '成功', traceId: 'catalog-list-test', data });

test('目录接口只有独立的 OpenAI 和 Anthropic 两类，模型调用协议归一后读取目录', () => {
  assert.equal(providerProtocols.find(row => row.value === 'yuanai-video').label, 'Grok 视频（YuanAI）');
  assert.deepEqual(catalogProtocols.map(row => row.value), ['openai-models', 'anthropic-models']);
  assert.ok(catalogProtocols.every(row => !providerProtocols.some(protocol => protocol.value === row.value)));
  for (const protocol of providerProtocols) {
    assert.equal(normalizeCatalogProtocol(protocol.value), protocol.value === 'anthropic-messages' ? 'anthropic-models' : 'openai-models');
  }
  assert.equal(normalizeCatalogProtocol('openai-models'), 'openai-models');
  assert.equal(normalizeCatalogProtocol('anthropic-models'), 'anthropic-models');
});

for (const seed of [
  { kind: 'TEXT', protocol: 'openai-responses' }, { kind: 'TEXT', protocol: 'anthropic-messages' },
  { kind: 'IMAGE', protocol: 'ark-image' }, { kind: 'VIDEO', protocol: 'yuanai-video' },
  { kind: 'TRANSCRIPTION', protocol: 'openai-transcription' },
]) test(`${seed.protocol} 的候选配置保留模型默认值，切换目录接口不改变生成协议`, () => {
  const scope = effectScope();
  const existing = { ...saved, model: { ...blankModel(seed.kind), ...seed, id: 1, modelId: 'existing', connectionId: 21 } };
  const state = scope.run(() => useProviderCatalog(() => provider, () => [existing]));
  try {
    state.begin();
    assert.equal(state.catalogProtocol.value, normalizeCatalogProtocol(seed.protocol));
    assert.deepEqual(state.draftOptions(), { ...seed, modelIds: [] });
    state.catalogProtocol.value = state.catalogProtocol.value === 'openai-models' ? 'anthropic-models' : 'openai-models';
    assert.deepEqual(state.draftOptions(), { ...seed, modelIds: [] });
    const copied = state.draftOptions(); copied.protocol = 'openai-video'; copied.modelIds.push('ignored');
    assert.deepEqual(state.draftOptions(), { ...seed, modelIds: [] });
    const explicit = { kind: 'IMAGE', protocol: 'openai-image', modelIds: ['explicit'] };
    state.begin(explicit);
    assert.deepEqual(state.draftOptions(), { ...explicit, modelIds: [] });
    assert.equal(state.catalogProtocol.value, 'openai-models');
  } finally { scope.stop(); }
});

test('指定ID直接加入同一列表，已有供应商同ID不重复，其他供应商同ID不排除', () => {
  const scope = effectScope();
  const models = ref([saved, { ...saved, model: { ...saved.model, connectionId: 22, modelId: 'other-provider-id' } }]);
  const state = scope.run(() => useProviderCatalog(() => provider, () => models.value));
  try {
    state.begin({ kind: 'TEXT', protocol: 'openai-responses', modelIds: ['stored', 'new-one', 'other-provider-id'] });
    assert.deepEqual(state.candidates.value.map(row => row.modelId), ['new-one', 'other-provider-id']);
    assert.equal(state.catalogProtocol.value, 'openai-models');
    assert.deepEqual(state.draftOptions(), { kind: 'TEXT', protocol: 'openai-responses', modelIds: [] });
    assert.deepEqual(Object.keys(state.candidates.value[0]).sort(), ['displayName', 'modelId']);
    state.addCandidate('new-one');
    assert.equal(state.candidates.value.length, 2);
    assert.throws(() => state.addCandidate('stored'), /已在当前供应商/);
    assert.throws(() => state.addCandidate('a,b'), /一个/);
    state.removeCandidate('new-one');
    assert.deepEqual(state.candidates.value.map(row => row.modelId), ['other-provider-id']);
  } finally { scope.stop(); }
});

test('目录读取只使用供应商ID引用密钥，同列表合并候选，不改变已存模型', async () => {
  const original = globalThis.fetch;
  let request;
  globalThis.fetch = async (url, settings) => {
    request = { path: new URL(url).pathname, method: settings.method, body: JSON.parse(settings.body) };
    return envelope({ models: [{ modelId: 'stored', displayName: '目录名称不能覆盖' }, { modelId: 'new-one', displayName: '新模型' }], truncated: true });
  };
  const scope = effectScope();
  const models = ref([saved]);
  const state = scope.run(() => useProviderCatalog(() => provider, () => models.value));
  try {
    state.begin(); state.addCandidate('manual');
    assert.equal(await state.discover('openai-responses'), true);
    assert.deepEqual(request, { path: '/api/admin/models/discover', method: 'POST', body: { baseUrl: provider.baseUrl, apiKey: '', connectionId: 21, protocol: 'openai-models' } });
    assert.deepEqual(state.candidates.value.map(row => row.modelId), ['manual', 'new-one']);
    assert.equal(state.catalogTruncated.value, true);
    assert.equal(models.value[0].model.displayName, '已存模型');
    assert.equal(models.value[0].model.enabled, true);
    models.value = [...models.value, { ...saved, model: { ...saved.model, id: 2, modelId: 'new-one' } }];
    assert.deepEqual(state.candidates.value.map(row => row.modelId), ['manual']);
  } finally { scope.stop(); globalThis.fetch = original; }
});

test('新增 6 秒视频供应商通过独立目录接口获取候选，切换目录后仍创建视频格式草稿', async () => {
  const original = globalThis.fetch;
  const created = { ...provider, id: 23, displayName: '中转视频服务', modelCount: 0 };
  const requests = [];
  globalThis.fetch = async (url, settings) => {
    const path = new URL(url).pathname;
    if (path.endsWith('/discover')) {
      requests.push(JSON.parse(settings.body));
      return envelope({ models: [{ modelId: 'grok-imagine-video-1.5-6s', displayName: '视频模型' }], truncated: false });
    }
    return envelope(path.endsWith('/model-connections') ? [provider, created] : [saved]);
  };
  const scope = effectScope();
  const state = scope.run(() => useProviderModelWorkflow(() => '', () => null));
  try {
    await state.reload(); state.openProvider();
    await state.providerSaved(created, true, { kind: 'VIDEO', protocol: 'yuanai-video', modelIds: [] });
    assert.deepEqual(requests, [{ baseUrl: created.baseUrl, apiKey: '', connectionId: 23, protocol: 'openai-models' }]);
    state.catalogProtocol.value = 'anthropic-models';
    await state.discoverCatalog('anthropic-models');
    assert.equal(requests[1].protocol, 'anthropic-models');
    await state.openDraft('grok-imagine-video-1.5-6s');
    assert.equal(state.dialog.value.kind, 'draft');
    assert.equal(state.dialog.value.draft.kind, 'VIDEO');
    assert.equal(state.dialog.value.draft.protocol, 'yuanai-video');
    assert.equal(state.dialog.value.draft.maxDurationSeconds, 6);
    assert.equal(state.dialog.value.draft.inputTypes, 'text,image');
    assert.equal(state.dialog.value.provider.baseUrl, created.baseUrl);
  } finally { scope.stop(); globalThis.fetch = original; }
});

test('目录失败保留手动候选，原列表仍可读取；成功重试在同一列表恢复', async () => {
  const original = globalThis.fetch;
  const scope = effectScope();
  const state = scope.run(() => useProviderCatalog(() => provider, () => [saved]));
  try {
    state.begin(); state.addCandidate('manual');
    globalThis.fetch = async () => Response.json({ code: 'BAD_REQUEST', message: '该上游不支持目录', data: null, traceId: 'catalog-list-error' }, { status: 400 });
    assert.equal(await state.discover(), false);
    assert.equal(state.catalogError.value, '该上游不支持目录');
    assert.equal(state.catalogTraceId.value, 'catalog-list-error');
    assert.deepEqual(state.candidates.value.map(row => row.modelId), ['manual']);
    assert.equal(saved.model.enabled, true);
    globalThis.fetch = async () => envelope({ models: [{ modelId: 'retry-new', displayName: '重试模型' }], truncated: false });
    assert.equal(await state.discover(), true);
    assert.equal(state.catalogError.value, null);
    assert.equal(state.catalogTraceId.value, '');
    assert.deepEqual(state.candidates.value.map(row => row.modelId), ['manual', 'retry-new']);
  } finally { scope.stop(); globalThis.fetch = original; }
});

for (const leave of ['关闭', '更换协议', '卸载']) test(`目录读取中${leave}，迟到结果不能加入候选`, async () => {
  const original = globalThis.fetch;
  let finish; let signal;
  globalThis.fetch = async (_url, settings) => { signal = settings.signal; return await new Promise(resolve => { finish = resolve; }); };
  const scope = effectScope();
  const state = scope.run(() => useProviderCatalog(() => provider, () => [saved]));
  try {
    state.begin(); state.addCandidate('manual');
    const reading = state.discover();
    if (leave === '关闭') state.cancelRead();
    else if (leave === '更换协议') state.catalogProtocol.value = 'anthropic-models';
    else scope.stop();
    assert.equal(signal.aborted, true);
    finish(envelope({ models: [{ modelId: 'late', displayName: '迟到模型' }], truncated: false }));
    assert.equal(await reading, false);
    assert.equal(state.catalogLoading.value, false);
    assert.equal(state.candidates.value.some(row => row.modelId === 'late'), false);
  } finally { scope.stop(); globalThis.fetch = original; }
});

test('模型列表关闭会取消正在获取的目录，迟到响应不能重开旧弹窗', async () => {
  const original = globalThis.fetch;
  let finish; let signal;
  globalThis.fetch = async (url, settings) => {
    const path = new URL(url).pathname;
    if (path.endsWith('/discover')) { signal = settings.signal; return await new Promise(resolve => { finish = resolve; }); }
    return envelope(path.endsWith('/model-connections') ? [provider] : [saved]);
  };
  const scope = effectScope();
  const state = scope.run(() => useProviderModelWorkflow(() => '', () => null));
  try {
    await state.reload(); state.openModels(provider);
    const reading = state.discoverCatalog('openai-completions');
    state.closeList();
    assert.equal(signal.aborted, true);
    assert.equal(state.dialog.value, null);
    finish(envelope({ models: [{ modelId: 'late', displayName: '迟到模型' }], truncated: false }));
    await reading;
    assert.equal(state.dialog.value, null);
    assert.deepEqual(state.candidates.value, []);
  } finally { scope.stop(); globalThis.fetch = original; }
});

for (const leave of ['切换账号', '更换供应商']) test(`目录读取中${leave}，迟到失败不写入当前错误和请求标识`, async () => {
  const original = globalThis.fetch;
  const token = ref(null);
  let finish;
  globalThis.fetch = async (url) => {
    const path = new URL(url).pathname;
    if (path.endsWith('/discover')) return await new Promise(resolve => { finish = resolve; });
    return envelope(path.endsWith('/model-connections') ? [provider] : [saved]);
  };
  const scope = effectScope();
  const state = scope.run(() => useProviderModelWorkflow(() => '', () => token.value));
  try {
    await state.reload(); state.openModels(provider);
    const reading = state.discoverCatalog('openai-completions');
    if (leave === '切换账号') token.value = 'isolated-second-account';
    else { state.closeList(); state.openModels({ ...provider, id: 22, displayName: '另一个供应商' }); }
    finish(Response.json({ code: 'MODEL_UNAVAILABLE', message: '旧连接失败', data: null, traceId: 'old-trace' }, { status: 503 }));
    await reading;
    assert.equal(state.catalogError.value, null);
    assert.equal(state.catalogTraceId.value, '');
    assert.deepEqual(state.candidates.value, []);
    if (leave === '更换供应商') assert.equal(state.dialog.value.provider.id, 22);
    else assert.equal(state.dialog.value, null);
  } finally { scope.stop(); globalThis.fetch = original; }
});
