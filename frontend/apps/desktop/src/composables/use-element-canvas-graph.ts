import { computed, nextTick, reactive, ref, watch, type Ref } from "vue";
import { useVueFlow, type Edge, type Node } from "@vue-flow/core";
import { LANES, TYPE_META, type DragSource } from "@/components/canvas/elementTypes";
import { useFrames } from "@/composables/useFrames";
import type { CanvasElementView, CanvasView } from "@/types/content";
import { resourceNodes, type ResourceActions } from "@/components/canvas/creative-resources";
import { planTimeline } from "@/utils/plan-timeline";

interface GraphOptions {
  id: string;
  canvas: Readonly<Ref<CanvasView | null>>;
  graphKey: Readonly<Ref<string>>;
  selectedId: Ref<string | null>;
  dropOn: (view: CanvasElementView, source: DragSource) => Promise<void>;
  resources?: ResourceActions;
}
const SHOT_STEP = 174;
const ELEM_W = 220;
const LANE_TOP = 330;
const LANE_H = 230;

/** 初次载入或切换视频来源时定位一次；刷新数据、改变侧栏和工作台布局不重置平移与缩放。 */
export function useElementCanvasGraph(options: GraphOptions) {
  const flow = useVueFlow(options.id);
  const positions = reactive<Record<string, { x: number; y: number }>>({});
  const columns = ref(2);
  const isCreation = computed(() => options.canvas.value?.source === "CREATION");
  const plan = computed(() => options.canvas.value?.creativeState?.latestPlan);
  const shots = computed(() => {
    const current = options.canvas.value;
    if (isCreation.value && plan.value?.shots.length && plan.value.shots.every(shot => Number.isFinite(shot.durationMs))) {
      return planTimeline(plan.value.shots).map(({ shot, startMs, endMs }) => ({ no: shot.shotNo, startSec: startMs / 1000, endSec: endMs / 1000,
        caption: shot.visual, previewUrl: current?.shots.find(item => item.no === shot.shotNo)?.previewUrl ?? null }));
    }
    return current?.shots ?? [];
  });
  const views = computed(() => options.canvas.value?.elements ?? []);
  let viewportInitialized = false;
  watch(options.graphKey, async () => {
    viewportInitialized = false;
    columns.value = flow.dimensions.value.width >= 780 ? 3 : 2;
    Object.keys(positions).forEach(key => delete positions[key]);
    const key = options.graphKey.value;
    await nextTick();
    // 新分析沿用相同元素 ID 时 VueFlow 不会再次发出初始化事件，仍需定位到新来源。
    if (key === options.graphKey.value && flow.areNodesInitialized.value) await initializeViewport();
  }, { flush: "sync" });

  const mid = (index: number): number => {
    const shot = shots.value[index];
    return shot ? ((shot.startSec ?? 0) + (shot.endSec ?? shot.startSec ?? 0)) / 2 : 0;
  };
  function thumbTime(view: CanvasElementView): number | null {
    if (isCreation.value) return null;
    const element = view.element;
    if (["VOICE", "MUSIC", "SFX"].includes(element.type)) return null;
    if (element.type === "PLOT" && element.startSec != null) return element.startSec + 0.3;
    const first = (element.shots ?? []).find(no => no >= 1 && no <= shots.value.length);
    return first ? mid(first - 1) : null;
  }
  const frameTimes = computed(() => {
    if (isCreation.value) return [];
    const times = shots.value.map((_, index) => mid(index));
    views.value.forEach(view => { const second = thumbTime(view); if (second != null) times.push(second); });
    return times;
  });
  const frames = useFrames(computed(() => isCreation.value ? null : options.canvas.value?.referenceId ?? null), frameTimes);

  const nodes = computed<Node[]>(() => {
    const list: Node[] = shots.value.map((shot, index) => ({
      id: `shot-${index + 1}`, type: "shot", position: positions[`shot-${index + 1}`] ?? { x: index * (isCreation.value ? 244 : SHOT_STEP), y: 0 },
      data: { no: shot.no, start: shot.startSec, end: shot.endSec, frame: isCreation.value ? null : frames.preview(mid(index)),
        previewUrl: shot.previewUrl, caption: shot.caption,
        ...(isCreation.value && plan.value ? { planShot: plan.value.shots.find(item => item.shotNo === shot.no), aspectRatio: plan.value.plan.aspectRatio ?? "9:16",
          editTo: `/workbench/${options.canvas.value!.projectId}/plan?plan=${plan.value.plan.id}&shot=${plan.value.shots.find(item => item.shotNo === shot.no)?.id ?? ''}` } : {}) }, selectable: false,
    }));
    if (isCreation.value) {
      const top = shots.value.length ? 440 : 64;
      const ordered = LANES.flatMap(lane => views.value.filter(view => lane.types.includes(view.element.type)));
      ordered.forEach((view, index) => {
        const id = `el-${view.element.id}`;
        list.push({ id, type: "element", position: positions[id] ?? {
          x: (index % columns.value) * (ELEM_W + 24), y: top + Math.floor(index / columns.value) * LANE_H },
        data: { view, frame: null, active: view.element.id === options.selectedId.value, source: "CREATION",
          onDropSource: (source: DragSource) => { void options.dropOn(view, source); } } });
      });
      return appendResources(list, top + Math.ceil(ordered.length / columns.value) * LANE_H);
    }
    LANES.forEach((lane, laneIndex) => {
      const y = LANE_TOP + laneIndex * LANE_H;
      const members = views.value.filter(view => lane.types.includes(view.element.type));
      list.push({ id: `lane-${lane.key}`, type: "lane", position: { x: -200, y: y + 60 },
        data: { label: lane.label, count: members.length }, draggable: false, selectable: false });
      const placed = members.map(view => {
        const xs = (view.element.shots ?? []).filter(no => no >= 1 && no <= shots.value.length).map(no => (no - 1) * SHOT_STEP);
        const want = xs.length ? xs.reduce((sum, x) => sum + x, 0) / xs.length - (ELEM_W - 150) / 2 : 0;
        return { view, want };
      }).sort((a, b) => a.want - b.want);
      let cursor = -Infinity;
      for (const { view, want } of placed) {
        const x = Math.max(want, cursor);
        cursor = x + ELEM_W + 24;
        const id = `el-${view.element.id}`;
        const second = thumbTime(view);
        list.push({ id, type: "element", position: positions[id] ?? { x, y },
          data: { view, frame: second == null ? null : frames.preview(second), active: view.element.id === options.selectedId.value,
            source: "REFERENCE", onDropSource: (source: DragSource) => { void options.dropOn(view, source); } } });
      }
    });
    return appendResources(list, LANE_TOP + LANES.length * LANE_H);
  });

  function appendResources(list: Node[], top: number): Node[] {
    if (!options.resources) return list;
    const resources = resourceNodes(options.canvas.value, options.resources, top + 24, columns.value);
    return [...list, ...resources.map(node => ({ ...node, position: positions[node.id] ?? node.position }))];
  }

  const edges = computed<Edge[]>(() => views.value.flatMap(view => (view.element.shots ?? [])
    .filter(no => no >= 1 && no <= shots.value.length).map(no => ({
      id: `e-${view.element.id}-${no}`, source: `el-${view.element.id}`, target: `shot-${no}`, sourceHandle: "top", targetHandle: "bottom",
      animated: view.action === "REPLACE",
      style: { stroke: TYPE_META[view.element.type].color, strokeWidth: view.element.id === options.selectedId.value ? 2.4 : 1.2,
        opacity: options.selectedId.value && view.element.id !== options.selectedId.value ? 0.15 : view.action === "REMOVE" ? 0.25 : 0.6 },
    }))));

  async function initializeViewport(): Promise<void> {
    if (viewportInitialized || !nodes.value.length) return;
    viewportInitialized = true;
    const key = options.graphKey.value;
    columns.value = flow.dimensions.value.width >= 780 ? 3 : 2;
    await nextTick();
    if (key !== options.graphKey.value) return;
    if (isCreation.value && !shots.value.length) {
      await flow.fitView({ padding: 0.12, maxZoom: 1 });
      return;
    }
    const width = (node: Node) => node.type === "element" ? ELEM_W : node.type === "shot" ? isCreation.value ? 220 : 150 : 160;
    const minX = Math.min(...nodes.value.map(node => node.position.x));
    const maxX = Math.max(...nodes.value.map(node => node.position.x + width(node)));
    const zoom = Math.min(1, Math.max(0.5, (flow.dimensions.value.width - 40) / (maxX - minX)));
    await flow.setViewport({ x: 20 - minX * zoom, y: 52, zoom });
  }
  flow.onNodesInitialized(initializeViewport);
  function onDragStop(event: { node: Node }): void { positions[event.node.id] = { ...event.node.position }; }
  async function focusResources(): Promise<void> { await flow.fitView({ nodes: nodes.value.filter(node => node.type === "resource").map(node => node.id), padding: .15, maxZoom: 1 }); }
  return { nodes, edges, onDragStop, focusResources };
}
