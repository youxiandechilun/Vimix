import type { ECharts } from "echarts/core";

interface ChartEngine {
  create(host: HTMLDivElement): ECharts;
}

let enginePromise: Promise<ChartEngine> | undefined;

/** 只在首页首次需要绘图时加载所需图形与渲染器，失败后允许重新加载。 */
export function loadChartEngine(): Promise<ChartEngine> {
  if (!enginePromise) {
    enginePromise = Promise.all([
      import("echarts/core").then(({ init, use }) => ({ init, use })),
      import("echarts/charts").then(({ LineChart, BarChart, PieChart }) => [LineChart, BarChart, PieChart]),
      import("echarts/components").then(({ GridComponent, LegendComponent, TooltipComponent, AriaComponent }) => [GridComponent, LegendComponent, TooltipComponent, AriaComponent]),
      import("echarts/renderers").then(({ CanvasRenderer }) => CanvasRenderer),
    ]).then(([core, charts, components, renderer]) => {
      core.use([...charts, ...components, renderer]);
      return { create: (host: HTMLDivElement) => core.init(host, undefined, { renderer: "canvas", useDirtyRect: true }) };
    }).catch((cause: unknown) => {
      enginePromise = undefined;
      throw cause;
    });
  }
  return enginePromise;
}
