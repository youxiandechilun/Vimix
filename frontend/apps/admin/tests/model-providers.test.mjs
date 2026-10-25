import assert from 'node:assert/strict';
import { after, test } from 'node:test';
import { resolve } from 'node:path';
import { createServer } from 'vite';
import { effectScope } from 'vue';

const server = await createServer({ root: resolve(import.meta.dirname, '..'), server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true } });
after(() => server.close());
const { providerDraft, providerIssue, providerRequiresKey, providerSaveInput, providerUnconfirmedMessage } = await server.ssrLoadModule('/src/modules/models/providers/provider-form.ts');
const { useModelProviderActions } = await server.ssrLoadModule('/src/modules/models/providers/use-model-provider-actions.ts');
const { getProviders, saveProvider, deleteProvider } = await server.ssrLoadModule('/src/modules/models/providers/api.ts');
const { useCatalogImport, createCatalogSubmissionGuard } = await server.ssrLoadModule('/src/modules/models/catalog/use-catalog-import.ts');
const { ApiError } = await server.ssrLoadModule('/src/http/errors.ts');
const { modelBelongsToPage, routeModelKind } = await server.ssrLoadModule('/src/modules/models/model-list.ts');
const { navigation } = await server.ssrLoadModule('/src/navigation.ts');
const { blankModel } = await server.ssrLoadModule('/src/modules/models/types.ts');
const { importPriceIssue, selectedPrices, retainedImportPrice } = await server.ssrLoadModule('/src/modules/models/catalog/import-pricing.ts');
const { selectedModels } = await server.ssrLoadModule('/src/modules/models/catalog/catalog.ts');
const { importModels } = await server.ssrLoadModule('/src/modules/models/catalog/api.ts');
const provider = { id: 21, displayName: '供应商 A', baseUrl: 'https://provider.invalid/v1', hasApiKey: true, modelCount: 4, updatedAt: '2026-10-25T04:00:00Z' };

test('供应商新增显式名称URL和Key；编辑不回显密钥，同地址留空保留，改地址需新Key', () => {
  const fresh = providerDraft(null);
  assert.equal(fresh.id, 0);
  assert.match(providerIssue(fresh, null), /名称/);
  fresh.displayName = ' 供应商 B ';
  fresh.baseUrl = ' https://second.invalid/v1/// ';
  assert.match(providerIssue(fresh, null), /API Key/);
  fresh.apiKey = ' second-key ';
  assert.equal(providerIssue(fresh, null), null);
  assert.deepEqual(providerSaveInput(fresh), { id: 0, displayName: '供应商 B', baseUrl: 'https://second.invalid/v1', apiKey: 'second-key' });
  const editing = providerDraft(provider);
  assert.equal(editing.apiKey, '');
  assert.equal(providerRequiresKey(editing, provider), false);
  assert.equal(providerIssue(editing, provider), null);
  editing.baseUrl = 'https://other.invalid/v1';
  assert.equal(providerRequiresKey(editing, provider), true);
  assert.match(providerIssue(editing, provider), /API Key/);
});
test('供应商校验拒绝无名称、不安全URL和异常Key，已有供应商无凭据也要求填写', () => {
  const valid = { id: 0, displayName: '供应商', baseUrl: provider.baseUrl, apiKey: 'key' };
  for (const patch of [{ displayName: ' ' }, { displayName: '名'.repeat(65) }, { baseUrl: 'http://remote.invalid/v1' }, { apiKey: 'line\nkey' }, { apiKey: 'k'.repeat(4097) }]) {
    assert.ok(providerIssue({ ...valid, ...patch }, null));
  }
  assert.ok(providerIssue(providerDraft({ ...provider, hasApiKey: false }), { ...provider, hasApiKey: false }));
});
test('供应商请求沿用连接API，列表仅取凭据状态，保存及删除严格解析真实响应契约', async () => {
  const original = globalThis.fetch;
  const requests = [];
  globalThis.fetch = async (url, settings) => {
    requests.push({ path: new URL(url).pathname, method: settings.method, body: settings.body ? JSON.parse(settings.body) : null });
    return Response.json({ code: 'OK', message: '成功', traceId: 'supplier-test', data: settings.method === 'GET' ? [{ ...provider, apiKey: 'should-never-return' }] : settings.method === 'POST' ? provider : null });
  };
  try {
    const [row] = await getProviders();
    assert.deepEqual(row, provider);
    assert.equal('apiKey' in row, false);
    const draft = providerDraft(provider);
    assert.deepEqual(await saveProvider(draft, '修改供应商'), provider);
    assert.equal(await deleteProvider(21, '删除空供应商'), undefined);
    assert.deepEqual(requests, [
      { path: '/api/admin/model-connections', method: 'GET', body: null },
      { path: '/api/admin/model-connections', method: 'POST', body: { ...draft, reason: '修改供应商' } },
      { path: '/api/admin/model-connections/21', method: 'DELETE', body: { reason: '删除空供应商' } },
    ]);
    globalThis.fetch = async () => Response.json({ code: 'CONFLICT', message: '供应商仍有模型使用', data: null, traceId: 'supplier-conflict' }, { status: 409 });
    await assert.rejects(deleteProvider(21, '删除空供应商'), { code: 'CONFLICT', httpStatus: 409 });
    globalThis.fetch = async () => Response.json({ code: 'OK', message: '成功', data: {}, traceId: 'supplier-bad' });
    await assert.rejects(saveProvider(draft, '修改供应商'), { code: 'BAD_RESPONSE' });
  } finally { globalThis.fetch = original; }
});
test('供应商新增保存响应不确定后禁止重发，明确400拒绝才允许修改', () => {
  const unknown = createCatalogSubmissionGuard();
  unknown.recordFailure(new ApiError('NETWORK', '网络中断'));
  assert.equal(unknown.canEdit(), false);
  const rejected = createCatalogSubmissionGuard();
  rejected.recordFailure(new ApiError('BAD_REQUEST', '名称无效', '', 400));
  assert.equal(rejected.canEdit(), true);
  rejected.recordFailure(new ApiError('SERVER_ERROR', '结果未知', '', 500));
  assert.equal(rejected.canEdit(), false);
});
test('既有供应商批量模型保存只引用id，不携带或覆盖供应商名称URLKey', async () => {
  const original = globalThis.fetch;
  let request;
  const first = { ...blankModel('IMAGE'), id: 11, modelId: 'image-one', displayName: '图片一', connectionId: 21 };
  const second = { ...blankModel('VIDEO'), id: 12, modelId: 'video-two', displayName: '视频二', connectionId: 21 };
  const result = { connection: provider, models: [{ model: first, prices: [] }, { model: second, prices: [] }], createdCount: 2, enabledCount: 0, existingCount: 0 };
  globalThis.fetch = async (url, settings) => {
    request = { path: new URL(url).pathname, method: settings.method, body: JSON.parse(settings.body) };
    return Response.json({ code: 'OK', message: '成功', data: result, traceId: 'supplier-import' });
  };
  try {
    const input = { connection: { id: 21 }, models: [first, second], prices: [], reason: '独立配置模型' };
    assert.deepEqual(await importModels(input), result);
    assert.equal(request.path, '/api/admin/models/import');
    assert.equal(request.method, 'POST');
    assert.deepEqual(request.body.connection, { id: 21 });
    assert.deepEqual(request.body.models.map(row => row.modelId), ['image-one', 'video-two']);
    assert.deepEqual(request.body.prices, []);
  } finally { globalThis.fetch = original; }
});
test('已存供应商目录按ID引用密钥；改变目录协议仍引用同供应商，不按模型名称猜协议', async () => {
  const calls = [];
  const scope = effectScope();
  const state = scope.run(() => useCatalogImport('TEXT', async (input) => { calls.push(input); return { models: [{ modelId: 'grok-any', displayName: '模型' }], truncated: false }; }, () => true, provider));
  await state.fetchModels();
  assert.deepEqual(calls[0], { baseUrl: provider.baseUrl, apiKey: '', connectionId: 21, protocol: 'openai-completions' });
  state.access.value.protocol = 'yuanai-video';
  await state.fetchModels();
  assert.equal(calls[1].connectionId, 21);
  state.selectionChanged(state.result.value.models);
  assert.equal(state.configuration.value.kind, 'TEXT');
  assert.equal(state.configuration.value.protocol, 'openai-completions');
  assert.equal(state.configuration.value.enabled, false);
  state.access.value.baseUrl = 'https://other.invalid/v1';
  await state.fetchModels();
  assert.equal(calls[2].connectionId, null, '不会把保存密钥用于不同地址');
  scope.stop();
});
test('重取目录沿用当前供应商唯一ID的原能力、有效价格和启停，不借用别家同名模型', async () => {
  const model = { ...blankModel('VIDEO'), id: 8, connectionId: 21, modelId: 'saved-video', displayName: '原视频名称',
    protocol: 'yuanai-video', inputTypes: 'text,image', maxDurationSeconds: 6, enabled: true };
  const currentPrice = { id: 9, versionNo: 1, rateUncachedInput: null, rateOutput: null, rateCacheRead: null,
    rateCacheWrite: null, unitPriceMicro: '2500000', costEvidence: '当前价目', effectiveAt: '2026-01-01T00:00:00Z', enabled: true };
  const stored = [{ model, prices: [currentPrice] }, { model: { ...model, id: 20, connectionId: 22, enabled: false }, prices: [] }];
  const scope = effectScope();
  const rows = [{ modelId: 'saved-video', displayName: '上游目录名称' }, { modelId: 'new-video', displayName: '新模型' }];
  const state = scope.run(() => useCatalogImport('TEXT', async () => ({ models: rows, truncated: false }), () => true, provider, () => stored));
  await state.fetchModels();
  state.selectionChanged(rows);
  assert.equal(state.ambiguousIds.value.size, 0);
  assert.equal(state.configuration.value.kind, 'VIDEO');
  assert.equal(state.configuration.value.displayName, '原视频名称');
  assert.equal(state.configuration.value.enabled, true);
  assert.equal(importPriceIssue(state.configuration.value, state.price.value), null);
  assert.equal(state.price.value.configured, false);
  assert.equal(state.price.value.unitPrice, 2.5);
  state.setConfiguration({ ...state.configuration.value, kind: 'IMAGE', protocol: 'openai-image' });
  assert.equal(state.configuration.value.kind, 'VIDEO', '已保存能力不在批量导入里覆盖');
  const output = selectedModels(rows.slice(0, 1), new Set(['saved-video']), state.configurations.value);
  assert.equal(output[0].enabled, true, '重新导入不会默认停用已启用模型');
  assert.deepEqual(selectedPrices(output, state.prices.value), [], '未明确发布时不传价格、不创建版本');
  state.configure('new-video');
  assert.equal(state.configuration.value.enabled, false);
  assert.equal(state.price.value.retainedFor, undefined);
  scope.stop();
});
test('同一供应商同ID已有多种身份时不猜配置，不允许目录勾选或手动覆盖', async () => {
  const first = { ...blankModel('TEXT'), id: 8, connectionId: 21, modelId: 'shared-id' };
  const stored = [{ model: first, prices: [] }, { model: { ...first, id: 9, protocol: 'openai-responses' }, prices: [] }];
  const rows = [{ modelId: 'shared-id', displayName: '同ID' }, { modelId: 'new-id', displayName: '新ID' }];
  const scope = effectScope();
  const state = scope.run(() => useCatalogImport('TEXT', async () => ({ models: rows, truncated: false }), () => true, provider, () => stored));
  await state.fetchModels();
  state.selectionChanged(rows);
  assert.deepEqual([...state.selected.value], ['new-id']);
  assert.equal(state.ambiguousIds.value.has('shared-id'), true);
  assert.throws(() => state.addManualModel('shared-id'), /已有多个配置/);
  scope.stop();
});
test('已保存价格只沿用当前生效且启用的版本，不能借给新ID或不同用途协议', () => {
  const model = { ...blankModel('VIDEO'), modelId: 'saved', enabled: true };
  const price = { enabled: true, effectiveAt: '2026-01-01T00:00:00Z', unitPriceMicro: '1000000', rateUncachedInput: null,
    rateOutput: null, rateCacheRead: null, rateCacheWrite: null, costEvidence: '原价目' };
  const view = { model, prices: [price] };
  const retained = retainedImportPrice(view, Date.parse('2026-10-25T00:00:00Z'));
  assert.equal(importPriceIssue(model, retained), null);
  for (const patch of [{ modelId: 'other' }, { kind: 'IMAGE' }, { protocol: 'yuanai-video' }]) assert.match(importPriceIssue({ ...model, ...patch }, retained), /启用前/);
  for (const changed of [{ ...price, enabled: false }, { ...price, effectiveAt: '2099-01-01T00:00:00Z' }]) {
    assert.match(importPriceIssue(model, retainedImportPrice({ model, prices: [changed] })), /启用前/);
  }
});
test('模型二级菜单只保留四类模型，分类元信息与模型实际类型对应', () => {
  const group = navigation.find(row => row.key === 'models');
  assert.deepEqual(group.items.map(row => [row.path, row.modelKind ?? null]), [
    ['/models/text', 'TEXT'], ['/models/image', 'IMAGE'], ['/models/video', 'VIDEO'], ['/models/transcription', 'TRANSCRIPTION'],
  ]);
  assert.ok(group.items.every(row => row.permission === 'models'));
});
test('分类页固定模型类型，包含不同供应商，旧供应商参数不再决定列表归属', () => {
  const row = { model: { ...blankModel('VIDEO'), connectionId: 21 }, prices: [] };
  assert.equal(modelBelongsToPage(row, 'VIDEO'), true);
  assert.equal(modelBelongsToPage(row, 'TEXT'), false);
  assert.equal(modelBelongsToPage({ ...row, model: { ...row.model, connectionId: 22 } }, 'VIDEO'), true);
  assert.equal(routeModelKind('TRANSCRIPTION'), 'TRANSCRIPTION');
  assert.equal(routeModelKind('video'), null);
});

test('获取模型可选择零模型供应商，选择弹窗关闭完成后才进入目录或编辑配置', async () => {
  const zero = { ...provider, id: 24, modelCount: 0 };
  const scope = effectScope();
  const state = scope.run(() => useModelProviderActions(async () => [provider, zero]));
  try {
    await state.openPicker();
    assert.deepEqual(state.providers.value.map(row => row.id), [21, 24]);
    state.selectedId.value = 24;
    let finish;
    const transition = state.choose(false, completion => new Promise(resolve => { finish = () => { completion(); resolve(); }; }));
    assert.equal(state.dialog.value.kind, 'select');
    assert.equal(state.closing.value, true);
    finish(); await transition;
    assert.equal(state.dialog.value.kind, 'catalog');
    assert.equal(state.dialog.value.provider.id, 24);
    state.dismiss(); await state.openPicker();
    state.selectedId.value = 21;
    await state.choose(true, async completion => completion());
    assert.equal(state.dialog.value.kind, 'form');
    assert.equal(state.dialog.value.provider.id, 21);
  } finally { scope.stop(); }
});

test('供应商读取失败保留错误且不伪装空列表，重试成功才能继续', async () => {
  let fail = true; let closed = false;
  const scope = effectScope();
  const state = scope.run(() => useModelProviderActions(async () => {
    if (fail) throw new ApiError('SERVER_ERROR', '供应商读取失败', '', 503);
    return [provider];
  }));
  try {
    await state.openPicker();
    assert.equal(state.providers.value, null);
    assert.match(state.error.value, /供应商读取失败/);
    await state.choose(false, async () => { closed = true; });
    assert.equal(closed, false);
    fail = false; await state.reload();
    assert.equal(state.error.value, null);
    assert.equal(state.providers.value.length, 1);
  } finally { scope.stop(); }
});

for (const leave of ['关闭', '卸载']) test(`供应商读取中${leave}会取消请求，迟到结果不恢复弹窗`, async () => {
  let finish; let signal;
  const scope = effectScope();
  const state = scope.run(() => useModelProviderActions(input => { signal = input; return new Promise(resolve => { finish = resolve; }); }));
  const loading = state.openPicker();
  if (leave === '关闭') await state.closePicker(async completion => completion());
  else scope.stop();
  assert.equal(signal.aborted, true);
  finish([provider]); await loading;
  assert.equal(state.dialog.value, null);
  assert.equal(state.providers.value, null);
  assert.equal(state.loading.value, false);
  scope.stop();
});

test('新增供应商保存后可直接获取，未知保存关闭后从获取模型重新核对零模型项', async () => {
  const zero = { ...provider, id: 24, modelCount: 0 };
  const scope = effectScope();
  const state = scope.run(() => useModelProviderActions(async () => [zero]));
  try {
    state.openCreate();
    assert.deepEqual(state.dialog.value, { kind: 'form', provider: null });
    assert.equal(state.providerSaved(zero, true), true);
    assert.deepEqual(state.dialog.value, { kind: 'catalog', provider: zero });
    state.dismiss(); state.openCreate(); state.dismiss();
    await state.openPicker();
    assert.equal(state.providers.value[0].modelCount, 0);
    assert.match(providerUnconfirmedMessage, /获取模型/);
    assert.match(providerUnconfirmedMessage, /供应商选择处核对/);
    assert.match(providerUnconfirmedMessage, /避免重复保存/);
  } finally { scope.stop(); }
});
