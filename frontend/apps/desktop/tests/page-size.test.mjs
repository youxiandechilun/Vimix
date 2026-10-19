import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { createServer } from "vite";

const server = await createServer({
  root: resolve(import.meta.dirname, ".."), configFile: false, appType: "custom", logLevel: "silent",
  server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true },
});
after(() => server.close());
const { usePageSize, PAGE_SIZES } = await server.ssrLoadModule("/src/composables/usePageSize.ts");
const { billingApi, assetApi, workApi, referenceApi } = await server.ssrLoadModule("/src/api/modules.ts");

function mockStorage(context, storage) {
  const previous = Object.getOwnPropertyDescriptor(globalThis, "localStorage");
  Object.defineProperty(globalThis, "localStorage", { configurable: true, value: storage });
  context.after(() => {
    if (previous) Object.defineProperty(globalThis, "localStorage", previous);
    else delete globalThis.localStorage;
  });
}

test("每页条数允许 10、20、50、100，记住选择并隔离不同列表的偏好", (context) => {
  const saved = new Map([["test.videos", "50"], ["test.assets", "30"]]);
  mockStorage(context, { getItem: key => saved.get(key) ?? null, setItem: (key, value) => saved.set(key, value) });
  assert.deepEqual(PAGE_SIZES, [10, 20, 50, 100]);
  const videos = usePageSize("test.videos");
  const sameVideos = usePageSize("test.videos");
  const assets = usePageSize("test.assets");
  assert.equal(videos.value, 50);
  assert.equal(assets.value, 20);
  videos.value = 100;
  assert.equal(sameVideos.value, 100);
  assert.equal(saved.get("test.videos"), "100");
  assert.equal(assets.value, 20);
  videos.value = 500;
  assert.equal(videos.value, 100);
  videos.value = 10;
  assert.equal(saved.get("test.videos"), "10");
});

test("本机偏好存储不可用时仍能更改每页条数", (context) => {
  mockStorage(context, { getItem: () => { throw new Error("unavailable"); }, setItem: () => { throw new Error("unavailable"); } });
  const size = usePageSize("test.no-storage");
  assert.equal(size.value, 20);
  size.value = 50;
  assert.equal(size.value, 50);
});

test("作品、恢复区、素材、积分流水和视频分页真实传递所选条数与页码", async (context) => {
  const requests = [];
  context.mock.method(globalThis, "fetch", async (input) => {
    requests.push(new URL(String(input)));
    return Response.json({ code: "OK", message: "", traceId: "", data: { list: [], total: 0, page: 1, pageSize: 20 } });
  });
  await workApi.list({ type: "VIDEO", page: 2, pageSize: 10, keyword: "演示 作品" });
  await workApi.list({ recovery: true, type: "TEXT", group: "unassigned", page: 3, pageSize: 100 });
  await assetApi.list("IMAGE", "封面", 4, 50);
  await billingApi.ledger(2, ["SETTLE"], 10);
  await referenceApi.list({ creatorId: 73, page: 5, pageSize: 50 });
  assert.deepEqual(requests.map(url => [url.pathname, url.searchParams.get("page"), url.searchParams.get("pageSize")]), [
    ["/api/v1/works", "2", "10"], ["/api/v1/works", "3", "100"], ["/api/v1/assets", "4", "50"],
    ["/api/v1/credits/ledger", "2", "10"], ["/api/v1/references", "5", "50"],
  ]);
  assert.equal(requests[0].searchParams.get("keyword"), "演示 作品");
  assert.equal(requests[1].searchParams.get("recovery"), "true");
  assert.equal(requests[1].searchParams.get("group"), "unassigned");
  assert.equal(requests[2].searchParams.get("type"), "IMAGE");
  assert.equal(requests[3].searchParams.get("types"), "SETTLE");
});
