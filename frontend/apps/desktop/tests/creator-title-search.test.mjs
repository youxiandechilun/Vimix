import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { ref, watch, nextTick } from "vue";
import { createServer } from "vite";

const server = await createServer({
  root: resolve(import.meta.dirname, ".."), configFile: false, appType: "custom", logLevel: "silent",
  server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true },
});
after(() => server.close());
const { useTitleSearch } = await server.ssrLoadModule("/src/composables/use-title-search.ts");
const { referenceApi } = await server.ssrLoadModule("/src/api/modules.ts");

test("提交作品标题回到第一页，翻页和刷新沿用已提交标题，输入草稿不触发查询", async () => {
  const page = ref(5);
  const requests = [];
  let search;
  const reload = () => requests.push({ page: page.value, title: search.keyword.value });
  search = useTitleSearch(page, reload);
  const stop = watch(page, reload);
  try {
    search.draft.value = "  跨页作品标题  ";
    assert.deepEqual(requests, []);
    assert.equal(search.keyword.value, "");
    search.search();
    await nextTick();
    assert.deepEqual(requests, [{ page: 1, title: "跨页作品标题" }]);

    search.draft.value = "尚未提交的文字";
    page.value = 2;
    await nextTick();
    assert.deepEqual(requests.at(-1), { page: 2, title: "跨页作品标题" });
    search.reset();
    await nextTick();
    assert.deepEqual(requests.at(-1), { page: 1, title: "" });
    assert.equal(search.draft.value, "");
    assert.equal(requests.length, 3);
  } finally { stop(); }
});

test("已在第一页时提交和清空标题各发起一次查询", () => {
  const page = ref(1);
  let reloads = 0;
  const search = useTitleSearch(page, () => { reloads++; });
  search.draft.value = "  视频标题 ";
  search.search();
  assert.equal(search.keyword.value, "视频标题");
  assert.equal(reloads, 1);
  search.reset();
  assert.equal(search.keyword.value, "");
  assert.equal(reloads, 2);
});

test("作品标题作为独立服务端分页条件发送，参考视频原关键词查询保持不变", async (context) => {
  const requests = [];
  context.mock.method(globalThis, "fetch", async (input) => {
    requests.push(new URL(String(input)));
    return Response.json({ code: "OK", message: "", traceId: "", data: { list: [], total: 0, page: 1, pageSize: 20 } });
  });
  await referenceApi.list({ creatorId: 73, titleKeyword: "牛肉 & 面", page: 1, pageSize: 20 });
  assert.equal(requests[0].pathname, "/api/v1/references");
  assert.equal(requests[0].searchParams.get("creatorId"), "73");
  assert.equal(requests[0].searchParams.get("titleKeyword"), "牛肉 & 面");
  assert.equal(requests[0].searchParams.get("page"), "1");
  assert.equal(requests[0].searchParams.get("pageSize"), "20");
  assert.equal(requests[0].searchParams.has("keyword"), false);

  await referenceApi.list({ keyword: "参考博主", page: 3, pageSize: 40 });
  assert.equal(requests[1].searchParams.get("keyword"), "参考博主");
  assert.equal(requests[1].searchParams.has("titleKeyword"), false);
  assert.equal(requests[1].searchParams.get("page"), "3");
});
