import assert from 'node:assert/strict';
import { after, test } from 'node:test';
import { resolve } from 'node:path';
import { createServer } from 'vite';
import { effectScope, ref } from 'vue';

const server = await createServer({ root: resolve(import.meta.dirname, '..'), server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true } });
after(() => server.close());
const { blankModel, protocols } = await server.ssrLoadModule('/src/modules/models/types.ts');
const { parseProviderModelIds, providerProtocols } = await server.ssrLoadModule('/src/modules/models/providers/provider-form.ts');
const { useCatalogImport } = await server.ssrLoadModule('/src/modules/models/catalog/use-catalog-import.ts');
const { summarizeProviders, providerMatches, providerModels, initialProviderModelsState, filterProviderModels, retainProviderSelection } = await server.ssrLoadModule('/src/modules/models/providers/provider-model-list.ts');
const { useProviderModelWorkflow } = await server.ssrLoadModule('/src/modules/models/providers/use-provider-model-workflow.ts');
const { parseLocalModels, getLocalModels } = await server.ssrLoadModule('/src/modules/models/local/api.ts');
const provider = { id: 21, displayName: '供应商', baseUrl: 'https://provider.invalid/v1', hasApiKey: true, modelCount: 3, updatedAt: null };
const zero = { ...provider, id: 22, displayName: '零模型供应商', modelCount: 0 };
const model = (id, kind, providerId = 21, enabled = false) => ({ model: { ...blankModel(kind), id, code: `code-${id}`, modelId: 'same-upstream-id', displayName: `模型${id}`, connectionId: providerId, enabled }, prices: [] });
const models = [model(1, 'TEXT', 21, true), model(2, 'TEXT', 21, true), model(3, 'VIDEO'), model(4, 'TEXT', 23, true), model(5, 'VIDEO', null)];
const local = { id: 'local-whisper', displayName: '本机 Whisper', kind: 'TRANSCRIPTION', source: 'LOCAL', engine: 'faster-whisper', execution: 'ON_DEMAND', status: 'NOT_PROBED', billing: 'NO_CREDIT', note: '默认 small；内存不足时尝试 base。按需启动，未执行转写可用性检测。' };
const envelope = data => Response.json({ code: 'OK', message: '成功', traceId: 'provider-table-test', data });
const fetched = url => new URL(url).pathname.endsWith('/model-connections') ? [provider, zero] : models;

test('统一页面展示全部供应商和总模型数，零模型仍保留；计数严格按connectionId', () => {
  const snapshot = { providers: [provider, zero], models };
  const rows = summarizeProviders(snapshot);
  assert.deepEqual(rows.map(row => row.provider.id), [21, 22]);
  assert.equal(rows[1].totalCount, 0);
  const [row] = rows;
  assert.equal(row.totalCount, 3);
  assert.deepEqual(row.enabledNames, ['模型1', '模型2'], '同时启用多个模型，不选管理员默认');
  assert.deepEqual(row.enabledKinds, ['TEXT']);
  assert.equal(providerMatches(row, 'https://provider.invalid'), true);
  assert.equal(providerMatches(row, '模型1'), true);
  assert.equal(providerModels(models, 21).length, 3);
});

test('供应商模型支持跨类型筛选、搜索、状态；刷新仅保留仍属于该供应商的勾选', () => {
  const owned = providerModels(models, 21);
  assert.equal(initialProviderModelsState().kind, '');
  assert.equal(filterProviderModels(owned, initialProviderModelsState()).length, 3);
  const state = initialProviderModelsState('VIDEO');
  assert.deepEqual(filterProviderModels(owned, state).map(row => row.model.id), [3]);
  assert.deepEqual(filterProviderModels(owned, { ...state, kind: '', enabled: 'enabled' }).map(row => row.model.id), [1, 2]);
  assert.deepEqual(filterProviderModels(owned, { ...state, kind: '', keyword: '模型2' }).map(row => row.model.id), [2]);
  assert.deepEqual(retainProviderSelection(owned, [1, 2, 2, 4, 999]), [1, 2]);
});

test('候选配置、能力、价格返回同一供应商，保留列表筛选分页与勾选，不改模型归属', async () => {
  const original = globalThis.fetch;
  globalThis.fetch = async url => envelope(fetched(url));
  const scope = effectScope();
  const state = scope.run(() => useProviderModelWorkflow(() => '', () => null));
  try {
    await state.reload(); state.openModels(provider);
    assert.equal(state.listState.value.kind, '', '供应商模型列表默认全部类型');
    state.addCandidate('manual-new');
    state.listState.value = { kind: '', keyword: '模型', enabled: '', page: 2, pageSize: 20, selectedIds: [1, 2] };
    const retained = { ...state.listState.value };
    await state.openDraft('manual-new'); assert.equal(state.dialog.value.kind, 'draft');
    await state.finishChild();
    assert.equal(state.dialog.value.provider.id, 21);
    assert.deepEqual(state.candidates.value.map(row => row.modelId), ['manual-new']);
    assert.deepEqual(state.listState.value, retained);
    await state.openModel(2, 'edit');
    assert.equal(state.dialog.value.kind, 'edit');
    assert.equal(state.dialog.value.model.code, 'code-2');
    assert.equal(state.dialog.value.model.connectionId, 21);
    await state.finishChild(); await state.openModel(2, 'price');
    assert.equal(state.dialog.value.kind, 'price');
    assert.deepEqual(state.listState.value, retained);
  } finally { scope.stop(); globalThis.fetch = original; }
});

test('新增供应商后直接显示同一模型列表，指定ID不读目录，能力配置采用明确的类型协议', async () => {
  const original = globalThis.fetch;
  const created = { ...zero, id: 24, displayName: '新供应商' };
  const requests = [];
  globalThis.fetch = async url => {
    requests.push(new URL(url).pathname);
    return envelope(new URL(url).pathname.endsWith('/model-connections') ? [provider, zero, created] : models);
  };
  const scope = effectScope();
  const state = scope.run(() => useProviderModelWorkflow(() => '', () => null));
  try {
    await state.reload(); state.openProvider();
    const options = { kind: 'IMAGE', protocol: 'openai-image', modelIds: ['image-a', 'image-b'] };
    await state.providerSaved(created, true, options);
    assert.equal(state.dialog.value.kind, 'models');
    assert.deepEqual(state.candidates.value.map(row => row.modelId), options.modelIds);
    assert.equal(requests.some(path => path.endsWith('/discover')), false);
    await state.openDraft('image-b');
    assert.equal(state.dialog.value.kind, 'draft');
    assert.equal(state.dialog.value.draft.kind, 'IMAGE');
    assert.equal(state.dialog.value.draft.protocol, 'openai-image');
    await state.finishChild();
    assert.equal(state.dialog.value.kind, 'models');
    assert.equal(state.dialog.value.provider.id, 24);
    assert.equal(state.listState.value.kind, '');
  } finally { scope.stop(); globalThis.fetch = original; }
});

test('指定ID支持逗号换行去重，全部协议均属真实支持类型，不接入虚构字段', () => {
  assert.deepEqual(parseProviderModelIds(' image-a, image-b\nimage-a，image-c '), ['image-a', 'image-b', 'image-c']);
  assert.deepEqual(parseProviderModelIds('  '), []);
  assert.throws(() => parseProviderModelIds('x'.repeat(201)), /200/);
  assert.throws(() => parseProviderModelIds(Array.from({ length: 201 }, (_, index) => `model-${index}`).join(',')), /200/);
  assert.throws(() => parseProviderModelIds('bad\tid'), /有效字符/);
  assert.ok(providerProtocols.every(row => protocols[row.kind].includes(row.value)));
  assert.ok(providerProtocols.some(row => row.value === 'openai-transcription'));
});

test('指定ID直接形成可配置草稿，不请求全目录；新模型遵循当前明确协议，已存协议不被覆盖', () => {
  let discovers = 0;
  const scope = effectScope();
  const stored = { ...model(9, 'TEXT'), model: { ...model(9, 'TEXT').model, modelId: 'stored-unique' } };
  const state = scope.run(() => useCatalogImport('TEXT', async () => { discovers++; return { models: [], truncated: false }; }, () => true, provider, () => [...models, stored], 'openai-responses'));
  try {
    state.addManualModel('explicit-one'); state.addManualModel('explicit-two');
    assert.equal(discovers, 0);
    assert.deepEqual([...state.selected.value], ['explicit-one', 'explicit-two']);
    assert.equal(state.configurations.value.get('explicit-one').protocol, 'openai-responses');
    state.access.value.protocol = 'anthropic-messages';
    state.addManualModel('explicit-three');
    assert.equal(state.configurations.value.get('explicit-three').protocol, 'anthropic-messages');
    state.addManualModel('stored-unique');
    assert.equal(state.configurations.value.get('stored-unique').protocol, 'openai-completions');
    assert.throws(() => state.addManualModel('same-upstream-id'), /已有多个配置/);
    assert.equal(state.ambiguousIds.value.has('same-upstream-id'), true, '同供应商同ID多配置继续拒绝猜测');
  } finally { scope.stop(); }
});

for (const leave of ['卸载', '切换分类', '切换账号']) test(`编辑前重读期间${leave}，迟到结果不能重开弹窗`, async () => {
  const original = globalThis.fetch;
  globalThis.fetch = async url => envelope(fetched(url));
  const kind = ref('TEXT'); const token = ref(null);
  const scope = effectScope();
  const state = scope.run(() => useProviderModelWorkflow(() => kind.value, () => token.value));
  let finish; let requestSignal;
  try {
    await state.reload(); state.openModels(provider);
    globalThis.fetch = async (_url, settings) => { requestSignal = settings.signal; return await new Promise(resolve => { finish = resolve; }); };
    const opening = state.openModel(1, 'edit');
    if (leave === '卸载') scope.stop();
    else if (leave === '切换分类') { kind.value = 'VIDEO'; await Promise.resolve(); }
    else { token.value = ''; }
    assert.equal(requestSignal.aborted, true);
    finish(envelope(models)); await opening;
    assert.equal(state.dialog.value, null);
    assert.equal(state.pending.value, null);
  } finally { scope.stop(); globalThis.fetch = original; }
});

test('本机转写契约独立解析，不接受云供应商ID或伪造已就绪，接口为只读GET', async () => {
  assert.deepEqual(parseLocalModels([local]), [local]);
  for (const patch of [{ id: 21 }, { source: 'CLOUD' }, { status: 'READY' }, { billing: 'CREDIT' }])
    assert.throws(() => parseLocalModels([{ ...local, ...patch }]), { code: 'BAD_RESPONSE' });
  const original = globalThis.fetch;
  let request;
  globalThis.fetch = async (url, options) => { request = { path: new URL(url).pathname, method: options.method }; return envelope([local]); };
  try {
    assert.deepEqual(await getLocalModels(), [local]);
    assert.deepEqual(request, { path: '/api/admin/models/local', method: 'GET' });
  } finally { globalThis.fetch = original; }
});
