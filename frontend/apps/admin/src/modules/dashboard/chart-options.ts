import type { EChartsOption } from "echarts";
import type { CommerceStats, ModelStats, TaskStats, UserStats } from "./types";
import { modelKindLabel, taskStatusLabel, taskTypeLabel } from "./chart-labels";

const palette = ["#1668dc", "#087e8b", "#7455b4", "#9b6900", "#c03434", "#52647d", "#a34380", "#496592"];
const numberFormat = new Intl.NumberFormat("zh-CN");
const amountFormat = new Intl.NumberFormat("zh-CN", { minimumFractionDigits: 2, maximumFractionDigits: 2 });
const statusColors: Readonly<Record<string, string>> = {
  排队中: "#9b6900", 进行中: "#1668dc", 部分完成: "#7455b4", 已完成: "#087e8b",
  失败: "#c03434", 结果待确认: "#52647d", 取消中: "#a34380", 已取消: "#70747b", 其他: "#52647d",
};

function baseOption(): EChartsOption {
  return {
    color: palette, backgroundColor: "transparent", animationDuration: 240, animationDurationUpdate: 180,
    textStyle: { fontFamily: '"Microsoft YaHei", "PingFang SC", sans-serif', color: "#4b4d52", fontSize: 12 },
    aria: { enabled: true, decal: { show: true } },
    legend: { bottom: 0, left: "center", itemWidth: 14, itemHeight: 9, textStyle: { color: "#4b4d52", fontSize: 12 } },
    tooltip: { trigger: "axis", renderMode: "richText", confine: true, backgroundColor: "#fff", borderColor: "#dcdfe6", textStyle: { color: "#303133" } },
    grid: { top: 44, left: 12, right: 18, bottom: 48, containLabel: true },
  };
}

function dateAxis(dates: string[]) {
  return {
    type: "category", data: dates, boundaryGap: false,
    axisLine: { lineStyle: { color: "#dcdfe6" } }, axisTick: { show: false },
    axisLabel: { color: "#606266", hideOverlap: true, formatter: (value: string) => value.slice(5) },
  } satisfies EChartsOption["xAxis"];
}

function countAxis(name: string) {
  return {
    type: "value", name, min: 0, minInterval: 1, nameTextStyle: { color: "#606266", align: "left" },
    axisLabel: { color: "#606266" }, splitLine: { lineStyle: { color: "#ebeef5", type: "dashed" } },
  } satisfies EChartsOption["yAxis"];
}

function countTooltip(value: unknown): string {
  return typeof value === "number" ? numberFormat.format(value) : "—";
}

/** 仅把整数分转换成展示用的元，不在前端累计金额。 */
function amountTooltip(value: unknown): string {
  return typeof value === "number" ? amountFormat.format(value) : "—";
}

function groupedValues(values: readonly { code: string; count: number }[], label: (code: string) => string): { name: string; value: number }[] {
  const groups = new Map<string, number>();
  for (const row of values) {
    const name = label(row.code);
    groups.set(name, (groups.get(name) ?? 0) + row.count);
  }
  return [...groups].map(([name, value]) => ({ name, value }));
}

function ringOption(seriesName: string, data: { name: string; value: number; itemStyle?: { color: string } }[]): EChartsOption {
  return {
    ...baseOption(),
    tooltip: { trigger: "item", renderMode: "richText", confine: true, formatter: "{b}\n{a}：{c}\n占比：{d}%" },
    legend: { type: "scroll", bottom: 0, left: "center", itemWidth: 12, itemHeight: 9, textStyle: { color: "#4b4d52" } },
    series: [{
      type: "pie", name: seriesName, radius: ["44%", "65%"], center: ["50%", "43%"],
      showEmptyCircle: false, stillShowZeroSum: false, minAngle: 0, avoidLabelOverlap: true,
      label: { show: true, formatter: "{b}\n{d}%", color: "#4b4d52", fontSize: 12, edgeDistance: 8 },
      labelLine: { length: 10, length2: 8, lineStyle: { color: "#909399" } },
      itemStyle: { borderColor: "#fff", borderWidth: 2 },
      emphasis: { scale: false, label: { fontWeight: 600 } },
      data: data.filter((row) => row.value > 0),
    }],
  };
}

export function usersOption(stats: UserStats): EChartsOption {
  return {
    ...baseOption(), xAxis: dateAxis(stats.trend.map((row) => row.date)), yAxis: countAxis("新增用户（人）"),
    series: [{
      name: "新增用户（人）", type: "line", data: stats.trend.map((row) => row.count),
      symbol: "circle", symbolSize: 6, showSymbol: stats.trend.length <= 14, lineStyle: { width: 2.5 },
      areaStyle: { color: "#1668dc", opacity: 0.08 }, tooltip: { valueFormatter: countTooltip },
    }],
  };
}

export function ordersOption(stats: CommerceStats): EChartsOption {
  const xAxis = { ...dateAxis(stats.orderTrend.map((row) => row.date)), boundaryGap: true };
  return {
    ...baseOption(), grid: { top: 44, left: 12, right: 12, bottom: 48, containLabel: true },
    xAxis, yAxis: [
      countAxis("订单数（笔）"),
      { type: "value", name: "到账金额（元）", min: 0, minInterval: 0.01, position: "right", nameTextStyle: { color: "#606266", align: "right" }, axisLabel: { color: "#606266" }, splitLine: { show: false } },
    ],
    series: [
      { name: "订单数（笔）", type: "bar", data: stats.orderTrend.map((row) => row.orders), barMaxWidth: 28, itemStyle: { borderRadius: [2, 2, 0, 0] }, tooltip: { valueFormatter: countTooltip } },
      { name: "到账金额（元）", type: "line", yAxisIndex: 1, data: stats.orderTrend.map((row) => row.creditedAmountMinor / 100), symbolSize: 6, showSymbol: stats.orderTrend.length <= 14, lineStyle: { width: 2.5 }, tooltip: { valueFormatter: amountTooltip } },
    ],
  };
}

export function taskTrendOption(stats: TaskStats): EChartsOption {
  return {
    ...baseOption(), xAxis: dateAxis(stats.trend.map((row) => row.date)), yAxis: countAxis("任务数（个）"),
    series: [
      { name: "任务总量（个）", type: "line", data: stats.trend.map((row) => row.total), symbolSize: 5, showSymbol: stats.trend.length <= 14, lineStyle: { width: 2.5 }, tooltip: { valueFormatter: countTooltip } },
      { name: "已完成（个）", type: "line", data: stats.trend.map((row) => row.succeeded), symbol: "rect", symbolSize: 5, showSymbol: stats.trend.length <= 14, lineStyle: { width: 2 }, tooltip: { valueFormatter: countTooltip } },
      { name: "失败（个）", type: "line", data: stats.trend.map((row) => row.failed), symbol: "triangle", symbolSize: 6, showSymbol: stats.trend.length <= 14, lineStyle: { width: 2, type: "dashed" }, itemStyle: { color: "#c03434" }, tooltip: { valueFormatter: countTooltip } },
    ],
  };
}

export function taskStatusOption(stats: TaskStats): EChartsOption {
  const values = groupedValues(stats.statuses, taskStatusLabel);
  return ringOption("任务数（个）", values.map((row) => ({ ...row, itemStyle: { color: statusColors[row.name] ?? "#52647d" } })));
}

export function taskTypeOption(stats: TaskStats): EChartsOption {
  const values = groupedValues(stats.types, taskTypeLabel).sort((left, right) => right.value - left.value);
  return {
    ...baseOption(), legend: { show: false }, grid: { top: 12, left: 12, right: 38, bottom: 28, containLabel: true },
    xAxis: { ...countAxis("任务数（个）"), nameLocation: "middle", nameGap: 30 },
    yAxis: { type: "category", inverse: true, data: values.map((row) => row.name), axisLine: { show: false }, axisTick: { show: false }, axisLabel: { color: "#4b4d52" } },
    series: [{ name: "任务数（个）", type: "bar", barMaxWidth: 22, data: values.map((row) => row.value), label: { show: true, position: "right", color: "#4b4d52" }, itemStyle: { borderRadius: [0, 2, 2, 0] }, tooltip: { valueFormatter: countTooltip } }],
  };
}

export function modelKindOption(stats: ModelStats): EChartsOption {
  return ringOption("模型数（个）", groupedValues(stats.byKind, modelKindLabel));
}
