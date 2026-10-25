import assert from 'node:assert/strict';
import { after, test } from 'node:test';
import { resolve } from 'node:path';
import { createServer } from 'vite';
import { effectScope } from 'vue';

const server = await createServer({ root: resolve(import.meta.dirname, '..'), configFile: false, appType: 'custom', logLevel: 'silent', server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true } });
after(() => server.close());
const { parseDiscovery, selectedModels, discoveredModelDraft, configurationIssue } = await server.ssrLoadModule('/src/modules/models/catalog/catalog.ts');
const { useCatalogImport, createCatalogValidationGuard } = await server.ssrLoadModule('/src/modules/models/catalog/use-catalog-import.ts');
const { blankModel } = await server.ssrLoadModule('/src/modules/models/types.ts');
const models = [{ modelId: 'text-a', displayName: '文字 A' }, { modelId: 'text-b', displayName: '文字 B' }, { modelId: 'image-c', displayName: '图片 C' }];

test('模型发现边界拒绝不完整响应和重复ID，丢弃多余凭据字段', () => {
  assert.deepEqual(parseDiscovery({ models, truncated: false, apiKey: 'never-return' }), { models, truncated: false });
  for (const value of [{ models }, { models: [{ modelId: '', displayName: '空' }], truncated: false }, { models: [models[0], models[0]], truncated: false }]) assert.throws(() => parseDiscovery(value));
});
test('同一目录可分别导入文字和图片模型，配置与输出互不共享', () => {
  const text = { ...discoveredModelDraft(models[0], 'TEXT'), contextWindow: 32000, maxOutputTokens: 4096, acceptsImages: true, reasoningEfforts: 'high' };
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
  assert.ok(chosen.every(row => row.enabled && row.connectionId === null && row.isDefault === undefined));
  assert.equal(text.enabled, false);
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
