import assert from "node:assert/strict";
import { test } from "node:test";
import { mountComponent } from "./helpers/component-host.mjs";

test("组件宿主安装插件失败也恢复全部全局对象，注册的清理可重复调用", async () => {
  const keys = ["document", "Document", "ShadowRoot", "HTMLElement", "requestAnimationFrame", "cancelAnimationFrame", "window"];
  const before = keys.map(key => [key, Object.getOwnPropertyDescriptor(globalThis, key)]);
  const cleanups = [];
  await assert.rejects(mountComponent({ after: callback => cleanups.push(callback) }, { render: () => null }, {}, {
    plugins: [{ install() { throw Error("fixture plugin failure"); } }],
  }), /fixture plugin failure/);
  for (const [key, descriptor] of before) assert.deepEqual(Object.getOwnPropertyDescriptor(globalThis, key), descriptor, key);
  assert.equal(cleanups.length, 1);
  await cleanups[0](); await cleanups[0]();
  for (const [key, descriptor] of before) assert.deepEqual(Object.getOwnPropertyDescriptor(globalThis, key), descriptor, key);
});
