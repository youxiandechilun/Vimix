<script setup lang="ts">
import { computed, onMounted, ref, watch } from "vue";
import { useReturnRefresh } from "@/composables/useReturnRefresh";
import { useRoute, useRouter } from "vue-router";
import UserAvatar from "@/components/common/UserAvatar.vue";
import VIcon from "@/components/common/VIcon.vue";
import { creatorApi, referenceApi, ruleApi } from "@/api/modules";
import ModalDialog from "@/components/common/ModalDialog.vue";
import { errorMessage } from "@/api/http";
import { useLibrary } from "@/stores/library";
import { useToast } from "@/stores/toast";
import type { AnalysisRow, ReferenceVideo, RuleBody, RuleVersion, RuleView } from "@/types/content";
import { dateOnly, duration } from "@/utils/format";

/** UI-14：博主／系列创作规则；Agent 产出为草案，用户确认采用后用于创作；编辑保存为新版本，不改写已提交项目。 */
const route = useRoute();
const router = useRouter();
const library = useLibrary();
const toast = useToast();
const all = ref<RuleView[]>([]);
const ruleId = computed(() => (route.params.ruleId ? Number(route.params.ruleId) : null));
const current = computed(() => all.value.find((r) => r.rule.id === ruleId.value) ?? all.value[0] ?? null);
const versionId = ref<number | null>(null);
const version = ref<RuleVersion | null>(null);
const body = ref<RuleBody | null>(null);
const samples = ref<number[]>([]);
const analyzed = ref<ReferenceVideo[]>([]);
const analyses = ref<AnalysisRow[]>([]);
const pickerOpen = ref(false);
/** 样本按分析版本记录；展示时映射到对应参考视频（同一视频取所选版本）。 */
const sampleRefs = computed(() => samples.value.map((aid) => {
  const a = analyses.value.find((x) => x.id === aid);
  return { analysisId: aid, video: a ? analyzed.value.find((v) => v.id === a.referenceVideoId) ?? null : null };
}));
const pickable = computed(() => {
  const latest = new Map<number, AnalysisRow>();
  for (const a of analyses.value) if (!latest.has(a.referenceVideoId) || latest.get(a.referenceVideoId)!.versionNo < a.versionNo) latest.set(a.referenceVideoId, a);
  const chosenRefs = new Set(sampleRefs.value.map((r) => r.video?.id));
  return [...latest.values()].filter((a) => !chosenRefs.has(a.referenceVideoId))
    .map((a) => ({ analysis: a, video: analyzed.value.find((v) => v.id === a.referenceVideoId) ?? null }));
});
function removeSample(aid: number): void {
  samples.value = samples.value.filter((x) => x !== aid);
  dirty.value = true;
}
function addSample(aid: number): void {
  if (!samples.value.includes(aid)) samples.value = [...samples.value, aid];
  dirty.value = true;
}
const editingKey = ref<keyof RuleBody | null>(null);
const dirty = ref(false);
const creator = computed(() => library.creator(current.value?.rule.creatorId));
const siblings = computed(() => all.value.filter((r) => r.rule.creatorId === current.value?.rule.creatorId));
const SECTIONS: [keyof RuleBody, string][] = [["strategy", "选题与策略"], ["structure", "文案与表达结构"], ["audiovisual", "镜头与视听节奏"],
  ["variables", "模板变量"], ["examples", "使用示例"], ["checklist", "自检与注意事项"], ["evidence", "证据"], ["counterExamples", "反例与不确定"]];

useReturnRefresh(async () => { all.value = await ruleApi.all(); });
onMounted(async () => {
  try {
    all.value = await ruleApi.all();
  } catch (e) {
    toast.error(errorMessage(e));
  }
});

watch(current, (r) => { versionId.value = r?.current?.id ?? r?.versions[0]?.id ?? null; }, { immediate: true });
watch(versionId, async (id) => {
  version.value = null;
  body.value = null;
  if (!id) return;
  const d = await ruleApi.version(id);
  version.value = d.version;
  body.value = d.body;
  samples.value = d.sampleAnalysisIds;
  dirty.value = false;
  const creatorId = current.value?.rule.creatorId ?? null;
  const [refs, list] = await Promise.all([referenceApi.list({ creatorId, analysisStatus: "DONE", pageSize: 100 }),
    creatorId ? creatorApi.analyses(creatorId) : Promise.resolve([] as AnalysisRow[])]);
  analyzed.value = refs.list;
  // 样本可能是旧分析版本（列表只含最新版）：逐个补查
  const missing = d.sampleAnalysisIds.filter((aid) => !list.some((a) => a.id === aid));
  const extra = await Promise.all(missing.map((aid) => referenceApi.analysis(aid).then((r) => r.row).catch(() => null)));
  analyses.value = [...list, ...extra.filter((a): a is AnalysisRow => a !== null)];
});

async function save(): Promise<void> {
  if (!current.value || !body.value) return;
  try {
    const saved = await ruleApi.edit(current.value.rule.creatorId, current.value.rule.seriesName, body.value, samples.value);
    toast.success(`已保存并采用 v${saved.versionNo}`);
    all.value = await ruleApi.all();
    versionId.value = saved.id;
  } catch (e) {
    toast.error(errorMessage(e));
  }
}

async function adopt(): Promise<void> {
  if (!version.value) return;
  try {
    await ruleApi.adopt(version.value.id);
    toast.success("已采用该版本，后续创作可选用");
    all.value = await ruleApi.all();
  } catch (e) {
    toast.error(errorMessage(e));
  }
}

function lines(text: string | null): string[] {
  return (text ?? "").split(/[\n；;]/).map((s) => s.trim()).filter(Boolean);
}
</script>

<template>
  <div class="page">
    <h1 class="page-title drag head">创作规则</h1>
    <div v-if="!all.length" class="empty card">还没有创作规则。在博主详情的“创作规则”中选择已分析样本提炼。<button type="button" class="btn primary" @click="router.push('/creators')">去我的博主</button></div>
    <div v-else class="cols">
      <aside class="series card">
        <div class="who"><UserAvatar :src="creator?.avatarUrl" :name="creator?.nickname ?? '?'" :size="58" /><div><strong>{{ creator?.nickname }}</strong><div class="muted small">{{ creator?.tags.join(" · ") }}</div></div></div>
        <div class="sh"><strong>内容系列</strong><button type="button" class="btn sm" @click="router.push(`/creators/${current?.rule.creatorId}?tab=rules`)"><VIcon name="plus" :size="14" />新建系列</button></div>
        <button v-for="r in siblings" :key="r.rule.id" type="button" class="s" :class="{ on: r.rule.id === current?.rule.id }" @click="router.push(`/rules/${r.rule.id}`)">
          <strong>{{ r.rule.seriesName }} <small>v{{ r.current?.versionNo ?? r.versions[0]?.versionNo }}</small></strong>
          <small class="muted">{{ r.current ? "已采用" : "草案待确认" }}</small></button>
        <div v-if="all.some((x) => x.rule.creatorId !== current?.rule.creatorId)" class="other muted small">其他博主：
          <button v-for="r in all.filter((x) => x.rule.creatorId !== current?.rule.creatorId)" :key="r.rule.id" type="button" class="link-btn" @click="router.push(`/rules/${r.rule.id}`)">{{ library.creator(r.rule.creatorId)?.nickname }} · {{ r.rule.seriesName }}</button></div>
      </aside>
      <main v-if="current && version && body" class="body card">
        <div class="bh">
          <h2>{{ current.rule.seriesName }}</h2>
          <select v-model="versionId" class="vsel" aria-label="规则版本"><option v-for="v in current.versions" :key="v.id" :value="v.id">v{{ v.versionNo }}{{ v.status === "ADOPTED" ? " · 已采用" : v.status === "DRAFT" ? " · 草案" : "" }}</option></select>
          <span class="grow" />
          <button type="button" class="btn primary" :disabled="version.status !== 'ADOPTED'" @click="router.push({ path: '/workbench/new', query: { creator: String(current.rule.creatorId) } })"><VIcon name="play-fill" :size="14" />用于创作</button>
          <button v-if="version.status === 'DRAFT'" type="button" class="btn soft" @click="adopt"><VIcon name="check" />确认采用</button>
          <button type="button" class="btn" :disabled="!dirty" @click="save"><VIcon name="file" />保存修改</button>
          <button type="button" class="btn" @click="router.push(`/creators/${current.rule.creatorId}?tab=rules`)"><VIcon name="wand" />提炼新规则</button>
        </div>
        <p class="muted">样本 {{ version.sampleCount }} 条 · {{ body.confidence === "STABLE" ? "稳定规律" : "初步规律（样本较少）" }} · {{ version.author === "AGENT" ? "Agent 草案" : "用户编辑" }} · {{ dateOnly(version.createdAt) }}
          <span v-if="version.isDev" class="tag dev">开发模拟</span></p>
        <div class="intro">基于已分析的参考视频，总结该系列的创作风格、内容结构和表现方式。你可以直接修改，保存后生成新版本。</div>
        <div v-for="([key, label], i) in SECTIONS" :key="key" class="sec">
          <div class="sech"><span class="no">{{ i + 1 }}</span><strong class="grow">{{ label }}</strong>
            <button type="button" class="link-btn" @click="editingKey = editingKey === key ? null : key"><VIcon name="edit" :size="14" />{{ editingKey === key ? "完成" : "编辑" }}</button></div>
          <textarea v-if="editingKey === key" v-model="body[key] as string" class="input" rows="4" @input="dirty = true" />
          <ul v-else><li v-for="(l, j) in lines(body[key] as string | null)" :key="j">{{ l }}</li><li v-if="!lines(body[key] as string | null).length" class="muted">未提供</li></ul>
        </div>
      </main>
      <aside class="evidence card">
        <div class="sh"><h3>来源与证据</h3><small class="muted"><VIcon name="info" :size="13" /> 基于以下参考视频</small></div>
        <div v-for="(r, i) in sampleRefs.slice(0, 6)" :key="r.analysisId" class="ev">
          <span class="no">{{ i + 1 }}</span><span class="mini"><img v-if="r.video?.coverUrl" :src="r.video.coverUrl" alt="" /><i v-if="r.video?.durationMs">{{ duration(r.video.durationMs) }}</i></span>
          <div class="grow"><div class="t">{{ r.video?.title ?? `分析 #${r.analysisId}` }}</div><small class="muted">{{ r.video ? dateOnly(r.video.publishedAt) : "参考视频已移除" }}</small></div>
        </div>
        <div class="range"><VIcon name="file" /><div class="grow"><strong>样本范围</strong><div class="muted small">来自 {{ samples.length }} 个已分析的抖音视频</div></div>
          <button type="button" class="btn sm" @click="router.push(`/creators/${current?.rule.creatorId}?tab=rules`)">管理样本 <VIcon name="arrow-right" :size="14" /></button></div>
      </aside>
    </div>
    <div v-if="current && version" class="picker card">
      <VIcon name="play" :size="20" /><div class="ph"><strong>从已分析视频选择</strong><small class="muted">规则的样本范围，已选 <b>{{ samples.length }}</b> 条；修改后保存为新版本</small></div>
      <div class="chips">
        <div v-for="r in sampleRefs" :key="r.analysisId" class="chip-v"><span class="mini"><img v-if="r.video?.coverUrl" :src="r.video.coverUrl" alt="" /></span>
          <div class="grow"><div class="t">{{ r.video?.title ?? `分析 #${r.analysisId}` }}</div><small class="muted">{{ r.video ? dateOnly(r.video.publishedAt) : "" }}</small></div>
          <button type="button" class="x" :aria-label="`移除样本 ${r.video?.title ?? r.analysisId}`" @click="removeSample(r.analysisId)"><VIcon name="close" :size="13" /></button></div>
        <button type="button" class="more" :disabled="!pickable.length" @click="pickerOpen = true"><VIcon name="plus" />选择更多视频</button>
      </div>
    </div>
    <ModalDialog :open="pickerOpen" title="选择已分析视频" :width="640" @close="pickerOpen = false">
      <div v-if="!pickable.length" class="muted">没有可加入的已分析视频</div>
      <button v-for="p in pickable" :key="p.analysis.id" type="button" class="pick" @click="addSample(p.analysis.id); pickerOpen = false">
        <span class="mini"><img v-if="p.video?.coverUrl" :src="p.video.coverUrl" alt="" /></span>
        <div class="grow"><div class="t">{{ p.video?.title ?? `分析 #${p.analysis.id}` }}</div><small class="muted">分析 v{{ p.analysis.versionNo }} · {{ p.analysis.summary ?? "" }}</small></div>
        <VIcon name="plus" /></button>
    </ModalDialog>
  </div>
</template>

<style scoped>
.head { padding-top: 22px; }
.cols { display: grid; grid-template-columns: 236px minmax(0, 1fr) 340px; gap: 12px; align-items: start; }
.card { box-shadow: none; }
.series { padding: 16px; display: flex; flex-direction: column; gap: 8px; }
.who { display: flex; gap: 12px; align-items: center; padding-bottom: 12px; }
.small { font-size: 12.5px; }
.sh { display: flex; justify-content: space-between; align-items: center; margin: 4px 0; }
.sh h3 { margin: 0; }
.s { display: flex; flex-direction: column; gap: 4px; padding: 12px; border-radius: 10px; border: 0; background: none; text-align: left; border-left: 3px solid transparent; }
.s.on { background: var(--primary-soft); border-left-color: var(--primary); }
.s small { font-weight: 400; color: var(--muted); }
.other { margin-top: 12px; display: flex; flex-direction: column; gap: 4px; align-items: flex-start; }
.body { padding: 18px 20px; }
.bh { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; row-gap: 10px; }
.bh h2 { margin: 0; font-size: 26px; white-space: nowrap; }
.vsel { height: 34px; border-radius: 8px; border: 1px solid var(--border); background: var(--primary-soft); color: var(--primary-text); font-weight: 600; padding: 0 8px; }
.intro { padding: 14px; border-radius: 10px; background: var(--surface-soft); color: var(--text-2); font-size: 14px; margin-bottom: 12px; }
.sec { border: 1px solid var(--border); border-radius: 12px; padding: 14px 16px; margin-bottom: 10px; }
.sech { display: flex; align-items: center; gap: 12px; }
.no { width: 26px; height: 26px; border-radius: 50%; background: #f0f3f1; display: grid; place-items: center; font-size: 13px; flex: none; }
.sec ul { margin: 8px 0 0 38px; padding-left: 14px; color: var(--text-2); line-height: 1.75; font-size: 14.5px; }
.evidence { padding: 16px; }
.ev { display: flex; gap: 12px; align-items: center; padding: 10px 0; border-bottom: 1px solid var(--border); }
.mini { position: relative; width: 112px; height: 72px; border-radius: 8px; overflow: hidden; background: #e8eeea; flex: none; }
.mini img { width: 100%; height: 100%; object-fit: cover; }
.mini i { position: absolute; right: 4px; bottom: 4px; font-style: normal; background: rgba(0, 0, 0, .55); color: #fff; font-size: 12px; padding: 0 5px; border-radius: 4px; }
.t { font-weight: 600; font-size: 14px; display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; }
.range { display: flex; gap: 10px; align-items: center; margin-top: 14px; padding: 14px; border: 1px solid var(--border); border-radius: 12px; }
.picker { position: sticky; bottom: 0; z-index: 4; display: flex; align-items: center; gap: 14px; padding: 12px 16px; margin-top: 12px; box-shadow: 0 -6px 18px rgba(23, 35, 29, .06); }
.ph { display: flex; flex-direction: column; gap: 4px; width: 240px; flex: none; }
.chips { flex: 1; display: flex; gap: 10px; overflow-x: auto; }
.chip-v { display: flex; align-items: center; gap: 10px; width: 236px; flex: none; padding: 6px 8px; border: 1px solid var(--accent); border-radius: 10px; background: var(--surface-soft); }
.chip-v .t, .pick .t { font-size: 13.5px; font-weight: 600; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.chip-v .grow { min-width: 0; }
.x { border: 0; background: none; color: var(--muted); padding: 4px; }
.chip-v .mini, .pick .mini { width: 64px; height: 46px; }
.more { width: 200px; flex: none; border: 1.5px dashed var(--border-strong); border-radius: 10px; background: #fff; display: inline-flex; align-items: center; justify-content: center; gap: 6px; color: var(--text-2); }
.pick { display: flex; align-items: center; gap: 12px; width: 100%; padding: 10px; border: 0; border-bottom: 1px solid var(--border); background: none; text-align: left; }
.pick .grow { min-width: 0; }
</style>
