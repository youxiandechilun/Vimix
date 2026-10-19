import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { createServer } from "vite";

const server = await createServer({ root: resolve(import.meta.dirname, ".."), server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true } });
after(() => server.close());
const { createDeleteAction, deleteReasonError } = await server.ssrLoadModule("/src/components/deletion/delete-action.ts");
const { ApiError } = await server.ssrLoadModule("/src/http/errors.ts");
const { listingApi } = await server.ssrLoadModule("/src/pages/listing/api.ts");
const { deleteModel } = await server.ssrLoadModule("/src/modules/models/api.ts");

test("删除校验拒绝空白、过短和超长原因，不发送请求", async () => {
  let requests = 0;
  const action = createDeleteAction(async () => { requests++; });
  for (const reason of ["", "  ", "删", "原".repeat(501)]) {
    action.reason.value = reason;
    assert.equal(await action.submit(), false);
    assert.ok(action.validationError.value);
  }
  assert.equal(requests, 0);
  assert.equal(deleteReasonError("  清理测试记录  "), null);
  assert.equal(deleteReasonError("原".repeat(500)), null);
});

test("删除提交期间防止重复请求，成功淡出期间也不能再次删除", async () => {
  let complete;
  const sentReasons = [];
  const action = createDeleteAction((reason) => {
    sentReasons.push(reason);
    return new Promise((resolveDelete) => { complete = resolveDelete; });
  });
  action.reason.value = "  清理测试数据  ";
  const pending = action.submit();
  assert.equal(action.busy.value, true);
  assert.equal(await action.submit(), false);
  complete();
  assert.equal(await pending, true);
  assert.equal(action.completed.value, true);
  assert.equal(action.busy.value, false);
  assert.equal(await action.submit(), false);
  assert.deepEqual(sentReasons, ["清理测试数据"]);
});

test("关联冲突保留中文说明、请求标识和删除原因，失败后可重试", async () => {
  let requests = 0;
  const action = createDeleteAction(async () => {
    if (++requests === 1) throw new ApiError("CONFLICT", "该套餐版本已有订单使用，无法删除", "delete-test");
  });
  action.reason.value = "清理旧套餐";
  assert.equal(await action.submit(), false);
  assert.equal(action.failure.value, "该套餐版本已有订单使用，无法删除（请求标识：delete-test）");
  assert.equal(action.reason.value, "清理旧套餐");
  assert.equal(action.completed.value, false);
  assert.equal(action.busy.value, false);
  assert.equal(await action.submit(), true);
  assert.equal(action.failure.value, null);
  assert.equal(requests, 2);
});

test("4 类删除使用 DELETE 和原因正文，严格解析空结果并保留服务端冲突", async () => {
  const previousFetch = globalThis.fetch;
  const requests = [];
  globalThis.fetch = async (url, settings) => {
    requests.push({ path: new URL(url).pathname, method: settings.method, body: JSON.parse(settings.body), contentType: settings.headers["Content-Type"] });
    return Response.json({ code: "OK", message: "成功", data: null, traceId: "delete-contract" });
  };
  try {
    assert.equal(await listingApi.deleteUser(7, "清理用户"), undefined);
    assert.equal(await listingApi.deletePlanVersion(8, "清理套餐"), undefined);
    assert.equal(await listingApi.deletePackageVersion(9, "清理积分包"), undefined);
    assert.equal(await deleteModel(10, "清理模型"), undefined);
    assert.deepEqual(requests.map(({ path, method, body }) => [path, method, body]), [
      ["/api/admin/users/7", "DELETE", { reason: "清理用户" }],
      ["/api/admin/plan-versions/8", "DELETE", { reason: "清理套餐" }],
      ["/api/admin/package-versions/9", "DELETE", { reason: "清理积分包" }],
      ["/api/admin/models/10", "DELETE", { reason: "清理模型" }],
    ]);
    assert.ok(requests.every(({ contentType }) => contentType === "application/json; charset=utf-8"));
    globalThis.fetch = async () => Response.json({ code: "CONFLICT", message: "用户已有订单，无法删除", data: null, traceId: "conflict-test" }, { status: 409 });
    await assert.rejects(listingApi.deleteUser(7, "清理用户"), { code: "CONFLICT", message: "用户已有订单，无法删除", traceId: "conflict-test" });
    globalThis.fetch = async () => Response.json({ code: "OK", message: "成功", data: {}, traceId: "invalid-test" });
    await assert.rejects(deleteModel(10, "清理模型"), { code: "BAD_RESPONSE" });
  } finally { globalThis.fetch = previousFetch; }
});
