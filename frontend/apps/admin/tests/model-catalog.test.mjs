import assert from 'node:assert/strict';
import { after, test } from 'node:test';
import { resolve } from 'node:path';
import { createServer } from 'vite';
import { effectScope } from 'vue';

const server = await createServer({ root: resolve(import.meta.dirname, '..'), configFile: false, appType: 'custom', logLevel: 'silent', server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true } });
after(() => server.close());
const { parseDiscovery, selectedModels, discoveredModelDraft, configurationIssue } = await server.ssrLoadModule('/src/modules/models/catalog/catalog.ts');
const { useCatalogImport, createCatalogValidationGuard, createCatalogSubmissionGuard } = await server.ssrLoadModule('/src/modules/models/catalog/use-catalog-import.ts');
const { ApiError } = await server.ssrLoadModule('/src/http/errors.ts');
const { createHttpClient } = await server.ssrLoadModule('/src/http/client.ts');
const { blankModel } = await server.ssrLoadModule('/src/modules/models/types.ts');
const { blankImportPrice, importPriceIssue, selectedPrices, catalogSaveReason } = await server.ssrLoadModule('/src/modules/models/catalog/import-pricing.ts');
const { applyProtocolCapabilities, protocolLabels } = await server.ssrLoadModule('/src/modules/models/protocol-capabilities.ts');
const models = [{ modelId: 'text-a', displayName: '文字 A' }, { modelId: 'text-b', displayName: '文字 B' }, { modelId: 'image-c', displayName: '图片 C' }];

test('模型发现边界拒绝不完整响应和重复ID，丢弃多余凭据字段', () => {
  assert.deepEqual(parseDiscovery({ models, truncated: false, apiKey: 'never-return' }), { models, truncated: false });
  for (const value of [{ models }, { models: [{ modelId: '', displayName: '空' }], truncated: false }, { models: [models[0], models[0]], truncated: false }]) assert.throws(() => parseDiscovery(value));
});
test('同一目录可分别导入文字和图片模型，配置与输出互不共享', () => {
  const text = { ...discoveredModelDraft(models[0], 'TEXT'), contextWindow: 32000, maxOutputTokens: 4096, acceptsImages: true, reasoningEfforts: 'high', enabled: true };
  const image = { ...discoveredModelDraft(models[2], 'IMAGE'), displayName: '独立图片名称', protocol: 'ark-image', inputTypes: 'text,image', supportsCancel: true };
  const configurations = new Map([['text-a', text], ['image-c', image]]);
  const chosen = selectedModels(models, new Set(['text-a', 'image-c']), configurations);
  assert.deepEqual(chosen.map(row => row.modelId), ['text-a', 'image-c']);
  assert.equal(chosen[0].kind, 'TEXT');
  assert.equal(chosen[0].contextWindow, 32000);
  assert.equal(chosen[0].acceptsImages, true);
  assert.equal(chosen[0].reasoningEfforts, 'high');
  assert.equal(chosen[1].kind, 'IMAGE');
  assert.equal(chosen[1].protocol, 'ark-image');
  assert.equal(chosen[1].displayName, '独立图片名称');
  assert.equal(chosen[1].supportsCancel, true);
  assert.equal(chosen[1].contextWindow, null);
  assert.ok(chosen.every(row => row.connectionId === null && row.isDefault === undefined));
  assert.equal(chosen[0].enabled, true);
  assert.equal(chosen[1].enabled, false, '未明确开启的模型保持停用');
  assert.equal(text.enabled, true);
  chosen[0].contextWindow = 64000;
  assert.equal(text.contextWindow, 32000);
  assert.equal(image.contextWindow, null);
  assert.throws(() => selectedModels(models, new Set(['text-a', 'not-in-list']), configurations));
  assert.throws(() => selectedModels(models, new Set(['text-b']), configurations));
  const many = Array.from({ length: 201 }, (_, i) => ({ modelId: `m${i}`, displayName: `m${i}` }));
  assert.throws(() => selectedModels(many, new Set(many.map(row => row.modelId)), configurations));
});

test('目录 ID 不推测能力，保存前逐个校验类型、协议和实际能力', () => {
  const text = discoveredModelDraft(models[2], 'TEXT');
  assert.equal(text.kind, 'TEXT');
  assert.equal(text.acceptsImages, false);
  assert.equal(text.contextWindow, null);
  assert.match(configurationIssue(text), /上下文/);
  text.contextWindow = 32000;
  text.maxOutputTokens = 64000;
  assert.match(configurationIssue(text), /最大输出/);
  text.maxOutputTokens = 4096;
  text.protocol = 'openai-image';
  assert.match(configurationIssue(text), /协议/);
  text.protocol = 'openai-responses';
  assert.equal(configurationIssue(text), null);
  const transcription = discoveredModelDraft(models[0], 'TRANSCRIPTION');
  assert.match(configurationIssue(transcription), /音频时长/);
  transcription.maxDurationSeconds = 900;
  assert.equal(configurationIssue(transcription), null);
  const video = discoveredModelDraft(models[0], 'VIDEO');
  assert.match(configurationIssue(video), /可接收/);
  video.inputTypes = 'text';
  assert.match(configurationIssue(video), /视频时长/);
  video.maxDurationSeconds = 10;
  assert.equal(configurationIssue(video), null);
});

test('6 秒视频接口由显式协议选择配置，不由 Grok 名称猜测；不能声明整段视频输入', () => {
  assert.equal(protocolLabels['yuanai-video'], 'Grok 视频（YuanAI）');
  const draft = discoveredModelDraft({ modelId: 'grok-imagine-video-6s', displayName: 'Grok' }, 'VIDEO');
  assert.equal(draft.protocol, 'openai-video');
  assert.equal(draft.inputTypes, null);
  const configured = applyProtocolCapabilities({ ...draft, protocol: 'yuanai-video' });
  assert.equal(configured.protocol, 'yuanai-video');
  assert.equal(configured.inputTypes, 'text,image');
  assert.equal(configured.maxDurationSeconds, 6);
  assert.equal(configured.supportsCancel, false);
  assert.equal(configurationIssue(configured), null);
  for (const invalid of [{ inputTypes: 'text,image,video' }, { maxDurationSeconds: 15 }, { supportsCancel: true }]) {
    assert.match(configurationIssue({ ...configured, ...invalid }), /视频接口/);
  }
});

test('每模型独立价格，停用可不填价格，启用必须价格就绪且不借用别的模型价格', () => {
  const first = { ...blankModel('VIDEO'), modelId: 'v1', enabled: true };
  const second = { ...blankModel('VIDEO'), modelId: 'v2', enabled: false };
  assert.match(importPriceIssue(first, blankImportPrice()), /启用前/);
  assert.equal(importPriceIssue(second, blankImportPrice()), null);
  const price = { ...blankImportPrice(), configured: true, unitPrice: 2.5 };
  assert.equal(importPriceIssue(first, price), null);
  const selected = selectedPrices([first, second], new Map([['v1', price], ['v2', blankImportPrice()]]));
  assert.equal(selected.length, 1);
  assert.equal(selected[0].modelId, 'v1');
  assert.deepEqual(selected[0].price, { unitPricePointsDecimal: 2.5, reason: catalogSaveReason });
  assert.throws(() => selectedPrices([{ ...second, enabled: true }], new Map([['v1', price]])), /v2.*启用前/);
  selected[0].price.unitPricePointsDecimal = 99;
  assert.equal(price.unitPrice, 2.5);
});

test('文本价格须明确填写四项，零价允许，不再要求成本说明或发送虚构依据', () => {
  const model = { ...blankModel('TEXT'), modelId: 't1', enabled: true };
  const price = { ...blankImportPrice(), configured: true, rateUncachedInput: 0,
    rateOutput: 1.5, rateCacheRead: 0, rateCacheWrite: 0 };
  assert.equal(importPriceIssue(model, price), null);
  for (const patch of [{ rateOutput: null }, { rateCacheRead: -1 }]) assert.ok(importPriceIssue(model, { ...price, ...patch }));
  const [output] = selectedPrices([model], new Map([['t1', price]]));
  assert.equal(output.price.rateUncachedInput, 0);
  assert.equal(output.price.rateOutput, 1.5);
  assert.equal(Object.hasOwn(output.price, 'costEvidence'), false);
});

function deferred() {
  let resolve;
  let reject;
  const promise = new Promise((accept, decline) => { resolve = accept; reject = decline; });
  return { promise, resolve, reject };
}

test('URL、Key、目录协议变化立即取消旧发现，旧结果不能覆盖新请求', async () => {
  const calls = [];
  const scope = effectScope();
  const state = scope.run(() => useCatalogImport('TEXT', (input, signal) => {
    const result = deferred();
    calls.push({ input, signal, result });
    return result.promise;
  }));
  state.access.value = { baseUrl: 'https://first.example/v1', apiKey: 'first-key', protocol: 'openai-completions' };
  const first = state.fetchModels();
  await state.fetchModels();
  assert.equal(calls.length, 1, '重复点击不发起第二个请求');
  assert.equal(calls[0].input.connectionId, null);
  state.access.value.apiKey = 'second-key';
  assert.equal(calls[0].signal.aborted, true);
  const second = state.fetchModels();
  calls[0].result.resolve({ models: [models[0]], truncated: false });
  await first;
  assert.equal(state.result.value, null);
  assert.equal(state.fetching.value, true);
  calls[1].result.resolve({ models, truncated: false });
  await second;
  assert.equal(state.result.value.models.length, 3);
  state.selectionChanged([models[0], models[2]]);
  assert.equal(state.selected.value.size, 2);
  state.access.value.baseUrl = 'https://second.example/v1';
  assert.equal(state.result.value, null);
  assert.equal(state.selected.value.size, 0);
  const third = state.fetchModels();
  state.access.value.protocol = 'anthropic-messages';
  assert.equal(calls[2].signal.aborted, true);
  calls[2].result.resolve({ models, truncated: false });
  await third;
  assert.equal(state.result.value, null);
  scope.stop();
  assert.equal(state.access.value.apiKey, '');
});

test('独立配置在切换、搜索后的勾选和重新勾选之间保留，不影响其他模型', async () => {
  const scope = effectScope();
  const state = scope.run(() => useCatalogImport('TEXT', async () => ({ models, truncated: false })));
  await state.fetchModels();
  state.selectionChanged([models[0], models[1]]);
  state.configuration.value.contextWindow = 32000;
  state.configuration.value.maxOutputTokens = 4096;
  state.configure('text-b');
  assert.equal(state.configuration.value.contextWindow, null);
  const image = { ...blankModel('IMAGE'), modelId: 'text-b', displayName: '图片 B', protocol: 'ark-image', inputTypes: 'text' };
  state.setConfiguration(image);
  assert.equal(state.configurations.value.get('text-a').kind, 'TEXT');
  state.selectionChanged([models[0]]);
  assert.equal(state.editingId.value, 'text-a');
  state.selectionChanged([models[0], models[1], { modelId: 'outside', displayName: '不在目录' }]);
  assert.equal(state.selected.value.size, 2);
  state.configure('text-b');
  assert.equal(state.configuration.value.kind, 'IMAGE');
  assert.equal(state.configuration.value.protocol, 'ark-image');
  assert.equal(state.configurations.value.get('text-a').contextWindow, 32000);
  scope.stop();
});

test('手动追加多个 ID 复用同一列表、逐项独立保存草稿，重复 ID 不重复添加', async () => {
  const scope = effectScope();
  const state = scope.run(() => useCatalogImport('VIDEO', async () => ({ models, truncated: false })));
  state.addManualModel(' v-one ');
  state.configuration.value.enabled = true;
  state.setPrice({ ...blankImportPrice(), configured: true, unitPrice: 1 });
  state.addManualModel('v-two');
  assert.equal(state.selected.value.size, 2);
  assert.equal(state.configuration.value.enabled, false);
  assert.equal(state.price.value.configured, false);
  state.addManualModel('v-one');
  assert.equal(state.result.value.models.length, 2);
  assert.equal(state.configuration.value.enabled, true);
  assert.equal(state.price.value.unitPrice, 1);
  state.setConfiguration({ ...state.configuration.value, kind: 'IMAGE', protocol: 'openai-image' });
  assert.equal(state.price.value.configured, false, '更换计价单位后必须重新确认价格');
  assert.equal(state.configurations.value.get('v-two').enabled, false);
  for (const id of ['', 'x'.repeat(201), 'a\nb']) assert.throws(() => state.addManualModel(id));
  scope.stop();
  assert.equal(state.prices.value.size, 0);
});

test('失败保留 URL 和 Key 以便重试，退出会取消请求并清除密钥和草稿', async () => {
  const pending = deferred();
  const calls = [];
  const scope = effectScope();
  const state = scope.run(() => useCatalogImport('TEXT', (input, signal) => {
    calls.push({ input, signal });
    return calls.length === 1 ? Promise.reject(new Error('目录暂不可用')) : pending.promise;
  }));
  state.access.value = { baseUrl: 'https://retry.example/v1', apiKey: 'retry-key', protocol: 'openai-completions' };
  await state.fetchModels();
  assert.equal(state.access.value.baseUrl, 'https://retry.example/v1');
  assert.equal(state.access.value.apiKey, 'retry-key');
  assert.ok(state.error.value);
  const retry = state.fetchModels();
  scope.stop();
  assert.equal(calls[1].signal.aborted, true);
  assert.equal(state.access.value.apiKey, '');
  pending.resolve({ models, truncated: false });
  await retry;
  assert.equal(state.result.value, null);
  assert.equal(state.configurations.value.size, 0);
});

test('等待表单校验期间关闭或卸载，校验完成不能继续发现或导入', async () => {
  for (const reason of ['close', 'unmount']) {
    const guard = createCatalogValidationGuard();
    const checked = deferred();
    let requested = 0;
    const action = (async () => {
      if (await guard.validate(() => checked.promise)) requested++;
    })();
    guard.close();
    checked.resolve(true);
    await action;
    assert.equal(requested, 0, reason);
    assert.equal(await guard.validate(async () => true), false, '过渡期的新点击也不能开始校验');
  }
});

test('等待校验期间连续提交只执行一次，输入变更使已通过的旧校验失效', async () => {
  const guard = createCatalogValidationGuard();
  const checked = deferred();
  let validations = 0;
  let submitted = 0;
  async function save() {
    if (await guard.validate(() => { validations++; return checked.promise; })) submitted++;
  }
  const first = save();
  await save();
  checked.resolve(true);
  await first;
  assert.equal(validations, 1);
  assert.equal(submitted, 1);
  const next = deferred();
  const oldValidation = guard.validate(() => next.promise);
  guard.invalidate();
  next.resolve(true);
  assert.equal(await oldValidation, false);
  assert.equal(await guard.validate(async () => true), true, '有效的新输入可重新校验');
});

test('导入只有明确4xx拒绝可修改重试，网络、超时、响应异常及5xx均冻结提交', async () => {
  const uncertain = [new ApiError('NETWORK', '连接中断'), new ApiError('TIMEOUT', '等待超时'),
    new ApiError('BAD_RESPONSE', '响应损坏'), new ApiError('INTERNAL_ERROR', '服务异常', '', 500),
    new ApiError('BAD_REQUEST', '错误代码不能替代真实HTTP状态', '', 502), new Error('未知失败')];
  for (const cause of uncertain) {
    const guard = createCatalogSubmissionGuard();
    guard.recordFailure(cause);
    assert.equal(guard.unconfirmed.value, true);
    assert.equal(guard.canEdit(), false);
    guard.recordFailure(new ApiError('BAD_REQUEST', '后来的其他错误', '', 400));
    assert.equal(guard.canEdit(), false, '不允许后来的错误清除未确认状态');
  }
  for (const status of [400, 401, 403, 404, 409, 422, 429]) {
    const guard = createCatalogSubmissionGuard();
    const http = createHttpClient({ base: 'http://fixture.invalid', fetch: async () => Response.json({
      code: 'BAD_REQUEST', message: '明确拒绝', data: null, traceId: 'fixture',
    }, { status }) });
    await assert.rejects(http.post('/models/import', {}), cause => {
      assert.equal(cause.httpStatus, status);
      guard.recordFailure(cause);
      return true;
    });
    assert.equal(guard.canEdit(), true, String(status));
  }
});

test('未确认导入保留各模型草稿，阻止再发现、增减选择、改能力和价格，关闭仍可清理密钥', async () => {
  let discoveries = 0;
  const scope = effectScope();
  const guard = createCatalogSubmissionGuard();
  const state = scope.run(() => useCatalogImport('VIDEO', async () => {
    discoveries++; return { models, truncated: false };
  }, guard.canEdit));
  state.access.value.apiKey = 'fixture-only';
  state.addManualModel('video-a');
  state.configuration.value.maxDurationSeconds = 6;
  state.setPrice({ ...blankImportPrice(), configured: true, unitPrice: 2 });
  state.addManualModel('video-b');
  const before = JSON.stringify([...state.configurations.value]);
  const beforePrices = JSON.stringify([...state.prices.value]);
  guard.recordFailure(new ApiError('NETWORK', '写入结果未知'));
  await state.fetchModels();
  state.selectionChanged([]);
  state.configure('video-a');
  state.setConfiguration({ ...state.configuration.value, displayName: '不得覆盖', enabled: true });
  state.setPrice({ ...blankImportPrice(), configured: true, unitPrice: 99 });
  assert.throws(() => state.addManualModel('video-c'), /提交结果未确认/);
  assert.equal(discoveries, 0);
  assert.equal(state.selected.value.size, 2);
  assert.equal(state.editingId.value, 'video-b');
  assert.equal(JSON.stringify([...state.configurations.value]), before);
  assert.equal(JSON.stringify([...state.prices.value]), beforePrices);
  assert.equal(state.access.value.apiKey, 'fixture-only');
  scope.stop();
  assert.equal(state.access.value.apiKey, '');
  assert.equal(state.configurations.value.size, 0);
});
