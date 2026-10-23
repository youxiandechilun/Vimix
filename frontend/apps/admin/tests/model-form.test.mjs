import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { createServer } from "vite";

const server = await createServer({ root: resolve(import.meta.dirname, ".."), configFile: false, appType: "custom", logLevel: "silent", server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true } });
after(() => server.close());
const { applyConnection, configuredReasoning, newModelCode, splitOptions } = await server.ssrLoadModule("/src/modules/models/model-form.ts");
const { blankModel } = await server.ssrLoadModule("/src/modules/models/types.ts");

test("多个模型共用连接时，只更换连接引用，保留各自模型 ID、协议及能力", () => {
  const source = { id: 21, displayName: "共享服务", baseUrl: "https://example.invalid/v1", hasApiKey: true, modelCount: 2, updatedAt: null };
  const original = structuredClone(source);
  const target = { ...blankModel("TEXT"), code: newModelCode(), displayName: "新模型", modelId: 'vision-model',
    protocol: 'openai-responses', acceptsImages: true, contextWindow: 64000, maxOutputTokens: 4096, reasoningEfforts: 'high' };
  const code = target.code;
  applyConnection(target, source);
  assert.equal(target.id, 0);
  assert.equal(target.code, code);
  assert.equal(target.displayName, "新模型");
  assert.equal(target.enabled, false);
  assert.equal(target.isDefault, false);
  assert.equal(target.connectionId, 21);
  assert.equal(target.provider, source.displayName);
  assert.equal(target.baseUrl, source.baseUrl);
  assert.equal(target.apiKeyEnv, null);
  assert.equal(target.modelId, 'vision-model');
  assert.equal(target.protocol, 'openai-responses');
  assert.equal(target.acceptsImages, true);
  assert.equal(target.contextWindow, 64000);
  assert.equal(target.maxOutputTokens, 4096);
  assert.equal(target.reasoningEfforts, 'high');
  const second = { ...blankModel('TEXT'), modelId: 'text-model', contextWindow: 32000, maxOutputTokens: 2048 };
  applyConnection(second, source);
  assert.equal(second.connectionId, target.connectionId);
  assert.equal(second.modelId, 'text-model');
  assert.equal(second.acceptsImages, false);
  assert.equal(second.contextWindow, 32000);
  assert.deepEqual(source, original);
  assert.match(code, /^[a-z0-9][a-z0-9._-]{1,63}$/);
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
