import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { createPinia } from "pinia";
import { componentServer } from "./helpers/component-host.mjs";

const server = await componentServer(resolve(import.meta.dirname, ".."));
after(() => server.close());
const { useUploads } = await server.ssrLoadModule("/src/stores/uploads.ts");
const { useSession } = await server.ssrLoadModule("/src/stores/session.ts");
const { setToken } = await server.ssrLoadModule("/src/api/http.ts");
const { accountApi } = await server.ssrLoadModule("/src/api/modules.ts");
const file = name => new File(["image"], name ?? "test.png", { type: "image/png" });
const detail = id => ({ asset: { id }, textContent: null, references: [] });

function setup(context) {
  const descriptors = ["localStorage", "XMLHttpRequest"].map(key => [key, Object.getOwnPropertyDescriptor(globalThis, key)]);
  const storage = new Map(), requests = [];
  Object.defineProperty(globalThis, "localStorage", { configurable: true, value: {
    getItem: key => storage.get(key) ?? null, setItem: (key, value) => storage.set(key, value), removeItem: key => storage.delete(key),
  } });
  class Request {
    constructor() { this.upload = {}; requests.push(this); }
    open() {}
    setRequestHeader() {}
    send() { if (Request.fail) throw Error("cannot send"); }
    abort() { this.aborted = true; this.onabort?.(); }
    respond(data = detail(1), status = 200) {
      this.status = status;
      this.responseText = JSON.stringify({ code: "OK", data });
      this.onload?.();
    }
  }
  Object.defineProperty(globalThis, "XMLHttpRequest", { configurable: true, value: Request });
  setToken("fixture-session");
  const pinia = createPinia(), uploads = useUploads(pinia);
  context.after(() => {
    uploads.reset();
    setToken(null);
    for (const [key, descriptor] of descriptors) {
      if (descriptor) Object.defineProperty(globalThis, key, descriptor);
      else delete globalThis[key];
    }
  });
  return { uploads, requests, Request, pinia };
}

test("大量上传限制并发，所有未完成文件持续可见且可取消", async context => {
  const { uploads, requests } = setup(context);
  const results = Array.from({ length: 40 }, (_, index) => uploads.enqueue(file(`${index}.png`)));
  assert.equal(requests.length, 3);
  assert.equal(uploads.items.length, 40);
  assert.equal(uploads.items.filter(item => item.status === "queued").length, 37);
  const queued = uploads.items.find(item => item.status === "queued");
  uploads.cancel(queued.id);
  assert.equal(requests.length, 3);
  requests[0].respond(detail(100));
  assert.equal(requests.length, 4);
  uploads.reset();
  assert.equal((await Promise.all(results)).filter(Boolean).length, 1);
});

test("重复重试共用原请求，结束后释放文件并保留名称大小", async context => {
  const { uploads, requests } = setup(context);
  const pending = uploads.enqueue(file("large.png")), item = uploads.items[0];
  const duplicate = uploads.retry(item.id);
  assert.equal(requests.length, 1);
  requests[0].onerror();
  assert.equal(await pending, null);
  assert.equal(await duplicate, null);
  const retry = uploads.retry(item.id);
  const duplicateRetry = uploads.retry(item.id);
  assert.equal(requests.length, 2);
  requests[1].respond(detail(2));
  assert.equal((await retry).asset.id, 2);
  assert.equal((await duplicateRetry).asset.id, 2);
  assert.equal(uploads.items[0].file, null);
  assert.equal(uploads.items[0].name, "large.png");
  assert.equal(uploads.items[0].size, 5);
  assert.equal(await uploads.retry(item.id), null);
  assert.equal(requests[1].onload, null);
  assert.equal(requests[1].upload.onprogress, null);
});

test("HTTP失败、缺失产物和超时都不能伪装上传成功", async context => {
  const { uploads, requests } = setup(context);
  let pending = uploads.enqueue(file());
  requests.at(-1).respond(detail(1), 503);
  assert.equal(await pending, null);
  assert.match(uploads.items[0].error, /503/);
  for (const data of [null, {}, { asset: {} }, detail(-1), detail("12")]) {
    pending = uploads.enqueue(file());
    requests.at(-1).respond(data);
    assert.equal(await pending, null);
    assert.equal(uploads.items[0].status, "failed");
  }
  pending = uploads.enqueue(file());
  assert.equal(requests.at(-1).timeout, 30 * 60_000);
  requests.at(-1).ontimeout();
  assert.equal(await pending, null);
  assert.match(uploads.items[0].error, /核实/);
});

test("启动同步异常会完成原promise，随后上传仍可运行", async context => {
  const { uploads, requests, Request } = setup(context);
  Request.fail = true;
  assert.equal(await uploads.enqueue(file()), null);
  assert.equal(uploads.items[0].status, "failed");
  assert.equal(requests[0].onload, null);
  Request.fail = false;
  const pending = uploads.enqueue(file());
  requests.at(-1).respond();
  assert.ok(await pending);
});

test("切换账号和退出会中止上传、清空文件，旧响应不能进入新账号", async context => {
  const { uploads, requests, pinia } = setup(context), session = useSession(pinia);
  context.mock.method(accountApi, "profile", async () => ({ id: 2 }));
  context.mock.method(accountApi, "settings", async () => ({}));
  const pending = Array.from({ length: 5 }, () => uploads.enqueue(file()));
  const late = requests[0].onload;
  await session.signIn("new-session");
  assert.deepEqual(await Promise.all(pending), [null, null, null, null, null]);
  assert.equal(requests.length, 3);
  assert.ok(requests.every(request => request.aborted));
  requests[0].status = 200;
  requests[0].responseText = JSON.stringify({ code: "OK", data: detail(9) });
  late();
  assert.deepEqual(uploads.items, []);
  const after = uploads.enqueue(file());
  session.clear();
  assert.equal(await after, null);
  assert.deepEqual(uploads.items, []);
});

test("已完成历史有界，保留的成功记录不持有本机文件", async context => {
  const { uploads, requests } = setup(context);
  for (let index = 0; index < 50; index++) {
    const pending = uploads.enqueue(file());
    requests.at(-1).respond(detail(index + 1));
    await pending;
  }
  assert.equal(uploads.items.length, 30);
  assert.ok(uploads.items.every(item => item.file === null && item.status === "done"));
});
