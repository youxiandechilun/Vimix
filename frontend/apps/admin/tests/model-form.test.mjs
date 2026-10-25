import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { createServer } from "vite";

const server = await createServer({ root: resolve(import.meta.dirname, ".."), configFile: false, appType: "custom", logLevel: "silent", server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true } });
after(() => server.close());
const { configuredReasoning, createModelDraft, modelDiscoveryInput, modelSaveInput, newModelCode, normalizeServiceUrl,
  requiresApiKey, serviceUrlError, splitOptions } = await server.ssrLoadModule("/src/modules/models/model-form.ts");
const { createModelIdDiscovery } = await server.ssrLoadModule("/src/modules/models/model-id-discovery.ts");
const { blankModel } = await server.ssrLoadModule("/src/modules/models/types.ts");

function savedModel() {
  return { ...blankModel('TEXT'), id: 9, code: 'text-a', displayName: '文字 A', connectionId: 21,
    baseUrl: 'https://example.invalid/v1', provider: '共享服务', modelId: 'vision-model', protocol: 'openai-responses',
    acceptsImages: true, contextWindow: 64000, maxOutputTokens: 4096, reasoningEfforts: 'high' };
}

test('新增直接带入临时 URL 和 Key，编辑时只回显 URL 而不回显密钥', () => {
  const initial = blankModel('TEXT');
  const credentials = { baseUrl: 'https://example.invalid/v1', apiKey: 'temporary-key' };
  const fresh = createModelDraft(initial, credentials);
  assert.equal(fresh.directBaseUrl, credentials.baseUrl);
  assert.equal(fresh.directApiKey, credentials.apiKey);
  assert.match(fresh.code, /^[a-z0-9][a-z0-9._-]{1,63}$/);
  assert.equal(requiresApiKey(fresh, initial), true);
  const editing = createModelDraft(savedModel(), credentials);
  assert.equal(editing.directBaseUrl, savedModel().baseUrl);
  assert.equal(editing.directApiKey, '');
  assert.equal(editing.code, 'text-a');
  assert.equal(credentials.apiKey, 'temporary-key');
});

test('编辑无 URL 或 Key 变化时保留当前连接与凭据，获取目录仅引用当前连接', () => {
  const initial = savedModel();
  const draft = createModelDraft(initial);
  draft.directBaseUrl += '///';
  assert.equal(requiresApiKey(draft, initial), false);
  assert.deepEqual(modelDiscoveryInput(draft, initial, 'openai-completions'), {
    baseUrl: initial.baseUrl, apiKey: '', connectionId: initial.connectionId, protocol: 'openai-completions',
  });
  const saved = modelSaveInput(draft, initial, 'manual');
  assert.equal(saved.connection, undefined);
  assert.deepEqual(saved.model, initial);
});

test('修改 URL 必须提供新 Key，不能借用当前连接向不同地址获取模型 ID', () => {
  const initial = savedModel();
  const draft = createModelDraft(initial);
  draft.directBaseUrl = 'https://other.invalid/v1';
  assert.equal(requiresApiKey(draft, initial), true);
  assert.throws(() => modelDiscoveryInput(draft, initial, 'openai-completions'), /API Key/);
  draft.directApiKey = ' new-key ';
  assert.deepEqual(modelDiscoveryInput(draft, initial, 'anthropic-messages'), {
    baseUrl: draft.directBaseUrl, apiKey: 'new-key', connectionId: null, protocol: 'anthropic-messages',
  });
});

test('修改 Key 只为当前模型创建连接，不改共享模型或其独立协议与能力', () => {
  const initial = savedModel();
  const before = structuredClone(initial);
  const draft = createModelDraft(initial);
  draft.directApiKey = ' new-key ';
  const { model, connection } = modelSaveInput(draft, initial, 'manual');
  assert.deepEqual(connection, { id: 0, displayName: initial.displayName, baseUrl: initial.baseUrl, apiKey: 'new-key' });
  assert.equal(model.connectionId, null);
  for (const field of ['modelId', 'protocol', 'acceptsImages', 'contextWindow', 'maxOutputTokens', 'reasoningEfforts']) assert.equal(model[field], initial[field]);
  assert.equal('directApiKey' in model, false);
  assert.equal('directBaseUrl' in model, false);
  assert.equal('accessMode' in model, false);
  assert.deepEqual(initial, before);
});

test('旧环境变量模型留空保留原配置，获取模型目录时须显式填写 Key', () => {
  const initial = { ...savedModel(), connectionId: null, apiKeyEnv: 'MODEL_KEY' };
  const draft = createModelDraft(initial);
  assert.equal(modelSaveInput(draft, initial, 'manual').connection, undefined);
  assert.equal(modelSaveInput(draft, initial, 'manual').model.apiKeyEnv, 'MODEL_KEY');
  assert.throws(() => modelDiscoveryInput(draft, initial, 'openai-completions'), /API Key/);
});

test('服务 URL 使用与后端一致的尾斜杠规则并拒绝带凭据、查询或远程 HTTP 的地址', () => {
  assert.equal(normalizeServiceUrl(' https://example.invalid/v1/// '), 'https://example.invalid/v1');
  assert.equal(serviceUrlError('https://example.invalid/v1'), null);
  assert.equal(serviceUrlError('http://127.0.0.1:18000/v1'), null);
  for (const value of ['', 'http://remote.invalid/v1', 'https://user:password@example.invalid/v1',
    'https://example.invalid/v1?key=secret', 'https://example.invalid/v1#fragment']) assert.equal(typeof serviceUrlError(value), 'string');
  assert.notEqual(normalizeServiceUrl('https://EXAMPLE.invalid:443/v1'), normalizeServiceUrl('https://example.invalid/v1'));
});

test("已配置的扩展能力原样保留，不把未知选项静默丢弃", () => {
  assert.deepEqual(splitOptions("text, image, custom"), ["text", "image", "custom"]);
  assert.deepEqual(splitOptions(null), []);
});

test("默认思考设置不指定参数，手动配置才提交支持的值", () => {
  assert.equal(blankModel('TEXT').reasoningEfforts, null);
  assert.equal(configuredReasoning('provider', null), null);
  assert.equal(configuredReasoning('provider', 'low,high'), null);
  assert.equal(configuredReasoning('manual', ' low, high '), 'low,high');
  assert.equal(configuredReasoning('manual', ''), null);
});

test('获取模型 ID 会取消旧请求，忽略过期结果和过期错误，关闭时清空目录', async () => {
  const pending = [];
  let state;
  const discovery = createModelIdDiscovery((input, signal) => new Promise((resolve, reject) => pending.push({ input, signal, resolve, reject })),
    next => { state = next; }, () => '获取失败');
  const input = { baseUrl: 'https://example.invalid/v1', apiKey: 'secret', connectionId: null, protocol: 'openai-completions' };
  const first = discovery.fetch(input);
  assert.equal(state.fetching, true);
  const second = discovery.fetch({ ...input, baseUrl: 'https://other.invalid/v1' });
  assert.equal(pending[0].signal.aborted, true);
  const current = { models: [{ modelId: 'current', displayName: '当前模型' }], truncated: false };
  pending[1].resolve(current);
  await second;
  pending[0].resolve({ models: [{ modelId: 'old', displayName: '旧模型' }], truncated: false });
  await first;
  assert.deepEqual(state, { fetching: false, result: current, error: '' });
  const third = discovery.fetch(input);
  discovery.invalidate();
  assert.equal(pending[2].signal.aborted, true);
  pending[2].reject(new Error('过期失败'));
  await third;
  assert.deepEqual(state, { fetching: false, result: null, error: '' });
  assert.equal(JSON.stringify(state).includes('secret'), false);
});

test('当前模型目录请求失败显示错误，再次获取可恢复', async () => {
  let shouldFail = true;
  let state;
  const result = { models: [], truncated: false };
  const discovery = createModelIdDiscovery(async () => { if (shouldFail) throw new Error('失败'); return result; },
    next => { state = next; }, () => '无法获取模型 ID');
  const input = { baseUrl: 'https://example.invalid/v1', apiKey: 'key', connectionId: null, protocol: 'openai-completions' };
  await discovery.fetch(input);
  assert.deepEqual(state, { fetching: false, result: null, error: '无法获取模型 ID' });
  shouldFail = false;
  await discovery.fetch(input);
  assert.deepEqual(state, { fetching: false, result, error: '' });
});

test('校验期间关闭、卸载或修改连接输入后，不会再用当前连接 Key 发起目录请求', async () => {
  for (const action of ['关闭', '卸载', '修改 URL']) {
    let finishValidation;
    let requestCount = 0;
    let inputCount = 0;
    let state;
    const validation = new Promise(resolve => { finishValidation = resolve; });
    const discovery = createModelIdDiscovery(async () => { requestCount++; return { models: [], truncated: false }; },
      next => { state = next; }, () => '获取失败');
    const initial = savedModel();
    const draft = createModelDraft(initial);
    const pending = discovery.fetchAfterValidation(() => validation, () => {
      inputCount++;
      return modelDiscoveryInput(draft, initial, 'openai-completions');
    });
    if (action === '修改 URL') { draft.directBaseUrl = 'https://other.invalid/v1'; discovery.invalidate(); }
    else { discovery.dispose(); draft.directApiKey = ''; }
    finishValidation(true);
    await pending;
    assert.equal(requestCount, 0, `${action} 后不发出 HTTP 请求`);
    assert.equal(inputCount, 0, `${action} 后不再读取连接及密钥`);
    assert.deepEqual(state, { fetching: false, result: null, error: '' });
  }
});

test('关闭后不能恢复目录请求，已在途响应也不能恢复加载状态或结果', async () => {
  let completeRequest;
  let requestCount = 0;
  let state;
  const discovery = createModelIdDiscovery(() => { requestCount++; return new Promise(resolve => { completeRequest = resolve; }); },
    next => { state = next; }, () => '获取失败');
  const input = { baseUrl: 'https://example.invalid/v1', apiKey: '', connectionId: 21, protocol: 'openai-completions' };
  const pending = discovery.fetch(input);
  discovery.dispose();
  await discovery.fetch(input);
  await discovery.fetchAfterValidation(async () => true, () => input);
  completeRequest({ models: [{ modelId: 'late', displayName: '迟到模型' }], truncated: false });
  await pending;
  assert.equal(requestCount, 1);
  assert.deepEqual(state, { fetching: false, result: null, error: '' });
});

test('同一轮重复点击并等待校验时，只有一个目录请求可以启动', async () => {
  let finishValidation;
  let requestCount = 0;
  const validation = new Promise(resolve => { finishValidation = resolve; });
  const discovery = createModelIdDiscovery(async () => { requestCount++; return { models: [], truncated: false }; },
    () => {}, () => '获取失败');
  const input = { baseUrl: 'https://example.invalid/v1', apiKey: '', connectionId: 21, protocol: 'openai-completions' };
  const first = discovery.fetchAfterValidation(() => validation, () => input);
  const second = discovery.fetchAfterValidation(() => validation, () => input);
  finishValidation(true);
  await Promise.all([first, second]);
  assert.equal(requestCount, 1);
});
