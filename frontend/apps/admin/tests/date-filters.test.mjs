import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { createServer } from "vite";

const server = await createServer({ root: resolve(import.meta.dirname, ".."), server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true } });
after(() => server.close());
const { dateRangeFilters } = await server.ssrLoadModule("/src/http/date-filters.ts");
const { usageApi } = await server.ssrLoadModule("/src/modules/usage/api.ts");
const { listingApi } = await server.ssrLoadModule("/src/pages/listing/api.ts");

test("筛选日期保留日历字符串，支持闰日和清空，不转浏览器时区", () => {
  assert.deepEqual(dateRangeFilters(["2024-02-29", "2024-03-01"]), { startDate: "2024-02-29", endDate: "2024-03-01" });
  assert.deepEqual(dateRangeFilters(["2026-10-19", "2026-10-19"]), { startDate: "2026-10-19", endDate: "2026-10-19" });
  assert.deepEqual(dateRangeFilters(null), {});
  assert.deepEqual(dateRangeFilters(undefined), {});
  for (const range of [["2026-02-29", "2026-03-01"], ["2026-10-20", "2026-10-19"], ["2026-10-19T00:00:00Z", "2026-10-20"], ["0000-01-01", "2026-10-19"], ["9999-12-30", "9999-12-31"]]) {
    assert.throws(() => dateRangeFilters(range), { code: "BAD_REQUEST" });
  }
});

test("订单和使用记录把日期条件传给分页接口，旧调用不携带日期", async () => {
  const previousFetch = globalThis.fetch;
  const urls = [];
  globalThis.fetch = async (url) => {
    urls.push(new URL(url));
    return Response.json({ code: "OK", message: "成功", data: { list: [], total: 0, page: 2, pageSize: 20 }, traceId: "date-test" });
  };
  try {
    const signal = new AbortController().signal;
    const dates = dateRangeFilters(["2026-10-19", "2026-10-20"]);
    await usageApi.list({ type: "", status: "", keyword: "", page: 2, pageSize: 20, ...dates }, signal);
    await listingApi.orders("CREDITED", undefined, 2, signal, dates);
    await listingApi.orders("", undefined, 1, signal);
    for (const url of urls.slice(0, 2)) {
      assert.equal(url.searchParams.get("startDate"), "2026-10-19");
      assert.equal(url.searchParams.get("endDate"), "2026-10-20");
      assert.equal(url.searchParams.get("page"), "2");
    }
    assert.equal(urls[0].pathname, "/api/admin/usage-records");
    assert.equal(urls[1].pathname, "/api/admin/orders");
    assert.equal(urls[2].searchParams.has("startDate"), false);
    assert.equal(urls[2].searchParams.has("endDate"), false);
  } finally { globalThis.fetch = previousFetch; }
});
