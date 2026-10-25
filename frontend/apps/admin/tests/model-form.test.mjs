import assert from 'node:assert/strict';
import { after, test } from 'node:test';
import { resolve } from 'node:path';
import { createServer } from 'vite';

const server = await createServer({ root: resolve(import.meta.dirname, '..'), configFile: false, appType: 'custom', logLevel: 'silent', server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true } });
after(() => server.close());
const { configuredReasoning, modelCapacityOptions, modelEditInput, normalizeServiceUrl, serviceUrlError, splitOptions, providerLabel } = await server.ssrLoadModule('/src/modules/models/model-form.ts');
const { changeDraftKind, modelDraftImportRow, newModelDraft, parseModelCapacity } = await server.ssrLoadModule('/src/modules/models/model-draft.ts');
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

test('目录候选只提供ID和名称，不凭模型名称推断视觉、思考或容量，也不携带保存身份和凭据', () => {
  const candidate = { modelId: 'gpt-vision-reasoning-128k', displayName: '上游显示名称' };
  const draft = newModelDraft(candidate, { kind: 'TEXT', protocol: 'openai-responses', modelIds: [] });
  assert.equal(draft.modelId, candidate.modelId);
  assert.equal(draft.displayName, candidate.displayName);
  assert.equal(draft.protocol, 'openai-responses');
  assert.equal(draft.acceptsImages, false);
  assert.equal(draft.reasoningEfforts, null);
  assert.equal(draft.contextWindow, null);
  assert.equal(draft.maxOutputTokens, null);
  for (const key of ['id', 'connectionId', 'code', 'provider', 'baseUrl', 'apiKeyEnv', 'enabled', 'isDev', 'updatedAt']) assert.equal(key in draft, false);
  assert.deepEqual(candidate, { modelId: 'gpt-vision-reasoning-128k', displayName: '上游显示名称' });
});

test('新模型必须明确填写真实容量后才能保存，最大输出不能超过上下文', () => {
  const draft = newModelDraft({ modelId: 'text-custom', displayName: '' }, { kind: 'TEXT', protocol: 'openai-completions', modelIds: [] });
  assert.throws(() => modelDraftImportRow(draft, 'provider'), /上下文窗口/);
  assert.throws(() => modelDraftImportRow({ ...draft, contextWindow: 64000 }, 'provider'), /最大输出/);
  assert.throws(() => modelDraftImportRow({ ...draft, contextWindow: 64000, maxOutputTokens: 96000 }, 'provider'), /最大输出/);
  const saved = modelDraftImportRow({ ...draft, contextWindow: 64000, maxOutputTokens: 12000 }, 'provider');
  assert.equal(saved.contextWindow, 64000);
  assert.equal(saved.maxOutputTokens, 12000);
});

test('草稿保存留空名称会回退模型ID，固定停用且不会沿用注入的既有身份、凭据或价格', () => {
  const draft = { ...newModelDraft({ modelId: 'text-custom', displayName: 'text-custom' }, { kind: 'TEXT', protocol: 'openai-responses', modelIds: [] }),
    displayName: ' ', contextWindow: 64000, maxOutputTokens: 12000, reasoningEfforts: 'low,high',
    id: 99, connectionId: 88, provider: '其他供应商', baseUrl: 'https://other.invalid', apiKeyEnv: 'OTHER_KEY', enabled: true, isDev: true,
    prices: [{ unitPriceMicro: '1000000' }] };
  const saved = modelDraftImportRow(draft, 'provider');
  assert.equal(saved.displayName, 'text-custom');
  assert.equal(saved.enabled, false);
  assert.equal(saved.isDev, false);
  assert.equal(saved.id, 0);
  assert.equal(saved.connectionId, null);
  assert.equal(saved.provider, '');
  assert.equal(saved.baseUrl, '');
  assert.equal(saved.apiKeyEnv, '');
  assert.equal(saved.reasoningEfforts, null);
  assert.equal('prices' in saved, false);
  assert.equal(modelDraftImportRow(draft, 'manual').reasoningEfforts, 'low,high');
  assert.equal(draft.enabled, true);
  assert.equal(draft.id, 99);
});

test('创建时更换类型保留ID和名称，旧的文本视觉、思考及容量不会流入新类型', () => {
  const draft = { ...newModelDraft({ modelId: 'multi-kind', displayName: '自定义名称' }, { kind: 'TEXT', protocol: 'openai-responses', modelIds: [] }),
    acceptsImages: true, reasoningEfforts: 'high', contextWindow: 64000, maxOutputTokens: 12000 };
  const image = changeDraftKind(draft, 'IMAGE');
  assert.equal(image.modelId, 'multi-kind');
  assert.equal(image.displayName, '自定义名称');
  assert.equal(image.kind, 'IMAGE');
  assert.equal(image.protocol, 'openai-image');
  assert.equal(image.contextWindow, null);
  assert.equal(image.maxOutputTokens, null);
  assert.equal(image.reasoningEfforts, null);
  assert.equal(image.acceptsImages, false);
  assert.equal(image.inputTypes, null);
  assert.throws(() => modelDraftImportRow(image, 'provider'), /可接收的内容/);
  const transcription = changeDraftKind(image, 'TRANSCRIPTION');
  assert.equal(transcription.maxDurationSeconds, null);
  assert.throws(() => modelDraftImportRow(transcription, 'provider'), /音频时长上限/);
  assert.equal(draft.kind, 'TEXT');
});

test('自定义容量输入转换为整数Token数，支持K单位并拒绝小数、无效内容与非有限数', () => {
  assert.equal(parseModelCapacity(' 96000 '), 96000);
  assert.equal(parseModelCapacity('96K'), 96 * 1024);
  assert.equal(parseModelCapacity('96 k'), 96 * 1024);
  assert.equal(parseModelCapacity(64000), 64000);
  assert.equal(parseModelCapacity(null), null);
  for (const value of ['', 'abc', '64.5', '64.5K', '-1', '1e5', '96000 tokens', Number.NaN, Number.POSITIVE_INFINITY, 64000.5]) assert.equal(parseModelCapacity(value), null);
});
