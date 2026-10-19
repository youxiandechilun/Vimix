import assert from "node:assert/strict";
import { after, test } from "node:test";
import { resolve } from "node:path";
import { createServer } from "vite";

const server = await createServer({
  root: resolve(import.meta.dirname, ".."), configFile: false, appType: "custom", logLevel: "silent",
  server: { middlewareMode: true, hmr: false }, optimizeDeps: { noDiscovery: true },
});
after(() => server.close());
const { parseDashboard } = await server.ssrLoadModule("/src/modules/dashboard/contracts.ts");
const { ordersOption, taskStatusOption } = await server.ssrLoadModule("/src/modules/dashboard/chart-options.ts");

const dates = Array.from({ length: 7 }, (_, index) => `2026-10-${String(index + 13).padStart(2, "0")}`);
const payload = {
  meta: { days: 7, startDate: dates[0], endDate: dates[6], timeZone: "Asia/Shanghai", includeDev: true, generatedAt: "2026-10-19T08:00:00Z" },
  users: { total: 8, active: 6, newUsers: 0, trend: dates.map((date) => ({ date, count: 0 })) },
  commerce: { orders: 0, creditedOrders: 0, creditedAmountMinor: 0, currency: "CNY", orderTrend: dates.map((date) => ({ date, orders: 0, creditedAmountMinor: 0 })), statuses: [] },
  tasks: { total: 0, succeeded: 0, failed: 0, running: 0, successRate: null, trend: dates.map((date) => ({ date, total: 0, succeeded: 0, failed: 0 })), types: [], statuses: [] },
  models: { total: 2, enabled: 1, byKind: [{ code: "TEXT", count: 2 }] },
};

test("首页契约保留真实零值、无样本成功率与无权限分区", () => {
  assert.deepEqual(parseDashboard(payload), payload);
  assert.equal(parseDashboard({ ...payload, tasks: { ...payload.tasks, successRate: 0 } }).tasks.successRate, 0);
  const restricted = { ...payload, users: null, commerce: null, tasks: null, models: null };
  assert.deepEqual(parseDashboard(restricted), restricted);
});

test("统计拒绝缺失字段、非法枚举、负金额、不安全整数及无效日期窗口", () => {
  for (const invalid of [null, {}, { ...payload, users: undefined },
    { ...payload, meta: { ...payload.meta, days: 15 } },
    { ...payload, meta: { ...payload.meta, includeDev: "false" } },
    { ...payload, meta: { ...payload.meta, timeZone: "UTC" } },
    { ...payload, meta: { ...payload.meta, startDate: "2026-02-30" } },
    { ...payload, meta: { ...payload.meta, endDate: "2026-10-20" } },
    { ...payload, meta: { ...payload.meta, generatedAt: "invalid" } },
    { ...payload, commerce: { ...payload.commerce, creditedAmountMinor: -1 } },
    { ...payload, commerce: { ...payload.commerce, currency: "USD" } },
    { ...payload, users: { ...payload.users, total: Number.MAX_SAFE_INTEGER + 1 } },
    { ...payload, tasks: { ...payload.tasks, successRate: 100.1 } },
  ]) assert.throws(() => parseDashboard(invalid));
});

test("趋势要求自然日补零、完整连续，禁止把缺日期当成无数据", () => {
  for (const trend of [[], payload.users.trend.slice(1), [...payload.users.trend].reverse(), payload.users.trend.map((row) => ({ ...row, date: dates[0] }))]) {
    assert.throws(() => parseDashboard({ ...payload, users: { ...payload.users, trend } }));
  }
});

test("订单图表金额分转元，空分布不生成虚假扇区，未知状态合并", () => {
  const options = ordersOption({ ...payload.commerce, orderTrend: [{ date: dates[0], orders: 2, creditedAmountMinor: 12345 }] });
  assert.deepEqual(options.series[0].data, [2]);
  assert.deepEqual(options.series[1].data, [123.45]);
  assert.equal(options.series[1].yAxisIndex, 1);
  assert.equal(options.xAxis.boundaryGap, true);
  assert.deepEqual(taskStatusOption(payload.tasks).series[0].data, []);
  const unknown = taskStatusOption({ ...payload.tasks, statuses: [{ code: "UNKNOWN_NEW", count: 2 }, { code: "UNKNOWN_OTHER", count: 3 }] });
  assert.equal(unknown.series[0].data.length, 1);
  assert.equal(unknown.series[0].data[0].value, 5);
});
