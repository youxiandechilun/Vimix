import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { createServer } from "vite";

const server = await createServer({
  root: resolve(import.meta.dirname, ".."), configFile: false, appType: "custom", logLevel: "silent",
  server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true },
});
after(() => server.close());
const { createProductCode, productCurrencyName } = await server.ssrLoadModule("/src/pages/listing/product-form.ts");

test("自动商品编号满足数据库唯一键的长度与合法字符限制", () => {
  const codes = new Set();
  for (const kind of ["plan", "package"]) {
    for (let index = 0; index < 500; index++) {
      const code = createProductCode(kind);
      assert.match(code, kind === "plan" ? /^plan_[a-z0-9]{25}$/ : /^pkg_[a-z0-9]{25}$/);
      assert.ok(code.length <= 32);
      assert.equal(codes.has(code), false);
      codes.add(code);
    }
  }
  assert.equal(codes.size, 1000);
});

test("币种展示中文名称，未知币种不展示英文标识", () => {
  assert.equal(productCurrencyName("CNY"), "人民币");
  assert.equal(productCurrencyName("USD"), "美元");
  assert.equal(productCurrencyName("UNKNOWN"), "当前结算币种");
});
