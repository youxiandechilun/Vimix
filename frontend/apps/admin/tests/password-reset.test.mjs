import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { createServer } from "vite";

const server = await createServer({ root: resolve(import.meta.dirname, ".."), server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true } });
after(() => server.close());
const { createPasswordResetAction, validatePasswordReset } = await server.ssrLoadModule("/src/modules/users/password-reset-action.ts");
const { ApiError } = await server.ssrLoadModule("/src/http/errors.ts");
const { listingApi } = await server.ssrLoadModule("/src/pages/listing/api.ts");

test("重置密码接受 8—64 位且同时含 ASCII 字母和数字的密码，确认与原因分别校验", () => {
  for (const password of ["Abcdef12", "A1" + "x".repeat(62), " A1bcdef ", "中".repeat(23) + "Ab1"]) {
    assert.deepEqual(validatePasswordReset(password, password, "重"), { newPassword: null, confirmPassword: null, reason: null });
  }
  for (const password of ["Abcde12", "A1" + "x".repeat(63), "abcdefgh", "12345678", "中文中文中文12", "Abcdef１２", "中".repeat(24) + "Ab1"]) {
    assert.ok(validatePasswordReset(password, password, "处理申请").newPassword);
  }
  assert.ok(validatePasswordReset("Abcdef12", "", "处理申请").confirmPassword);
  assert.ok(validatePasswordReset("Abcdef12", "Abcdef13", "处理申请").confirmPassword);
  assert.ok(validatePasswordReset("Abcdef12", "Abcdef12", " \n ").reason);
  assert.equal(validatePasswordReset("Abcdef12", "Abcdef12", " " + "原".repeat(500) + " ").reason, null);
  assert.ok(validatePasswordReset("Abcdef12", "Abcdef12", "原".repeat(501)).reason);
});

test("校验失败不发送请求，提交冻结密码和去空白原因并防止重复提交，成功清空草稿", async () => {
  let resolveRequest;
  const requests = [];
  const action = createPasswordResetAction((password, reason) => {
    requests.push({ password, reason });
    return new Promise((resolveReset) => { resolveRequest = resolveReset; });
  });
  assert.equal(await action.submit(), false);
  assert.equal(requests.length, 0);
  action.newPassword.value = " Abcdef12 ";
  action.confirmPassword.value = " Abcdef12 ";
  action.reason.value = "  用户申请重置  ";
  const pending = action.submit();
  assert.equal(action.busy.value, true);
  action.newPassword.value = "Other123";
  action.reason.value = "稍后修改";
  assert.equal(await action.submit(), false);
  assert.deepEqual(requests, [{ password: " Abcdef12 ", reason: "用户申请重置" }]);
  resolveRequest();
  assert.equal(await pending, true);
  assert.equal(action.busy.value, false);
  assert.equal(action.completed.value, true);
  assert.equal(action.newPassword.value, "");
  assert.equal(action.confirmPassword.value, "");
  assert.equal(action.reason.value, "");
  assert.equal(await action.submit(), false);
  assert.equal(requests.length, 1);
});

test("重置失败保留输入与可理解反馈以便重试，销毁清空敏感字段并禁止再提交", async () => {
  let requests = 0;
  const action = createPasswordResetAction(async () => {
    if (++requests === 1) throw new ApiError("FORBIDDEN", "没有权限执行该操作", "password-test");
  });
  action.newPassword.value = "Abcdef12";
  action.confirmPassword.value = "Abcdef12";
  action.reason.value = "用户申请重置";
  assert.equal(await action.submit(), false);
  assert.equal(action.failure.value, "没有权限执行该操作（请求标识：password-test）");
  assert.equal(action.newPassword.value, "Abcdef12");
  assert.equal(action.confirmPassword.value, "Abcdef12");
  assert.equal(action.reason.value, "用户申请重置");
  assert.equal(action.busy.value, false);
  assert.equal(action.completed.value, false);
  assert.equal(await action.submit(), true);
  action.newPassword.value = "Another123";
  action.confirmPassword.value = "Another123";
  action.dispose();
  assert.equal(action.newPassword.value, "");
  assert.equal(action.confirmPassword.value, "");
  assert.equal(await action.submit(), false);
  assert.equal(requests, 2);
});

test("提交期间卸载后不恢复草稿或产生成功状态", async () => {
  let rejectRequest;
  const action = createPasswordResetAction(() => new Promise((_, rejectReset) => { rejectRequest = rejectReset; }));
  action.newPassword.value = "Abcdef12";
  action.confirmPassword.value = "Abcdef12";
  action.reason.value = "用户申请重置";
  const pending = action.submit();
  action.dispose();
  rejectRequest(new ApiError("SERVER_ERROR", "服务暂时不可用"));
  assert.equal(await pending, false);
  assert.equal(action.newPassword.value, "");
  assert.equal(action.confirmPassword.value, "");
  assert.equal(action.failure.value, null);
  assert.equal(action.completed.value, false);
});

test("密码重置使用 POST 正文传递密码和原因，并严格解析空响应", async () => {
  const previousFetch = globalThis.fetch;
  const requests = [];
  globalThis.fetch = async (url, settings) => {
    requests.push({ path: new URL(url).pathname, search: new URL(url).search, method: settings.method, body: JSON.parse(settings.body) });
    return Response.json({ code: "OK", message: "成功", data: null, traceId: "password-contract" });
  };
  try {
    assert.equal(await listingApi.resetUserPassword(7, "Abcdef12", "用户申请重置"), undefined);
    assert.deepEqual(requests, [{ path: "/api/admin/users/7/password", search: "", method: "POST", body: { newPassword: "Abcdef12", reason: "用户申请重置" } }]);
    globalThis.fetch = async () => Response.json({ code: "FORBIDDEN", message: "没有权限执行该操作", data: null, traceId: "password-forbidden" }, { status: 403 });
    await assert.rejects(listingApi.resetUserPassword(7, "Abcdef12", "用户申请重置"), { code: "FORBIDDEN" });
    globalThis.fetch = async () => Response.json({ code: "OK", message: "成功", data: {}, traceId: "invalid-password-contract" });
    await assert.rejects(listingApi.resetUserPassword(7, "Abcdef12", "用户申请重置"), { code: "BAD_RESPONSE" });
  } finally { globalThis.fetch = previousFetch; }
});
