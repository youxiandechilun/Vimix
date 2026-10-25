<script setup lang="ts">
import { computed, onBeforeUnmount, reactive, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import { VueFlow, useVueFlow, type Edge, type Node } from "@vue-flow/core";
import { Background } from "@vue-flow/background";
import { Controls } from "@vue-flow/controls";
import "@vue-flow/core/dist/style.css";
import "@vue-flow/core/dist/theme-default.css";
import "@vue-flow/controls/dist/style.css";
import VIcon from "@/components/common/VIcon.vue";
import ElementNode from "@/components/canvas/ElementNode.vue";
import ShotNode from "@/components/canvas/ShotNode.vue";
import { ACTION_LABEL, DRAG_MIME, LANES, TYPE_META, type DragSource } from "@/components/canvas/elementTypes";
import { assetApi, canvasApi, modelApi, workbenchApi } from "@/api/modules";
import { errorMessage, newKey } from "@/api/http";
import { useFrames } from "@/composables/useFrames";
import { useToast } from "@/stores/toast";
import { useSession } from "@/stores/session";
import type { Asset, CanvasElementView, CanvasView, ElementAction, ProfileView } from "@/types/content";

/**
 * 项目元素画布：参考复刻使用视频拆解；同风格创作设置整体创作要求，并展示已有方案的真实分镜。
 * 用户把自己的素材拖到元素上，或在右侧设置文字；生成方案时由工作台 Agent 读取当前项目画布。
 * 画布上的选择不调用模型、不扣积分。
 */
const route = useRoute();
const router = useRouter();
const toast = useToast();
const session = useSession();
const projectId = computed(() => Number(route.params.projectId));

const canvas = ref<CanvasView | null>(null);
const loading = ref(true);
const loadError = ref("");
const selectedId = ref<string | null>(null);
const tab = ref<"detail" | "library">("library");
const positions = reactive<Record<string, { x: number; y: number }>>({});

const images = ref<Asset[]>([]);
const audios = ref<Asset[]>([]);
const profiles = ref<ProfileView[]>([]);
const libraryTab = ref<"PROFILE" | "IMAGE" | "AUDIO">("PROFILE");
const busy = ref(false);
const generating = ref(false);
let scopeVersion = 0;
const current = (version: number) => version === scopeVersion;

async function load(version = scopeVersion): Promise<void> {
  loading.value = true;
  loadError.value = "";
  try {
    const result = await canvasApi.get(projectId.value);
    if (current(version)) canvas.value = result;
  } catch (e) {
    if (current(version)) loadError.value = errorMessage(e);
  } finally {
    if (current(version)) loading.value = false;
  }
}

async function loadLibrary(version = scopeVersion): Promise<void> {
  const [img, aud, prof] = await Promise.all([
    assetApi.list("IMAGE", "", 1, 60), assetApi.list("AUDIO", "", 1, 60), assetApi.profiles(),
  ]);
  if (current(version)) {
    images.value = img.list;
    audios.value = aud.list;
    profiles.value = prof;
  }
}

watch([projectId, () => session.profile?.id], () => {
  const version = ++scopeVersion;
  canvas.value = null;
  selectedId.value = null;
  busy.value = false;
  generating.value = false;
  images.value = []; audios.value = []; profiles.value = [];
  Object.keys(positions).forEach(key => delete positions[key]);
  void load(version);
  void loadLibrary(version).catch(e => { if (current(version)) toast.error(errorMessage(e)); });
}, { immediate: true });
onBeforeUnmount(() => { scopeVersion++; });

const isCreation = computed(() => canvas.value?.source === "CREATION");
const report = computed(() => canvas.value?.report ?? null);
const shots = computed(() => canvas.value?.shots ?? []);
const views = computed(() => canvas.value?.elements ?? []);
const selected = computed(() => views.value.find((v) => v.element.id === selectedId.value) ?? null);
const replacedCount = computed(() => views.value.filter((v) => v.action !== "KEEP").length);
const actionLabel = (action: ElementAction) => isCreation.value
  ? ({ KEEP: "未设置", REPLACE: "已设置", REMOVE: "不使用" }[action]) : ACTION_LABEL[action];
const returnToAnalysis = computed(() => route.query.from === "analysis" && canvas.value?.referenceId != null);
function goBack(): void {
  void router.push(returnToAnalysis.value ? `/references/${canvas.value!.referenceId}/analysis` : `/workbench/${projectId.value}`);
}

const mid = (i: number) => {
  const s = shots.value[i];
  return s ? ((s.startSec ?? 0) + (s.endSec ?? s.startSec ?? 0)) / 2 : 0;
};
/** 元素缩略图：画面类取它第一次出现的镜头中点，剧情取段落起点，声音类不取。 */
function thumbTime(v: CanvasElementView): number | null {
  if (isCreation.value) return null;
  const e = v.element;
  if (["VOICE", "MUSIC", "SFX"].includes(e.type)) return null;
  if (e.type === "PLOT" && e.startSec != null) return e.startSec + 0.3;
  const first = (e.shots ?? []).find((n) => n >= 1 && n <= shots.value.length);
  return first ? mid(first - 1) : null;
}
const frameTimes = computed(() => {
  if (isCreation.value) return [];
  const t = shots.value.map((_, i) => mid(i));
  views.value.forEach((v) => { const s = thumbTime(v); if (s != null) t.push(s); });
  return t;
});
const frames = useFrames(computed(() => isCreation.value ? null : canvas.value?.referenceId ?? null), frameTimes);

const SHOT_STEP = 174;
const ELEM_W = 220;
const LANE_TOP = 330;
const LANE_H = 230;
const flow = useVueFlow("element-canvas");

/** 布局：镜头一排在上；元素按泳道分行，尽量放在它出现镜头的正下方，重叠时依次右移。用户拖动过的位置保留。 */
const nodes = computed<Node[]>(() => {
  const list: Node[] = shots.value.map((s, i) => ({
    id: `shot-${i + 1}`, type: "shot", position: positions[`shot-${i + 1}`] ?? { x: i * SHOT_STEP, y: 0 },
    data: { no: s.no, start: s.startSec, end: s.endSec, frame: isCreation.value ? null : frames.preview(mid(i)),
      previewUrl: s.previewUrl, caption: s.caption },
    selectable: false,
  }));
  if (isCreation.value) {
    const columns = flow.dimensions.value.width >= 780 ? 3 : 2;
    const top = shots.value.length ? LANE_TOP : 64;
    const ordered = LANES.flatMap(lane => views.value.filter(v => lane.types.includes(v.element.type)));
    ordered.forEach((v, index) => {
      const id = `el-${v.element.id}`;
      list.push({ id, type: "element", position: positions[id] ?? { x: (index % columns) * (ELEM_W + 24), y: top + Math.floor(index / columns) * LANE_H },
        data: { view: v, frame: null, active: v.element.id === selectedId.value, source: "CREATION",
          onDropSource: (src: DragSource) => void dropOn(v, src) } });
    });
    return list;
  }
  LANES.forEach((lane, li) => {
    const y = LANE_TOP + li * LANE_H;
    const members = views.value.filter((v) => lane.types.includes(v.element.type));
    list.push({ id: `lane-${lane.key}`, type: "lane", position: { x: -200, y: y + 60 }, data: { label: lane.label, count: members.length },
      draggable: false, selectable: false });
    const placed = members.map((v) => {
      const xs = (v.element.shots ?? []).filter((n) => n >= 1 && n <= shots.value.length).map((n) => (n - 1) * SHOT_STEP);
      const want = xs.length ? xs.reduce((a, b) => a + b, 0) / xs.length - (ELEM_W - 150) / 2 : 0;
      return { v, want };
    }).sort((a, b) => a.want - b.want);
    let cursor = -Infinity;
    for (const { v, want } of placed) {
      const x = Math.max(want, cursor);
      cursor = x + ELEM_W + 24;
      const id = `el-${v.element.id}`;
      const t = thumbTime(v);
      list.push({ id, type: "element", position: positions[id] ?? { x, y },
        data: { view: v, frame: t == null ? null : frames.preview(t), active: v.element.id === selectedId.value, source: "REFERENCE",
          onDropSource: (src: DragSource) => void dropOn(v, src) } });
    }
  });
  return list;
});

const edges = computed<Edge[]>(() => views.value.flatMap((v) => (v.element.shots ?? [])
  .filter((n) => n >= 1 && n <= shots.value.length)
  .map((n) => ({
    id: `e-${v.element.id}-${n}`, source: `el-${v.element.id}`, target: `shot-${n}`, sourceHandle: "top", targetHandle: "bottom",
    animated: v.action === "REPLACE",
    style: { stroke: TYPE_META[v.element.type].color, strokeWidth: v.element.id === selectedId.value ? 2.4 : 1.2,
      opacity: selectedId.value && v.element.id !== selectedId.value ? 0.15 : v.action === "REMOVE" ? 0.25 : 0.6 },
  }))));

/** 初始视口按宽度适配（不按高度缩小到看不清），从左上角开始；泳道向下滚动查看。 */
flow.onNodesInitialized(() => {
  const list = nodes.value;
  if (!list.length) return;
  if (isCreation.value && !shots.value.length) {
    void flow.fitView({ padding: 0.12, maxZoom: 1 });
    return;
  }
  const width = (n: Node) => (n.type === "element" ? ELEM_W : n.type === "shot" ? 150 : 160);
  const minX = Math.min(...list.map((n) => n.position.x));
  const maxX = Math.max(...list.map((n) => n.position.x + width(n)));
  const zoom = Math.min(1, Math.max(0.5, (flow.dimensions.value.width - 40) / (maxX - minX)));
  void flow.setViewport({ x: 20 - minX * zoom, y: 52, zoom });
});

function onNodeClick(e: { node: Node }): void {
  if (e.node.type !== "element") return;
  selectedId.value = e.node.id.slice(3);
  tab.value = "detail";
  draftText.value = selected.value?.replacement?.text ?? "";
}
function onDragStop(e: { node: Node }): void {
  positions[e.node.id] = { ...e.node.position };
}

async function bind(v: CanvasElementView, body: { action: ElementAction; assetId?: number | null; profileId?: number | null; text?: string | null }): Promise<void> {
  if (!canvas.value || busy.value) return;
  const version = scopeVersion;
  const pid = projectId.value;
  busy.value = true;
  try {
    const result = body.action === "KEEP"
      ? await canvasApi.reset(pid, v.element.id)
      : await canvasApi.bind(pid, v.element.id, body);
    if (!current(version)) return;
    canvas.value = result;
    toast.success(`${v.element.name}：${body.action === "KEEP" ? (isCreation.value ? "已清除设置" : "恢复原样") : actionLabel(body.action)}`);
  } catch (e) {
    if (current(version)) toast.error(errorMessage(e));
  } finally {
    if (current(version)) busy.value = false;
  }
}

async function dropOn(v: CanvasElementView, src: DragSource): Promise<void> {
  selectedId.value = v.element.id;
  await bind(v, src.kind === "PROFILE" ? { action: "REPLACE", profileId: src.id } : { action: "REPLACE", assetId: src.id });
}

function dragStart(e: DragEvent, src: DragSource): void {
  e.dataTransfer?.setData(DRAG_MIME, JSON.stringify(src));
  if (e.dataTransfer) e.dataTransfer.effectAllowed = "copy";
}

const draftText = ref("");
const meta = computed(() => (selected.value ? TYPE_META[selected.value.element.type] : null));
const matchingProfiles = computed(() => profiles.value.filter((p) => meta.value?.profile === p.profile.profileType));
const matchingAssets = computed(() => (meta.value?.assets.includes("IMAGE") ? images.value : meta.value?.assets.includes("AUDIO") ? audios.value : []));
/** 口播元素对应的转写分句，便于对照改写。 */
const voiceLines = computed(() => {
  const e = selected.value?.element;
  if (!e || !["VOICE", "PLOT"].includes(e.type)) return [];
  return (report.value?.transcript ?? []).filter((t) => e.startSec == null || t.startSec == null || (t.startSec >= e.startSec - 0.5 && t.startSec <= (e.endSec ?? 1e9)));
});

async function uploadFor(kind: "IMAGE" | "AUDIO", event: Event): Promise<void> {
  const file = (event.target as HTMLInputElement).files?.[0];
  (event.target as HTMLInputElement).value = "";
  if (!file || !selected.value || busy.value) return;
  const target = selected.value;
  const version = scopeVersion;
  try {
    busy.value = true;
    const detail = await assetApi.upload(kind, file);
    if (!current(version)) return;
    busy.value = false;
    await loadLibrary(version);
    if (current(version)) await bind(target, { action: "REPLACE", assetId: detail.asset.id });
  } catch (e) {
    if (current(version)) { busy.value = false; toast.error(errorMessage(e)); }
  }
}

async function generate(): Promise<void> {
  if (!canvas.value || generating.value || busy.value) return;
  const version = scopeVersion;
  const pid = projectId.value;
  const creation = isCreation.value;
  generating.value = true;
  try {
    const preference = (await modelApi.preferences()).find(pref => pref.kind === "TEXT");
    if (!current(version)) return;
    const modelId = preference?.selectedModelId;
    if (modelId == null || !preference?.options.some(model => model.id === modelId && model.priceReady)) {
      toast.error("请返回工作台选择可用的文本模型");
      return;
    }
    const changed = views.value.filter((v) => v.action !== "KEEP").map((v) => `${v.element.id}${v.element.name}`).join("、");
    await workbenchApi.send(pid, {
      text: creation
        ? `按当前项目的元素画布生成创作方案。${changed ? `使用画布中已设置的 ${changed}；` : ""}结合当前会话的创作方向、博主规则和已选资料安排剧情与分镜，先提供方案供用户确认，不直接生成图片或视频。`
        : `按元素画布生成复刻方案：沿用参考视频的镜头节奏，${changed ? `按画布替换 ${changed}` : "画布上没有替换，保持原样复刻"}，其余元素保留。先提供方案供用户确认。`,
      clientMessageId: newKey(), textModelId: modelId, reasoningEffort: preference?.reasoningEffort ?? null, maxPoints: 20,
    });
    if (current(version)) void router.push(`/workbench/${pid}`);
  } catch (e) {
    if (current(version)) toast.error(errorMessage(e));
  } finally {
    if (current(version)) generating.value = false;
  }
}

const ASSET_ICON: Record<string, string> = { IMAGE: "image", AUDIO: "audio" };
</script>

<template>
  <div class="canvas-page">
    <header class="bar">
      <button type="button" class="btn ghost sm" @click="goBack"><VIcon name="arrow-left" :size="15" />{{ returnToAnalysis ? "返回分析" : "返回工作台" }}</button>
      <div class="title">
        <strong>元素画布</strong>
        <span class="muted ellipsis">{{ canvas?.referenceTitle || canvas?.projectTitle }}</span>
        <span v-if="canvas?.analysis" class="tag gray">分析 v{{ canvas.analysis.versionNo }}</span>
        <span v-else-if="canvas?.planVersionNo" class="tag gray">方案 v{{ canvas.planVersionNo }}</span>
        <span v-else-if="isCreation" class="tag gray">创作设置</span>
      </div>
      <span class="muted small">共 {{ views.length }} 个{{ isCreation ? "创作要素" : "元素" }}，已{{ isCreation ? "设置" : "处理" }} {{ replacedCount }} 个</span>
      <button type="button" class="btn primary" :disabled="!views.length || generating || busy" @click="generate"><VIcon name="wand" :size="16" />{{ generating ? "提交中…" : isCreation ? "生成创作方案" : "生成复刻方案" }}</button>
    </header>

    <div v-if="loading" class="empty">正在载入画布…</div>
    <div v-else-if="loadError" class="empty card" role="alert">{{ loadError }}<button type="button" class="btn soft" @click="load()">重试</button></div>
    <div v-else-if="canvas?.source === 'REFERENCE' && !canvas.analysis" class="empty card">
      这条视频还没有分析，先分析后才能拆解元素。
      <button type="button" class="btn primary" @click="router.push(`/references/${canvas?.referenceId}`)">去发起分析</button>
    </div>
    <div v-else-if="canvas?.source === 'REFERENCE' && !views.length" class="empty card">
      当前分析版本没有元素拆解（较早的分析不含这一项）。重新分析后即可在画布上逐个替换人物、商品、场景、剧情和声音。
      <button type="button" class="btn primary" @click="router.push(`/references/${canvas.referenceId}`)">重新分析</button>
    </div>
    <div v-else-if="canvas" class="main">
      <div class="flow">
        <VueFlow id="element-canvas" :nodes="nodes" :edges="edges" :min-zoom="0.2" :max-zoom="1.6" :nodes-connectable="false"
                 :elements-selectable="false" @node-click="onNodeClick" @node-drag-stop="onDragStop">
          <Background :gap="22" pattern-color="var(--border-strong)" />
          <Controls :show-interactive="false" />
          <template #node-element="p"><ElementNode :data="p.data" /></template>
          <template #node-shot="p"><ShotNode :data="p.data" /></template>
          <template #node-lane="p"><div class="lane"><strong>{{ p.data.label }}</strong><span>{{ p.data.count }}</span></div></template>
        </VueFlow>
        <p class="hint"><VIcon name="info" :size="14" />{{ isCreation ? "先设置创作要素，再生成方案。已有方案的分镜显示在上方；点卡片配置，或拖入右侧素材。" : "把右侧素材拖到元素卡片上即可替换；点卡片查看详情、改写文字或去掉。" }}</p>
      </div>

      <aside class="side card">
        <div class="tabs">
          <button type="button" :class="{ on: tab === 'detail' }" :disabled="!selected" @click="tab = 'detail'">元素详情</button>
          <button type="button" :class="{ on: tab === 'library' }" @click="tab = 'library'">我的素材</button>
        </div>

        <section v-if="tab === 'detail' && selected && meta" class="detail" role="region" aria-label="元素详情" tabindex="0">
          <div class="dh" :style="{ '--c': meta.color }">
            <span class="type"><VIcon :name="meta.icon" :size="14" />{{ meta.label }} · {{ selected.element.id }}</span>
            <span class="tag" :class="selected.action === 'KEEP' ? 'gray' : ''">{{ actionLabel(selected.action) }}</span>
          </div>
          <h3>{{ selected.element.name }}</h3>
          <p class="desc">{{ selected.element.description }}</p>
          <p v-if="!isCreation" class="muted small">出现在镜头 {{ (selected.element.shots ?? []).join("、") || "—" }}<template v-if="selected.element.evidence"> · 依据 {{ selected.element.evidence }}</template></p>
          <div v-if="voiceLines.length" class="lines">
            <p v-for="(l, i) in voiceLines" :key="i"><span class="muted">{{ l.startSec == null ? '未提供时间戳，未定位到片段' : `${l.startSec.toFixed(1)}s` }}</span>{{ l.text }}</p>
          </div>

          <div v-if="selected.replacement && selected.action === 'REPLACE'" class="current">
            <img v-if="selected.replacement.previewUrl && selected.replacement.assetType !== 'AUDIO'" :src="selected.replacement.previewUrl" alt="" />
            <audio v-else-if="selected.replacement.previewUrl" :src="selected.replacement.previewUrl" controls />
            <div class="grow">
              <strong>{{ selected.replacement.kind === 'TEXT' ? (isCreation ? '文字要求' : '文字替换') : selected.replacement.name }}</strong>
              <p v-if="selected.replacement.text" class="muted small">{{ selected.replacement.text }}</p>
            </div>
          </div>

          <div class="actions">
            <button type="button" class="btn sm" :disabled="busy || selected.action === 'KEEP'" @click="bind(selected, { action: 'KEEP' })">{{ isCreation ? "清除设置" : "恢复原样" }}</button>
            <button v-if="meta.removable" type="button" class="btn sm danger" :disabled="busy || selected.action === 'REMOVE'" @click="bind(selected, { action: 'REMOVE' })">{{ isCreation ? "不使用" : "去掉" }}</button>
          </div>

          <template v-if="meta.profile && matchingProfiles.length">
            <h4>{{ isCreation ? "选择" : "用" }}{{ meta.profile === 'PERSON' ? '人物' : '商品' }}资料{{ isCreation ? "" : "替换" }}</h4>
            <div class="picks">
              <button v-for="p in matchingProfiles" :key="p.profile.id" type="button" class="pick" :class="{ on: selected.replacement?.kind === 'PROFILE' && selected.replacement.id === p.profile.id }"
                      :disabled="busy" @click="bind(selected, { action: 'REPLACE', profileId: p.profile.id })">
                <img v-if="p.items[0]?.url" :src="p.items[0].url" alt="" /><span>{{ p.profile.name }}</span>
              </button>
            </div>
          </template>
          <template v-if="meta.assets.length">
            <h4>{{ isCreation ? "选择" : "用" }}{{ meta.assets[0] === 'IMAGE' ? '图片' : '音频' }}素材{{ isCreation ? "" : "替换" }}</h4>
            <div class="picks">
              <button v-for="a in matchingAssets" :key="a.id" type="button" class="pick" :class="{ on: selected.replacement?.kind === 'ASSET' && selected.replacement.id === a.id }"
                      :disabled="busy" @click="bind(selected, { action: 'REPLACE', assetId: a.id })">
                <img v-if="a.assetType === 'IMAGE' && a.url" :src="a.url" alt="" /><VIcon v-else :name="ASSET_ICON[a.assetType] ?? 'file'" :size="20" /><span>{{ a.name }}</span>
              </button>
              <label class="pick upload"><VIcon name="upload" :size="18" /><span>上传新的</span>
                <input type="file" :accept="meta.assets[0] === 'IMAGE' ? 'image/png,image/jpeg,image/webp' : 'audio/*'" hidden @change="uploadFor(meta.assets[0]!, $event)" /></label>
            </div>
          </template>
          <template v-if="meta.text">
            <h4>{{ isCreation ? `${meta.label}要求` : meta.text }}</h4>
            <textarea v-model="draftText" class="input" rows="4" :placeholder="selected.element.description" />
            <button type="button" class="btn soft sm" :disabled="busy || !draftText.trim()" @click="bind(selected, { action: 'REPLACE', text: draftText })">{{ isCreation ? "保存文字要求" : "用这段文字替换" }}</button>
            <p v-if="!isCreation && selected.element.type === 'VOICE'" class="muted small">没有录音时可只换文案：成片按新文案出字幕，原声压低为环境声。上传自己的录音则直接作为成片口播。</p>
          </template>
        </section>

        <section v-else class="library" role="region" aria-label="我的素材" tabindex="0">
          <div class="seg">
            <button type="button" :class="{ on: libraryTab === 'PROFILE' }" @click="libraryTab = 'PROFILE'">人物／商品资料</button>
            <button type="button" :class="{ on: libraryTab === 'IMAGE' }" @click="libraryTab = 'IMAGE'">图片</button>
            <button type="button" :class="{ on: libraryTab === 'AUDIO' }" @click="libraryTab = 'AUDIO'">音频</button>
          </div>
          <p class="muted small">{{ isCreation ? "拖到画布中对应的要素，作为本次创作的人物、商品、场景或声音素材。" : "拖到画布上对应的元素：资料和图片替换人物、商品、场景，音频替换口播或音乐。" }}</p>
          <div class="grid">
            <template v-if="libraryTab === 'PROFILE'">
              <div v-for="p in profiles" :key="p.profile.id" class="src" draggable="true"
                   @dragstart="dragStart($event, { kind: 'PROFILE', id: p.profile.id, type: p.profile.profileType, name: p.profile.name, url: p.items[0]?.url ?? null })">
                <img v-if="p.items[0]?.url" :src="p.items[0].url" alt="" /><VIcon v-else name="user" :size="22" />
                <span>{{ p.profile.name }}</span><small class="tag" :class="p.profile.profileType === 'PERSON' ? '' : 'warn'">{{ p.profile.profileType === 'PERSON' ? '人物' : '商品' }}</small>
              </div>
              <p v-if="!profiles.length" class="muted small">还没有资料。可在 素材库 → 人物／商品资料 建立，多角度照片能让替换更稳定。</p>
            </template>
            <template v-else>
              <div v-for="a in libraryTab === 'IMAGE' ? images : audios" :key="a.id" class="src" draggable="true"
                   @dragstart="dragStart($event, { kind: 'ASSET', id: a.id, type: a.assetType, name: a.name, url: a.url })">
                <img v-if="a.assetType === 'IMAGE' && a.url" :src="a.url" alt="" /><VIcon v-else :name="ASSET_ICON[a.assetType] ?? 'file'" :size="22" />
                <span>{{ a.name }}</span>
              </div>
              <p v-if="!(libraryTab === 'IMAGE' ? images : audios).length" class="muted small">还没有{{ libraryTab === 'IMAGE' ? '图片' : '音频' }}素材，可在素材库上传。</p>
            </template>
          </div>
        </section>
      </aside>
    </div>
  </div>
</template>

<style scoped>
.canvas-page { display: flex; flex-direction: column; height: 100%; min-height: 0; min-width: 0; gap: 12px; padding: 44px 20px 12px; overflow: hidden; }
.bar { display: grid; grid-template-columns: auto minmax(0, 1fr) auto auto; align-items: center; gap: 12px; flex: none; }
.bar > .small { max-width: 264px; line-height: 1.5; }
.title { display: flex; align-items: center; gap: 8px; min-width: 0; flex: 1; }
.title strong { font-size: 18px; flex: none; }
.ellipsis { min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.small { font-size: 12px; }
.main { flex: 1; min-height: 0; min-width: 0; display: flex; gap: 12px; overflow: hidden; }
.flow { flex: 1; min-width: 0; position: relative; border: 1px solid var(--border); border-radius: var(--radius-lg); background: var(--surface-soft); overflow: hidden; }
.flow :deep(.vue-flow) { --vf-node-bg: var(--surface); --vf-node-text: var(--text); --vf-connection-path: var(--border-strong); --vf-handle: var(--primary-text); }
.flow :deep(.vue-flow__controls) { box-shadow: var(--shadow); border: 1px solid var(--border); }
.flow :deep(.vue-flow__controls-button) { background: var(--surface); color: var(--text); fill: currentColor; border-bottom-color: var(--border); }
.flow :deep(.vue-flow__controls-button:hover) { background: var(--surface-muted); }
.flow :deep(.vue-flow__edge-textbg) { fill: var(--surface); }
.flow :deep(.vue-flow__edge-text) { fill: var(--text); }
.hint { position: absolute; left: 12px; top: 10px; max-width: calc(100% - 24px); margin: 0; display: flex; align-items: center; gap: 6px; padding: 5px 10px; border-radius: 999px; background: var(--surface-overlay); color: var(--muted); font-size: 12px; box-shadow: var(--shadow); }
.lane { width: 150px; display: flex; align-items: center; gap: 8px; padding: 8px 12px; border-left: 4px solid var(--primary); background: var(--surface-overlay); border-radius: 6px; color: var(--text); }
.lane span { color: var(--muted); font-size: 12px; }
.side { width: 360px; flex: none; display: flex; flex-direction: column; min-height: 0; min-width: 0; padding: 0; overflow: hidden; }
.tabs { display: flex; border-bottom: 1px solid var(--border); flex: none; }
.tabs button { flex: 1; height: 42px; border: 0; background: none; color: var(--muted); font-weight: 600; border-bottom: 2px solid transparent; }
.tabs button.on { color: var(--primary-text); border-bottom-color: var(--primary); }
.tabs button:disabled { opacity: .45; }
.detail, .library { flex: 1; min-height: 0; min-width: 0; overflow-x: hidden; overflow-y: auto; overscroll-behavior: contain; scrollbar-gutter: stable; overflow-wrap: anywhere; padding: 14px 16px; display: flex; flex-direction: column; gap: 8px; }
.detail:focus-visible, .library:focus-visible { outline: 2px solid var(--focus-ring); outline-offset: -2px; }
.detail > *, .library > * { flex-shrink: 0; }
.dh { display: flex; align-items: center; justify-content: space-between; }
.dh .type { display: inline-flex; align-items: center; gap: 4px; color: var(--c); font-weight: 700; font-size: 13px; }
h3 { margin: 2px 0 0; font-size: 17px; }
h4 { margin: 10px 0 0; font-size: 13px; color: var(--text); }
.desc { margin: 0; line-height: 1.55; color: var(--text); }
.lines { background: var(--surface-soft); border: 1px solid var(--border); border-radius: var(--radius-sm); padding: 8px 10px; max-height: 160px; overflow: auto; }
.lines p { margin: 0 0 4px; font-size: 12px; line-height: 1.5; display: flex; gap: 8px; }
.current { display: flex; gap: 10px; align-items: center; padding: 8px; border: 1px solid var(--primary-soft); background: var(--primary-soft); border-radius: var(--radius-sm); }
.current img { width: 48px; height: 64px; object-fit: cover; border-radius: 6px; }
.current audio { width: 150px; height: 32px; }
.current p { margin: 2px 0 0; }
.current .grow { min-width: 0; }
.actions { display: flex; gap: 8px; }
.picks { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 8px; }
.pick { display: flex; flex-direction: column; align-items: center; gap: 4px; padding: 6px; border: 1px solid var(--border); border-radius: var(--radius-sm); background: var(--surface); font-size: 12px; color: var(--text); cursor: pointer; min-height: 72px; justify-content: center; }
.pick img { width: 100%; height: 70px; object-fit: cover; border-radius: 6px; }
.pick span { max-width: 100%; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.pick.on { border-color: var(--primary); box-shadow: 0 0 0 2px var(--primary-soft); }
.pick.upload { border-style: dashed; color: var(--muted); }
.seg { display: flex; gap: 4px; padding: 3px; background: var(--bg-mint); border-radius: 999px; }
.seg button { flex: 1; height: 30px; border: 0; border-radius: 999px; background: none; color: var(--muted); font-size: 12px; font-weight: 600; }
.seg button.on { background: var(--surface); color: var(--primary-text); box-shadow: var(--shadow); }
.grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 10px; }
.src { display: flex; flex-direction: column; gap: 4px; padding: 6px; border: 1px solid var(--border); border-radius: var(--radius-sm); background: var(--surface); cursor: grab; font-size: 12px; align-items: flex-start; }
.src img { width: 100%; height: 110px; object-fit: cover; border-radius: 6px; }
.src span { max-width: 100%; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; font-weight: 600; }
.src:active { cursor: grabbing; }
.grid > p { grid-column: 1 / -1; }
@media (max-width: 1280px) { .side { width: 300px; } .picks { grid-template-columns: repeat(2, minmax(0, 1fr)); } }
@media (max-width: 1100px) {
  .bar { grid-template-columns: auto minmax(0, 1fr) auto; column-gap: 10px; row-gap: 4px; }
  .bar > .small { grid-column: 2; grid-row: 2; max-width: none; }
  .bar > .primary { grid-column: 3; grid-row: 1 / 3; }
}
</style>
