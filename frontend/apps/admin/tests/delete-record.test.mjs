import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { createServer } from "vite";
import { createSSRApp, h } from "vue";
import { renderToString } from "vue/server-renderer";
import { createMemoryHistory, createRouter, RouterView } from "vue-router";

const server = await createServer({ root: resolve(import.meta.dirname, ".."), server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true } });
after(() => server.close());
const { createDeleteAction, deleteReasonError } = await server.ssrLoadModule("/src/components/deletion/delete-action.ts");
const { ApiError } = await server.ssrLoadModule("/src/http/errors.ts");
const { listingApi } = await server.ssrLoadModule("/src/pages/listing/api.ts");
const { deleteModel } = await server.ssrLoadModule("/src/modules/models/api.ts");
const DeleteRecordDialog = (await server.ssrLoadModule("/src/components/deletion/DeleteRecordDialog.vue")).default;

async function renderDeletion(props) {
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: "/", component: { render: () => h(DeleteRecordDialog, props) } }] });
  const app = createSSRApp({ render: () => h(RouterView) });
  app.use(router);
  app.component("ElDialog", { render() { return h("section", { role: "dialog" }, [this.$slots.default?.(), this.$slots.footer?.()]); } });
  app.component("ElAlert", { props: ["title", "description"], render() { return h("p", { role: "alert" }, [this.title, this.description]); } });
  app.component("ElButton", { render() { return h("button", this.$slots.default?.()); } });
  app.component("ElForm", { render() { return h("form", this.$slots.default?.()); } });
  app.component("ElFormItem", { props: ["label"], render() { return h("label", [this.label, this.$slots.default?.()]); } });
  app.component("ElInput", { render() { return h("textarea"); } });
  await router.push("/");
  await router.isReady();
  return renderToString(app);
}

test("模型删除弹窗只显示目标与确认操作，其他实体仍保留原原因表单", async () => {
  let requests = 0;
  const props = { title: "删除模型", objectName: "Grok Imagine Video 1.5", remove: async () => { requests++; } };
  const simple = await renderDeletion({ ...props, variant: "simple" });
  assert.match(simple, /Grok Imagine Video 1\.5/);
  assert.match(simple, /确认删除/);
  assert.match(simple, /取消/);
  assert.doesNotMatch(simple, /textarea|删除原因|删除后无法恢复|仍有任务使用/);
  const audited = await renderDeletion({ ...props, title: "删除用户", impact: "删除后该用户无法再登录。" });
  assert.match(audited, /textarea/);
  assert.match(audited, /删除原因/);
  assert.match(audited, /删除后无法恢复/);
  assert.match(audited, /删除后该用户无法再登录/);
  assert.equal(requests, 0);
});

test("简洁模型删除无需填写原因，失败可重试且提交期间防重", async () => {
  let complete;
  let requests = 0;
  const action = createDeleteAction(() => {
    if (++requests === 1) throw new ApiError("CONFLICT", "模型仍有任务正在执行", "model-delete-test");
    return new Promise((resolveDelete) => { complete = resolveDelete; });
  }, { requireReason: false });
  assert.equal(await action.submit(), false);
  assert.equal(action.validationError.value, null);
  assert.match(action.failure.value, /模型仍有任务正在执行/);
  const pending = action.submit();
  assert.equal(action.busy.value, true);
  assert.equal(await action.submit(), false);
  complete();
  assert.equal(await pending, true);
  assert.equal(await action.submit(), false);
  assert.equal(action.failure.value, null);
  assert.equal(requests, 2);
});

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

test("模型无需删除原因，其他删除保留原因；严格解析空结果并保留服务端冲突", async () => {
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
    assert.equal(await deleteModel(10), undefined);
    assert.deepEqual(requests.map(({ path, method, body }) => [path, method, body]), [
      ["/api/admin/users/7", "DELETE", { reason: "清理用户" }],
      ["/api/admin/plan-versions/8", "DELETE", { reason: "清理套餐" }],
      ["/api/admin/package-versions/9", "DELETE", { reason: "清理积分包" }],
      ["/api/admin/models/10", "DELETE", {}],
    ]);
    assert.ok(requests.every(({ contentType }) => contentType === "application/json; charset=utf-8"));
    globalThis.fetch = async () => Response.json({ code: "CONFLICT", message: "用户已有订单，无法删除", data: null, traceId: "conflict-test" }, { status: 409 });
    await assert.rejects(listingApi.deleteUser(7, "清理用户"), { code: "CONFLICT", message: "用户已有订单，无法删除", traceId: "conflict-test" });
    globalThis.fetch = async () => Response.json({ code: "OK", message: "成功", data: {}, traceId: "invalid-test" });
    await assert.rejects(deleteModel(10), { code: "BAD_RESPONSE" });
  } finally { globalThis.fetch = previousFetch; }
});
