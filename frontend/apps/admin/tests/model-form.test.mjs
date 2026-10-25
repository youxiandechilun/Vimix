import assert from 'node:assert/strict';
import { after, test } from 'node:test';
import { resolve } from 'node:path';
import { createServer } from 'vite';

const server = await createServer({ root: resolve(import.meta.dirname, '..'), configFile: false, appType: 'custom', logLevel: 'silent', server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true } });
after(() => server.close());
const { configuredReasoning, modelCapacityOptions, modelEditInput, normalizeServiceUrl, serviceUrlError, splitOptions, providerLabel } = await server.ssrLoadModule('/src/modules/models/model-form.ts');
const { blankModel } = await server.ssrLoadModule('/src/modules/models/types.ts');
const initial = { ...blankModel('TEXT'), id: 9, code: 'text-a', displayName: '文字 A', connectionId: 21,
  baseUrl: 'https://example.invalid/v1', provider: '共享供应商', modelId: 'vision-model', protocol: 'openai-responses',
  acceptsImages: true, contextWindow: 64000, maxOutputTokens: 4096, reasoningEfforts: 'high' };

test('能力配置可编辑名称、调用协议和独立能力，保留模型ID与归属且不携带凭据草稿', () => {
  const draft = { ...initial, displayName: ' 新名称 ', protocol: 'openai-completions', contextWindow: 32000 };
  const saved = modelEditInput(draft, initial, 'manual');
  assert.equal(saved.displayName, '新名称');
  assert.equal(saved.modelId, initial.modelId);
  assert.equal(saved.protocol, 'openai-completions');
  assert.equal(saved.contextWindow, 32000);
  assert.equal(saved.connectionId, 21);
  assert.equal(saved.baseUrl, initial.baseUrl);
  assert.equal('connection' in saved, false);
  assert.equal('directApiKey' in saved, false);
  assert.equal(draft.displayName, ' 新名称 ');
});
test('模型编辑拒绝创建孤立模型、更换供应商、类型、开发标识或直接改URL与凭据引用', () => {
  for (const patch of [{ id: 0 }, { modelId: 'another-model' }, { connectionId: 22 }, { kind: 'IMAGE' }, { isDev: true }, { provider: '别的供应商' },
    { baseUrl: 'https://other.invalid/v1' }, { apiKeyEnv: 'OTHER_KEY' }]) {
    assert.throws(() => modelEditInput({ ...initial, ...patch }, initial, 'manual'), /不能在模型编辑/);
  }
  assert.throws(() => modelEditInput(blankModel('TEXT'), blankModel('TEXT'), 'provider'));
});
test('显示名可留空回到模型ID，K容量选项保留既有非标准值且不改实际容量', () => {
  assert.equal(modelEditInput({ ...initial, displayName: ' ' }, initial, 'provider').displayName, initial.modelId);
  const context = modelCapacityOptions(64000, 'context');
  const output = modelCapacityOptions(12000, 'output');
  assert.ok(context.some(row => row.value === 64000 && row.label === '64,000'));
  assert.ok(context.some(row => row.value === 128 * 1024 && row.label === '128K'));
  assert.ok(output.some(row => row.value === 12000));
  assert.equal(modelEditInput(initial, initial, 'manual').contextWindow, 64000);
});
test('无供应商关联的既有环境变量模型只保留原凭据引用，不创建新连接', () => {
  const legacy = { ...initial, connectionId: null, apiKeyEnv: 'MODEL_KEY' };
  assert.equal(modelEditInput(legacy, legacy, 'manual').apiKeyEnv, 'MODEL_KEY');
  assert.equal(modelEditInput(legacy, legacy, 'manual').connectionId, null);
});
test('分类列表准确显示供应商保存的名称，不把自定义名称再次映射为接口厂商', () => {
  assert.equal(providerLabel({ ...initial, provider: 'openai' }), 'openai');
  assert.equal(providerLabel({ ...initial, connectionId: null, provider: 'openai' }), 'OpenAI 服务');
  assert.equal(providerLabel({ ...initial, isDev: true }), '本机开发模拟');
});
test('服务URL与后端采用相同尾斜杠规则，拒绝带凭据、查询、片段和远程HTTP', () => {
  assert.equal(normalizeServiceUrl(' https://example.invalid/v1/// '), 'https://example.invalid/v1');
  assert.equal(serviceUrlError('https://example.invalid/v1'), null);
  assert.equal(serviceUrlError('http://127.0.0.1:18000/v1'), null);
  for (const value of ['', 'http://remote.invalid/v1', 'https://user:password@example.invalid/v1',
    'https://example.invalid/v1?key=secret', 'https://example.invalid/v1#fragment']) assert.equal(typeof serviceUrlError(value), 'string');
});
test('已配置扩展选项不静默丢弃；默认思考不指定参数，手动配置才提交', () => {
  assert.deepEqual(splitOptions('text, image, custom'), ['text', 'image', 'custom']);
  assert.deepEqual(splitOptions(null), []);
  assert.equal(configuredReasoning('provider', 'low,high'), null);
  assert.equal(configuredReasoning('manual', ' low, high '), 'low,high');
  assert.equal(modelEditInput(initial, initial, 'provider').reasoningEfforts, null);
});
