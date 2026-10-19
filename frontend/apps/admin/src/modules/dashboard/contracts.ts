import { array, flag, integer, invalid, nullable, numeric, oneOf, shape, text } from "../../http/parse";
import type { Parser } from "../../http/parse";
import type { CodeCount, CommerceStats, DashboardData, DashboardDays, ModelStats, TaskStats, UserStats } from "./types";

const count: Parser<number> = (value) => {
  const result = integer(value);
  return result >= 0 ? result : invalid();
};
const days: Parser<DashboardDays> = (value) => value === 7 || value === 14 || value === 30 ? value : invalid();
const date: Parser<string> = (value) => {
  const result = text(value);
  const parsed = new Date(`${result}T00:00:00Z`);
  return /^\d{4}-\d{2}-\d{2}$/.test(result) && Number.isFinite(parsed.getTime())
    && parsed.toISOString().slice(0, 10) === result ? result : invalid();
};
const instant: Parser<string> = (value) => {
  const result = text(value);
  return /^\d{4}-\d{2}-\d{2}T.+Z$/.test(result) && Number.isFinite(Date.parse(result)) ? result : invalid();
};
const rate: Parser<number> = (value) => {
  const result = numeric(value);
  return result >= 0 && result <= 100 ? result : invalid();
};
const codeCounts = array(shape<CodeCount>({ code: text, count }));
const users = shape<UserStats>({ total: count, active: count, newUsers: count, trend: array(shape({ date, count })) });
const commerce = shape<CommerceStats>({
  orders: count, creditedOrders: count, creditedAmountMinor: count, currency: oneOf("CNY"),
  orderTrend: array(shape({ date, orders: count, creditedAmountMinor: count })), statuses: codeCounts,
});
const tasks = shape<TaskStats>({
  total: count, succeeded: count, failed: count, running: count, successRate: nullable(rate),
  trend: array(shape({ date, total: count, succeeded: count, failed: count })), types: codeCounts, statuses: codeCounts,
});
const models = shape<ModelStats>({ total: count, enabled: count, byKind: codeCounts });
const dashboard = shape<DashboardData>({
  meta: shape({ days, startDate: date, endDate: date, timeZone: oneOf("Asia/Shanghai"), includeDev: flag, generatedAt: instant }),
  users: nullable(users), commerce: nullable(commerce), tasks: nullable(tasks), models: nullable(models),
});

export const parseDashboard: Parser<DashboardData> = (value) => {
  const result = dashboard(value);
  const start = Date.parse(result.meta.startDate), end = Date.parse(result.meta.endDate);
  if ((end - start) / 86_400_000 + 1 !== result.meta.days) return invalid();
  // 每个趋势必须完整覆盖相同日期窗口，防止缺失日期被误读为零。
  for (const trend of [result.users?.trend, result.commerce?.orderTrend, result.tasks?.trend]) {
    if (!trend) continue;
    if (trend.length !== result.meta.days) return invalid();
    for (const [index, point] of trend.entries()) {
      if (Date.parse(point.date) !== start + index * 86_400_000) return invalid();
    }
  }
  return result;
};
