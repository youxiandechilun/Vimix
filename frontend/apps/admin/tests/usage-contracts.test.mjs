import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { createServer } from "vite";

const server = await createServer({ root: resolve(import.meta.dirname, ".."), server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true } });
after(async () => { await server.close(); });
const { parseUsagePage, parseUsageDetail } = await server.ssrLoadModule("/src/modules/usage/contracts.ts");
const { usagePoints, usageQuantity } = await server.ssrLoadModule("/src/modules/usage/labels.ts");
const summary = {
  id: 1, user: { id: 2, nickname: "测试用户", accountName: null }, contentType: "TEXT", purpose: "ANALYSIS",
  modelName: "文字模型", modelCode: "text-test", status: "SETTLED", usageCalls: 1, textTokens: null,
  mediaDelivered: 0, mediaTotal: 0, consumedMicro: "9007199254740993", isDev: true, createdAt: "2026-10-19T00:00:00Z",
};
const page = { list: [summary], total: 1, page: 1, pageSize: 20 };

test("使用记录保留未确认用量、零用量与完整积分整数串", () => {
  assert.equal(parseUsagePage(page).list[0].textTokens, null);
  assert.equal(parseUsagePage(page).list[0].consumedMicro, "9007199254740993");
  assert.equal(usagePoints("9007199254740993"), "9,007,199,254.740993");
  assert.equal(usagePoints("0"), "0");
  assert.equal(usageQuantity(summary), "用量待确认");
  assert.equal(usageQuantity({ ...summary, usageCalls: 0 }), "尚无用量");
  assert.equal(usageQuantity({ ...summary, textTokens: 0 }), "0 个计量单位");
  assert.equal(usageQuantity({ ...summary, contentType: "IMAGE", mediaDelivered: 2, mediaTotal: 3 }), "2 / 3 张");
  const transcription = { ...summary, contentType: "TRANSCRIPTION", purpose: "TRANSCRIPTION", mediaDelivered: 1, mediaTotal: 1 };
  assert.equal(parseUsagePage({ ...page, list: [transcription] }).list[0].contentType, "TRANSCRIPTION");
  assert.equal(usageQuantity(transcription), "1 / 1 次转写");
});
test("缺失字段、未知类型、损坏金额和负数量不能进入页面", () => {
  for (const row of [{ ...summary, contentType: "AUDIO" }, { ...summary, status: "UNKNOWN" }, { ...summary, textTokens: -1 },
    { ...summary, consumedMicro: 9007199254740992 }, { ...summary, consumedMicro: "1.5" }, { ...summary, createdAt: "2026-10-19" }, { id: 1 }]) {
    assert.throws(() => parseUsagePage({ ...page, list: [row] }), { code: "BAD_RESPONSE" });
  }
});
test("详情明确区分空请求与无效响应，精确积分小数字符串不转浮点", () => {
  const detail = { summary, billing: { reservedMicro: "1000000", settledTextMicro: "0", settledMediaMicro: "0", pendingCalls: 1, unknownMedia: 0 }, calls: [], mediaUnits: [], tasks: [] };
  assert.deepEqual(parseUsageDetail(detail).calls, []);
  assert.throws(() => parseUsageDetail({ ...detail, calls: null }), { code: "BAD_RESPONSE" });
  const call = { id: 1, businessRequestId: "r1", providerRequestId: null, modelCode: "text-test", inputTokens: 1, outputTokens: null, cacheReadTokens: 0, cacheWriteTokens: 0, exactPoints: "0.000000000000000001", integrity: "MISSING", createdAt: "2026-10-19T00:00:00Z" };
  assert.equal(parseUsageDetail({ ...detail, calls: [call] }).calls[0].exactPoints, call.exactPoints);
});
