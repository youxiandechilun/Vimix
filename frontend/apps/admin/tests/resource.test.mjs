import assert from "node:assert/strict";
import test from "node:test";
import { createServer } from "vite";
import { effectScope } from "vue";

const server = await createServer({ server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true } });
const { useResource } = await server.ssrLoadModule("/src/composables/use-resource.ts");
test.after(async () => { await server.close(); });

function deferred() {
  let resolve;
  let reject;
  const promise = new Promise((yes, no) => { resolve = yes; reject = no; });
  return { promise, resolve, reject };
}

test("刷新取消旧请求，忽略迟到的响应", async () => {
  const calls = [];
  const scope = effectScope();
  const resource = scope.run(() => useResource((signal) => {
    const result = deferred();
    calls.push({ ...result, signal });
    return result.promise;
  }));
  const first = resource.reload();
  const second = resource.reload();
  assert.equal(calls[0].signal.aborted, true);
  calls[1].resolve("最新结果");
  await second;
  calls[0].resolve("过期结果");
  await first;
  assert.equal(resource.data.value, "最新结果");
  assert.equal(resource.loading.value, false);
  scope.stop();
});

test("刷新失败保留已加载内容，并支持重试", async () => {
  let fail = false;
  const scope = effectScope();
  const resource = scope.run(() => useResource(async () => {
    if (fail) throw new Error("后端暂时不可用");
    return ["原有记录"];
  }));
  await resource.reload();
  fail = true;
  await resource.reload();
  assert.deepEqual(resource.data.value, ["原有记录"]);
  assert.equal(resource.error.value, "后端暂时不可用");
  fail = false;
  await resource.reload();
  assert.equal(resource.error.value, null);
  scope.stop();
});

test("离开页面中止请求，不提交卸载后的状态", async () => {
  const pending = deferred();
  let signal;
  const scope = effectScope();
  const resource = scope.run(() => useResource((input) => { signal = input; return pending.promise; }));
  const load = resource.reload();
  scope.stop();
  assert.equal(signal.aborted, true);
  pending.reject(new Error("已离开页面"));
  await load;
  assert.equal(resource.data.value, null);
  assert.equal(resource.error.value, null);
  await resource.reload();
  assert.equal(resource.data.value, null);
});

test("卸载后触发刷新不会发起新请求", async () => {
  let requests = 0;
  const scope = effectScope();
  const resource = scope.run(() => useResource(async () => { requests++; return "记录"; }));
  scope.stop();
  await resource.reload();
  assert.equal(requests, 0);
});
