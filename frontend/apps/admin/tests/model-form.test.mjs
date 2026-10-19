import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { createServer } from "vite";

const server = await createServer({ root: resolve(import.meta.dirname, ".."), configFile: false, appType: "custom", logLevel: "silent", server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true } });
after(() => server.close());
const { applyConnection, newModelCode, splitOptions } = await server.ssrLoadModule("/src/modules/models/model-form.ts");
const { blankModel } = await server.ssrLoadModule("/src/modules/models/types.ts");

test("选择现有连接只复制路由和能力，保留新增对象身份及停用状态", () => {
  const source = { ...blankModel("TEXT"), id: 21, code: "existing-model", displayName: "已有模型", enabled: true, isDefault: true,
    provider: "provider", protocol: "openai-responses", modelId: "upstream", baseUrl: "https://example.invalid", apiKeyEnv: "SERVER_CREDENTIAL", isDev: true,
    usageMappingVersion: "mapping-2", reasoningEfforts: "high,custom", acceptsImages: true };
  const original = structuredClone(source);
  const target = { ...blankModel("TEXT"), code: newModelCode(), displayName: "新模型" };
  const code = target.code;
  applyConnection(target, source);
  assert.equal(target.id, 0);
  assert.equal(target.code, code);
  assert.equal(target.displayName, "新模型");
  assert.equal(target.enabled, false);
  assert.equal(target.isDefault, false);
  for (const field of ["provider", "protocol", "modelId", "baseUrl", "apiKeyEnv", "isDev", "usageMappingVersion", "reasoningEfforts", "acceptsImages"]) assert.deepEqual(target[field], source[field]);
  assert.deepEqual(source, original);
  assert.match(code, /^[a-z0-9][a-z0-9._-]{1,63}$/);
});

test("已配置的扩展能力原样保留，不把未知选项静默丢弃", () => {
  assert.deepEqual(splitOptions("text, image, custom"), ["text", "image", "custom"]);
  assert.deepEqual(splitOptions(null), []);
});
