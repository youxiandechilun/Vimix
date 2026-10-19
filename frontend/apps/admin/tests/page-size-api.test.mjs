import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { createServer } from "vite";

const server = await createServer({ root: resolve(import.meta.dirname, ".."), server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true } });
after(() => server.close());
const { listingApi } = await server.ssrLoadModule("/src/pages/listing/api.ts");
const { usageApi } = await server.ssrLoadModule("/src/modules/usage/api.ts");

test("六类服务端列表把所选条数传给实际分页查询，保留筛选参数", async () => {
  const previousFetch = globalThis.fetch;
  const urls = [];
  globalThis.fetch = async (url) => {
    const request = new URL(url);
    urls.push(request);
    return Response.json({ code: "OK", message: "成功", data: {
      list: [], total: 0, page: Number(request.searchParams.get("page")), pageSize: Number(request.searchParams.get("pageSize")),
    }, traceId: "page-size-test" });
  };
  try {
    const signal = new AbortController().signal;
    await listingApi.users(" 测试 ", 1, signal, 10);
    await listingApi.tasks("SUCCEEDED", "CHAT", 1, signal, 50);
    await listingApi.audits(1, signal, 100);
    await listingApi.orders("CREDITED", 7, 1, signal, { startDate: "2026-10-19", endDate: "2026-10-20" }, 50);
    await listingApi.costs(1, signal, 10);
    await usageApi.list({ type: "TEXT", keyword: "测试", status: "SETTLED", page: 1, pageSize: 100 }, signal);
    assert.deepEqual(urls.map((url) => [url.pathname, url.searchParams.get("pageSize")]), [
      ["/api/admin/users", "10"], ["/api/admin/tasks", "50"], ["/api/admin/audits", "100"],
      ["/api/admin/orders", "50"], ["/api/admin/costs", "10"], ["/api/admin/usage-records", "100"],
    ]);
    assert.equal(urls[0].searchParams.get("keyword"), "测试");
    assert.equal(urls[1].searchParams.get("status"), "SUCCEEDED");
    assert.equal(urls[3].searchParams.get("userId"), "7");
    assert.equal(urls[3].searchParams.get("startDate"), "2026-10-19");
    assert.equal(urls[5].searchParams.get("type"), "TEXT");
    assert.equal(urls[5].searchParams.get("status"), "SETTLED");
  } finally { globalThis.fetch = previousFetch; }
});
