import assert from 'node:assert/strict';
import { after, test } from 'node:test';
import { resolve } from 'node:path';
import { createServer } from 'vite';

const server = await createServer({ root: resolve(import.meta.dirname, '..'), configFile: false, appType: 'custom', logLevel: 'silent', server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true } });
after(() => server.close());
const { parseDiscovery, selectedModels } = await server.ssrLoadModule('/src/modules/models/catalog/catalog.ts');
const { blankModel } = await server.ssrLoadModule('/src/modules/models/types.ts');
const models = [{ modelId: 'text-a', displayName: '文字 A' }, { modelId: 'text-b', displayName: '文字 B' }, { modelId: 'image-c', displayName: '图片 C' }];

test('模型发现边界拒绝不完整响应和重复ID，丢弃多余凭据字段', () => {
  assert.deepEqual(parseDiscovery({ models, truncated: false, apiKey: 'never-return' }), { models, truncated: false });
  for (const value of [{ models }, { models: [{ modelId: '', displayName: '空' }], truncated: false }, { models: [models[0], models[0]], truncated: false }]) assert.throws(() => parseDiscovery(value));
});
test('批量导入只提交明确勾选的多个模型，并使用管理员填写的能力', () => {
  const configuration = { ...blankModel('TEXT'), contextWindow: 32000, maxOutputTokens: 4096, acceptsImages: false };
  const chosen = selectedModels(models, new Set(['text-a', 'text-b']), configuration);
  assert.deepEqual(chosen.map(row => row.modelId), ['text-a', 'text-b']);
  for (const row of chosen) {
    assert.equal(row.enabled, true);
    assert.equal(row.contextWindow, 32000);
    assert.equal(row.maxOutputTokens, 4096);
    assert.equal(row.acceptsImages, false);
    assert.equal(row.isDefault, undefined);
  }
  assert.equal(configuration.enabled, false);
  assert.throws(() => selectedModels(models, new Set(['not-in-list']), configuration));
  const many = Array.from({ length: 201 }, (_, i) => ({ modelId: `m${i}`, displayName: `m${i}` }));
  assert.throws(() => selectedModels(many, new Set(many.map(row => row.modelId)), configuration));
});
