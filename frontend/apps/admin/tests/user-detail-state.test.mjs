import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { createServer } from "vite";

const server = await createServer({
  root: resolve(import.meta.dirname, ".."), configFile: false, appType: "custom", logLevel: "silent",
  server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true },
});
after(() => server.close());
const { createUserDetailView } = await server.ssrLoadModule("/src/modules/users/user-detail-state.ts");

test("查看用户要求当前用户权限，并拒绝非法标识", () => {
  let permitted = false;
  const view = createUserDetailView(() => permitted);
  assert.equal(view.open(1), false);
  assert.equal(view.selectedId.value, null);
  permitted = true;
  for (const id of [0, -1, 1.2, NaN, Infinity, Number.MAX_SAFE_INTEGER + 1]) {
    assert.equal(view.open(id), false);
    assert.equal(view.selectedId.value, null);
  }
  assert.equal(view.open(1), true);
  assert.equal(view.selectedId.value, 1);
  permitted = false;
  assert.equal(view.open(2), false);
  assert.equal(view.selectedId.value, 1);
});

test("写入期间保持当前查看对象，禁止替换和关闭，完成后恢复操作", () => {
  const view = createUserDetailView(() => true);
  view.open(1);
  view.setBusy(true);
  assert.equal(view.open(2), false);
  view.close();
  assert.equal(view.selectedId.value, 1);
  assert.equal(view.busy.value, true);
  view.setBusy(false);
  assert.equal(view.open(2), true);
  assert.equal(view.selectedId.value, 2);
  view.close();
  assert.equal(view.selectedId.value, null);
  assert.equal(view.open(2), true);
});
