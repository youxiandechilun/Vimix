import type { EChartsOption } from "echarts";
import { money } from "../../api";
import { modelKindLabel, taskStatusLabel, taskTypeLabel } from "./chart-labels";
import { modelKindOption, ordersOption, taskStatusOption, taskTrendOption, taskTypeOption, usersOption } from "./chart-options";
import type { DashboardData } from "./types";

interface Metric { label: string; value: string; detail: string }
interface ChartView {
  title: string; option: EChartsOption; empty: boolean; emptyText: string; description: string;
  accessibleRows: { label: string; value: string }[];
}
const count = (value: number): string => value.toLocaleString("zh-CN");

export function dashboardMetrics(data: DashboardData): Metric[] {
  const metrics: Metric[] = [];
  if (data.users) {
    metrics.push({ label: "用户总数", value: count(data.users.total), detail: `当前正常账号 ${count(data.users.active)} 人` });
    metrics.push({ label: "新增用户", value: count(data.users.newUsers), detail: `近 ${data.meta.days} 天注册人数` });
  }
  if (data.commerce) {
    metrics.push({ label: "订单总数", value: count(data.commerce.orders), detail: `近 ${data.meta.days} 天创建的订单` });
    metrics.push({ label: "已到账金额", value: money(data.commerce.creditedAmountMinor, "CNY"), detail: `近 ${data.meta.days} 天到账 ${count(data.commerce.creditedOrders)} 笔 · 人民币` });
  }
  if (data.tasks) {
    metrics.push({ label: "任务总数", value: count(data.tasks.total), detail: `近 ${data.meta.days} 天 · 排队及执行中 ${count(data.tasks.running)} 个` });
    metrics.push({ label: "任务成功率", value: data.tasks.successRate === null ? "—" : `${data.tasks.successRate.toFixed(1)}%`, detail: data.tasks.successRate === null ? "所选周期暂无确定终态任务" : `已完成 ${count(data.tasks.succeeded)} 个 · 按确定终态计算` });
  }
  if (data.models && !metrics.length) metrics.push({ label: "模型配置", value: count(data.models.total), detail: `当前启用 ${count(data.models.enabled)} 个` });
  return metrics;
}

export function dashboardCharts(data: DashboardData): ChartView[] {
  const charts: ChartView[] = [];
  const windowText = `近 ${data.meta.days} 天`;
  if (data.users) charts.push({
    title: "新增用户趋势", option: usersOption(data.users), empty: !data.users.trend.some((row) => row.count > 0),
    emptyText: "所选周期暂无新增用户", description: `${windowText} · 按注册日期统计，单位：人`,
    accessibleRows: data.users.trend.map((row) => ({ label: row.date, value: `${count(row.count)} 人` })),
  });
  if (data.commerce) charts.push({
    title: "订单与到账金额", option: ordersOption(data.commerce),
    empty: !data.commerce.orderTrend.some((row) => row.orders > 0 || row.creditedAmountMinor > 0),
    emptyText: "所选周期暂无订单或到账记录", description: `${windowText} · 订单按创建日，人民币到账按到账日`,
    accessibleRows: data.commerce.orderTrend.map((row) => ({ label: row.date, value: `${count(row.orders)} 笔；到账 ${money(row.creditedAmountMinor, "CNY")}` })),
  });
  if (data.tasks) {
    const empty = data.tasks.total === 0;
    charts.push({
      title: "任务执行趋势", option: taskTrendOption(data.tasks), empty, emptyText: "所选周期暂无任务",
      description: `${windowText} · 按任务创建日期统计当前结果，单位：个`,
      accessibleRows: data.tasks.trend.map((row) => ({ label: row.date, value: `总量 ${count(row.total)}；已完成 ${count(row.succeeded)}；失败 ${count(row.failed)}` })),
    }, {
      title: "任务状态分布", option: taskStatusOption(data.tasks), empty, emptyText: "所选周期暂无任务",
      description: `${windowText}创建的任务 · 当前状态`,
      accessibleRows: data.tasks.statuses.map((row) => ({ label: taskStatusLabel(row.code), value: `${count(row.count)} 个` })),
    }, {
      title: "任务类型分布", option: taskTypeOption(data.tasks), empty, emptyText: "所选周期暂无任务",
      description: `${windowText} · 按任务类型统计，单位：个`,
      accessibleRows: data.tasks.types.map((row) => ({ label: taskTypeLabel(row.code), value: `${count(row.count)} 个` })),
    });
  }
  if (data.models) charts.push({
    title: "模型类型分布", option: modelKindOption(data.models), empty: data.models.total === 0,
    emptyText: "当前暂无模型配置", description: `当前 ${count(data.models.total)} 个 · 启用 ${count(data.models.enabled)} 个 · 启用状态不代表供应商可用性`,
    accessibleRows: data.models.byKind.map((row) => ({ label: modelKindLabel(row.code), value: `${count(row.count)} 个` })),
  });
  return charts;
}
