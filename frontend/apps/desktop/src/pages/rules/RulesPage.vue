<script setup lang="ts">
import ContentTransition from "@/components/common/ContentTransition.vue";
import { computed, onBeforeUnmount, onDeactivated, onMounted, ref, watch } from "vue";
import PageHeader from "@/components/common/PageHeader.vue";
import { useReturnRefresh } from "@/composables/useReturnRefresh";
import { useRoute, useRouter } from "vue-router";
import UserAvatar from "@/components/common/UserAvatar.vue";
import VIcon from "@/components/common/VIcon.vue";
import { creatorApi, referenceApi, ruleApi } from "@/api/modules";
import ModalDialog from "@/components/common/ModalDialog.vue";
import { errorMessage } from "@/api/http";
import { useLibrary } from "@/stores/library";
import { useToast } from "@/stores/toast";
import type { AnalysisRow, ReferenceVideo, RuleBody, RuleSkill, RuleVersion, RuleView } from "@/types/content";
import { dateOnly, duration } from "@/utils/format";

/** UI-14：博主／系列创作规则；Agent 产出为草案，用户确认采用后用于创作；编辑保存为新版本，不改写已提交项目。 */
const route = useRoute();
const router = useRouter();
const library = useLibrary();
const toast = useToast();
const all = ref<RuleView[]>([]);
// 每条规则按路径独立缓存，离场页不跟随其他页面的 params 改变内容。
const ruleId = ref(route.params.ruleId ? Number(route.params.ruleId) : null);
const selectedCreatorId = ref<number | null>(Number(route.query.creator) || null);
const loading = ref(true);
const loadError = ref("");
const versionLoading = ref(false);
const versionError = ref("");
const saving = ref(false);
let versionRequest = 0;
const current = computed(() => ruleId.value ? all.value.find((r) => r.rule.id === ruleId.value) ?? null : all.value.find((r) => r.rule.creatorId === selectedCreatorId.value) ?? null);
watch(() => library.creators, (creators) => { if (!selectedCreatorId.value && !ruleId.value) selectedCreatorId.value = creators[0]?.id ?? null; }, { immediate: true });
watch([() => route.path, () => route.query.creator], ([path, id]) => { if (path === "/rules" && Number(id)) selectedCreatorId.value = Number(id); });
function selectCreator(id: number): void { selectedCreatorId.value = id; void router.replace({ path: "/rules", query: { creator: String(id) } }); }
function openExtraction(): void { void router.push(creator.value ? `/creators/${creator.value.id}?tab=rules` : "/creators?add=1"); }
async function loadRules(): Promise<void> {
  loading.value = true; loadError.value = "";
  try { all.value = await ruleApi.all(); }
  catch (e) { loadError.value = errorMessage(e); }
  finally { loading.value = false; }
}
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
const creator = computed(() => library.creator(current.value?.rule.creatorId ?? selectedCreatorId.value));
const siblings = computed(() => all.value.filter((r) => r.rule.creatorId === (current.value?.rule.creatorId ?? selectedCreatorId.value)));
const SECTIONS: [keyof RuleBody, string][] = [["strategy", "选题与策略"], ["structure", "文案与表达结构"], ["audiovisual", "镜头与视听节奏"],
  ["variables", "模板变量"], ["examples", "使用示例"], ["checklist", "自检与注意事项"], ["evidence", "证据"], ["counterExamples", "反例与不确定"]];

useReturnRefresh(() => { if (!dirty.value) return loadRules(); });
onMounted(loadRules);
onDeactivated(() => { pickerOpen.value = false; });
onBeforeUnmount(() => { versionRequest++; });
watch(current, (r) => {
  if (r) selectedCreatorId.value = r.rule.creatorId;
  versionId.value = r?.current?.id ?? r?.versions[0]?.id ?? null;
}, { immediate: true });
watch(versionId, (id) => { void loadVersion(id); });
async function loadVersion(id: number | null): Promise<void> {
  const request = ++versionRequest;
  version.value = null; body.value = null; samples.value = []; analyses.value = []; analyzed.value = [];
  versionError.value = ""; editingKey.value = null; dirty.value = false;
  versionLoading.value = Boolean(id);
  if (!id) return;
  const creatorId = current.value?.rule.creatorId ?? null;
  try {
    const d = await ruleApi.version(id);
    if (request !== versionRequest) return;
    version.value = d.version; body.value = d.body; samples.value = d.sampleAnalysisIds;
    const [refs, list] = await Promise.all([referenceApi.list({ creatorId, analysisStatus: "DONE", pageSize: 100 }), creatorId ? creatorApi.analyses(creatorId) : Promise.resolve([] as AnalysisRow[])]);
    const missing = d.sampleAnalysisIds.filter((aid) => !list.some((a) => a.id === aid));
    const extra = await Promise.all(missing.map((aid) => referenceApi.analysis(aid).then((r) => r.row).catch(() => null)));
    if (request !== versionRequest) return;
    analyzed.value = refs.list;
    analyses.value = [...list, ...extra.filter((a): a is AnalysisRow => a !== null)];
  } catch (e) { if (request === versionRequest) versionError.value = errorMessage(e); }
  finally { if (request === versionRequest) versionLoading.value = false; }
}

async function save(): Promise<void> {
  if (!current.value || !body.value || saving.value) return;
  const target = current.value.rule;
  saving.value = true;
  try {
    const saved = await ruleApi.edit(target.creatorId, target.seriesName, body.value, samples.value);
    toast.success(`已保存并采用 v${saved.versionNo}`);
    all.value = await ruleApi.all();
    if (current.value?.rule.id === target.id) { versionId.value = saved.id; dirty.value = false; }
  } catch (e) { toast.error(errorMessage(e)); }
  finally { saving.value = false; }
}

async function adopt(): Promise<void> {
  if (!version.value) return;
  try {
    const adopted = await ruleApi.adopt(version.value.id);
    if (version.value?.id === adopted.id) version.value = adopted;
    toast.success("已采用该版本，后续创作可选用");
    all.value = await ruleApi.all();
  } catch (e) {
    toast.error(errorMessage(e));
  }
}

/** 查看／导出该版本的 SKILL.md：与创作对话加载的规则 Skill 同一份文本（未保存的修改不包含在内）。 */
const skillOpen = ref(false);
const skill = ref<RuleSkill | null>(null);
const skillError = ref("");
let skillRequest = 0;
async function openSkill(): Promise<void> {
  if (!version.value) return;
  const request = ++skillRequest;
  skillOpen.value = true; skill.value = null; skillError.value = "";
  try {
    const loaded = await ruleApi.skill(version.value.id);
    if (request === skillRequest) skill.value = loaded;
  } catch (e) { if (request === skillRequest) skillError.value = errorMessage(e); }
}
async function copySkill(): Promise<void> {
  if (!skill.value) return;
  try { await navigator.clipboard.writeText(skill.value.source); toast.success("SKILL.md 已复制"); }
  catch { toast.error("复制失败，请手动选择文本"); }
}
function exportSkill(): void {
  if (!skill.value) return;
  const url = URL.createObjectURL(new Blob([skill.value.source], { type: "text/markdown;charset=utf-8" }));
  const anchor = document.createElement("a");
  anchor.href = url;
  anchor.download = `${skill.value.name}-SKILL.md`;
  anchor.click();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}
onDeactivated(() => { skillOpen.value = false; });

function lines(text: string | null): string[] {
  return (text ?? "").split(/[\n；;]/).map((s) => s.trim()).filter(Boolean);
}
</script>


<template>
  <div class="page rules-page">
    <PageHeader title="创作规则" description="从参考视频中整理内容风格、表达结构与镜头习惯，沉淀为可复用的创作规则。"><button type="button" class="btn primary" @click="openExtraction"><VIcon :name="creator ? 'wand' : 'plus'" :size="16" />{{ creator ? '提炼规则' : '添加博主' }}</button></PageHeader>
    <div v-if="library.creators.length" class="creator-strip" role="group" aria-label="选择规则所属博主"><button v-for="c in library.creators" :key="c.id" type="button" :class="{ active: c.id === selectedCreatorId }" :aria-pressed="c.id === selectedCreatorId" @click="selectCreator(c.id)"><UserAvatar :src="c.avatarUrl" :name="c.nickname" :size="32" /><span class="creator-name">{{ c.nickname }}</span><small>{{ all.filter(r => r.rule.creatorId === c.id).length }} 个系列</small></button></div>
    <ContentTransition :view-key="selectedCreatorId ?? 'all'" :pending="loading && !all.length" fill>
      <div v-if="loading && !all.length" class="rules-loading skeleton" aria-label="正在加载创作规则" />
    <div v-else-if="loadError" class="empty card"><p>{{ loadError }}</p><button type="button" class="btn" @click="loadRules">重新加载</button></div>
    <div v-else-if="!current" class="rules-intro">
      <section class="intro-card card"><div class="intro-copy"><span class="intro-label"><VIcon name="sparkle" :size="15" />让灵感有迹可循</span><h2>{{ creator ? `为${creator.nickname}整理第一份规则` : '把喜欢的风格，变成自己的创作方法' }}</h2><p>选取已分析的参考视频，提炼选题、文案和镜头节奏。确认采用后，下次创作就能直接使用。</p><div class="intro-actions"><button type="button" class="btn primary" @click="openExtraction">{{ creator ? '选择样本，提炼规则' : '添加参考博主' }}<VIcon name="arrow-right" :size="16" /></button><button type="button" class="btn ghost" @click="router.push({ path: '/references', query: creator ? { creator: String(creator.id) } : {} })">浏览参考视频</button></div></div><div class="rule-art" aria-hidden="true"><div class="art-sheet"><span class="art-stamp"><VIcon name="text" :size="26" :stroke="1.5" /></span><i /><i /><i /><div class="art-check"><VIcon name="check" :size="14" />创作风格</div><div class="art-check"><VIcon name="check" :size="14" />内容结构</div><div class="art-check"><VIcon name="check" :size="14" />镜头节奏</div></div><span class="art-spark"><VIcon name="sparkle" :size="26" /></span></div></section>
      <div class="guide-steps"><article><span class="step-icon"><VIcon name="play" :size="21" /></span><div><small>01</small><h3>选择参考视频</h3><p>收录博主作品，挑选有代表性的内容。</p></div></article><article><span class="step-icon"><VIcon name="wand" :size="21" /></span><div><small>02</small><h3>分析内容样本</h3><p>了解选题、表达方式和镜头组织。</p></div></article><article><span class="step-icon"><VIcon name="check-circle" :size="21" /></span><div><small>03</small><h3>确认并用于创作</h3><p>检查规则，按自己的需要调整后采用。</p></div></article></div>
    </div>
    <div v-else class="rules-workspace">
      <aside class="series card"><div class="series-heading"><span>内容系列</span><button type="button" class="btn icon sm" aria-label="新建内容系列" @click="openExtraction"><VIcon name="plus" :size="15" /></button></div><button v-for="r in siblings" :key="r.rule.id" type="button" class="series-item" :class="{ active: r.rule.id === current.rule.id }" @click="router.push(`/rules/${r.rule.id}`)"><strong>{{ r.rule.seriesName }}</strong><span><small>v{{ r.current?.versionNo ?? r.versions[0]?.versionNo }}</small><small :class="{ adopted: r.current }">{{ r.current ? '已采用' : '待确认' }}</small></span></button></aside>
      <section class="rule-document card" :aria-busy="versionLoading">
        <header class="document-head"><div class="document-title"><h2>{{ current.rule.seriesName }}</h2><select v-model="versionId" class="version-select" aria-label="规则版本"><option v-for="v in current.versions" :key="v.id" :value="v.id">v{{ v.versionNo }}{{ v.status === 'ADOPTED' ? ' · 已采用' : v.status === 'DRAFT' ? ' · 草案' : '' }}</option></select></div><div class="row"><button v-if="version?.status === 'DRAFT'" type="button" class="btn soft sm" @click="adopt"><VIcon name="check" :size="14" />确认采用</button><button type="button" class="btn ghost sm" :disabled="!version || versionLoading" @click="openSkill"><VIcon name="file" :size="14" />SKILL.md</button><button type="button" class="btn sm" :disabled="!dirty || saving || versionLoading" @click="save">{{ saving ? '保存中…' : '保存修改' }}</button><button type="button" class="btn primary sm" :disabled="versionLoading || version?.status !== 'ADOPTED'" @click="router.push({ path: '/workbench/new', query: { creator: String(current.rule.creatorId) } })">用于创作<VIcon name="arrow-right" :size="14" /></button></div></header>
          <div class="document-meta"><template v-if="version"><span>{{ version.sampleCount }} 条样本</span><span>{{ body?.confidence === 'STABLE' ? '稳定规律' : '初步规律' }}</span><span>{{ dateOnly(version.createdAt) }}</span><span v-if="version.isDev" class="tag dev">开发模拟</span><span v-if="dirty" class="tag warn">有未保存的修改</span></template><span v-else>正在读取规则…</span></div>
          <ContentTransition :view-key="version?.id ?? 'loading'" :pending="versionLoading && !version" fill class="document-motion">
            <div v-if="versionError" class="empty"><p>{{ versionError }}</p><button type="button" class="btn" @click="loadVersion(versionId)">重新加载</button></div>
          <div v-else-if="!version || !body" class="document-loading skeleton" />
          <div v-else class="document-content"><div class="rule-sections"><section v-for="([key, label], i) in SECTIONS" :key="key" class="rule-section"><div class="section-heading"><span class="section-number">{{ String(i + 1).padStart(2, '0') }}</span><h3>{{ label }}</h3><button type="button" class="link-btn" :aria-label="`${editingKey === key ? '完成编辑' : '编辑'}${label}`" @click="editingKey = editingKey === key ? null : key"><VIcon :name="editingKey === key ? 'check' : 'edit'" :size="14" />{{ editingKey === key ? '完成' : '编辑' }}</button></div><textarea v-if="editingKey === key" v-model="body[key] as string" class="input" :aria-label="label" rows="5" @input="dirty = true" /><ul v-else><li v-for="(line, j) in lines(body[key] as string | null)" :key="j">{{ line }}</li><li v-if="!lines(body[key] as string | null).length" class="muted">暂无内容</li></ul></section></div>
            <section class="sample-section"><div class="sample-heading"><div><h3>参考样本</h3><p class="muted">{{ samples.length }} 条已分析视频，为规则提供依据。</p></div><button type="button" class="btn sm" @click="pickerOpen = true"><VIcon name="plus" :size="14" />管理样本</button></div><div class="sample-list"><div v-for="r in sampleRefs" :key="r.analysisId" class="sample-card"><span class="sample-cover"><img v-if="r.video?.coverUrl" :src="r.video.coverUrl" alt="" loading="lazy" /><small v-if="r.video?.durationMs">{{ duration(r.video.durationMs) }}</small></span><div class="grow"><strong>{{ r.video?.title ?? `分析 #${r.analysisId}` }}</strong><small class="muted">{{ r.video ? dateOnly(r.video.publishedAt) : '参考视频已移除' }}</small></div><button type="button" class="btn icon sm" :aria-label="`移除样本 ${r.video?.title ?? r.analysisId}`" @click="removeSample(r.analysisId)"><VIcon name="close" :size="14" /></button></div></div></section>
          </div>
          </ContentTransition>
      </section>
    </div>
    </ContentTransition>
    <ModalDialog :open="pickerOpen" title="管理参考样本" :width="660" @close="pickerOpen = false"><p class="muted">已选择 {{ samples.length }} 条样本。修改后保存规则，生成新版本。</p><button v-for="r in sampleRefs" :key="r.analysisId" type="button" class="sample-option selected" @click="removeSample(r.analysisId)"><span class="sample-cover"><img v-if="r.video?.coverUrl" :src="r.video.coverUrl" alt="" /></span><span class="grow">{{ r.video?.title ?? `分析 #${r.analysisId}` }}</span><VIcon name="check-circle" :size="19" /></button><button v-for="p in pickable" :key="p.analysis.id" type="button" class="sample-option" @click="addSample(p.analysis.id)"><span class="sample-cover"><img v-if="p.video?.coverUrl" :src="p.video.coverUrl" alt="" /></span><span class="grow">{{ p.video?.title ?? `分析 #${p.analysis.id}` }}</span><VIcon name="plus" :size="19" /></button><p v-if="!pickable.length" class="muted">没有更多可加入的已分析视频。</p><template #footer><button type="button" class="btn primary" @click="pickerOpen = false">完成选择</button></template></ModalDialog>
    <ModalDialog :open="skillOpen" title="规则 Skill（SKILL.md）" :width="720" @close="skillOpen = false"><p class="muted skill-note">{{ version?.status === 'DRAFT' ? '草案确认采用后，创作对话才会加载这份 Skill。' : '项目选用该版本时，创作对话会把这份文本作为 Skill 加载。' }}<template v-if="dirty">当前有未保存的修改，保存后生成新版本。</template></p><div v-if="skillError" class="empty"><p>{{ skillError }}</p><button type="button" class="btn" @click="openSkill">重新加载</button></div><div v-else-if="!skill" class="skill-loading skeleton" aria-label="正在读取 SKILL.md" /><pre v-else class="skill-source" tabindex="0" :aria-label="`${skill.name} 的 SKILL.md`">{{ skill.source }}</pre><template #footer><button type="button" class="btn" :disabled="!skill" @click="copySkill">复制</button><button type="button" class="btn primary" :disabled="!skill" @click="exportSkill"><VIcon name="download" :size="15" />导出 SKILL.md</button></template></ModalDialog>
  </div>
</template>

<style scoped>
.rules-page { display: flex; flex-direction: column; min-height: 0; overflow: hidden; padding-bottom: 18px; scrollbar-gutter: auto; }
.creator-strip { display: flex; flex: none; gap: 10px; overflow-x: auto; padding: 2px 1px 16px; }
.creator-strip button { display: flex; align-items: center; gap: 10px; flex: none; padding: 9px 13px; border: 1px solid var(--border); border-radius: 11px; background: var(--surface); }
.creator-strip button.active { background: var(--primary-soft); border-color: var(--primary); color: var(--primary-text); }
.creator-name { max-width: 180px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; font-size: 13px; font-weight: 600; }
.creator-strip small { color: var(--muted); font-size: 11px; }
.rules-loading { height: 320px; flex: none; }
.rules-intro { min-height: 0; overflow: auto; }
.intro-card { display: flex; align-items: center; justify-content: space-between; gap: 28px; padding: 40px 44px; background: var(--surface); box-shadow: none; }
.intro-copy { max-width: 580px; min-width: 0; }
.intro-label { display: inline-flex; align-items: center; gap: 7px; color: var(--primary-text); font-size: 12px; }
.intro-copy h2 { margin: 18px 0 12px; font-size: 25px; font-weight: 600; line-height: 1.55; text-wrap: balance; overflow-wrap: anywhere; }
.intro-copy p { color: var(--muted); font-size: 14px; line-height: 1.9; max-width: 490px; margin: 0; }
.intro-actions { display: flex; flex-wrap: wrap; gap: 12px; margin-top: 26px; }
.rule-art { width: 228px; min-width: 180px; height: 240px; position: relative; display: grid; place-items: center; flex: none; }
.art-sheet { width: 174px; height: 220px; padding: 20px; background: var(--surface); border: 1px solid var(--border); border-radius: 16px; transform: rotate(5deg); box-shadow: 0 12px 30px #00000017; }
.art-stamp { display: grid; place-items: center; width: 43px; height: 43px; border-radius: 11px; background: var(--primary-soft); color: var(--primary-text); margin-bottom: 18px; }
.art-sheet>i { display: block; height: 5px; width: 100%; border-radius: 3px; background: var(--surface-muted); margin-bottom: 8px; }
.art-sheet>i:nth-of-type(2) { width: 78%; }
.art-sheet>i:nth-of-type(3) { width: 58%; margin-bottom: 18px; }
.art-check { display: flex; align-items: center; gap: 7px; font-size: 11px; line-height: 1.9; color: var(--primary-text); }
.art-spark { position: absolute; top: 6px; right: 0; color: var(--primary-text); }
.guide-steps { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 24px; padding: 28px 4px; }
.guide-steps article { display: flex; align-items: flex-start; gap: 14px; }
.step-icon { width: 42px; height: 42px; border-radius: 12px; background: var(--primary-soft); color: var(--primary-text); display: grid; place-items: center; flex: none; }
.guide-steps small { font-size: 10px; color: var(--muted); }
.guide-steps h3 { font-size: 14px; font-weight: 600; margin: 2px 0 8px; }
.guide-steps p { color: var(--muted); font-size: 12px; line-height: 1.8; margin: 0; }
.rules-workspace { flex: 1; min-height: 0; min-width: 0; display: grid; grid-template-columns: 200px minmax(0, 1fr); gap: 16px; }
.series { overflow: auto; box-shadow: none; padding: 14px 10px; }
.series-heading { display: flex; align-items: center; justify-content: space-between; gap: 8px; padding: 0 5px 10px; font-size: 12px; color: var(--muted); }
.series-item { display: flex; flex-direction: column; gap: 10px; width: 100%; border: 0; background: transparent; text-align: left; padding: 13px 12px; border-radius: 9px; margin-bottom: 4px; }
.series-item.active { background: var(--primary-soft); color: var(--primary-text); }
.series-item strong { font-size: 13px; line-height: 1.6; overflow-wrap: anywhere; }
.series-item>span { display: flex; align-items: center; justify-content: space-between; font-size: 11px; color: var(--muted); }
.adopted { color: var(--primary-text); }
.rule-document { display: flex; flex-direction: column; min-height: 0; box-shadow: none; overflow: hidden; }
.document-loading { flex: 1; min-height: 0; margin: 20px; }
.document-head { flex: none; display: flex; flex-wrap: wrap; justify-content: space-between; align-items: center; gap: 12px; padding: 20px 24px 12px; }
.document-title { display: flex; flex-wrap: wrap; align-items: center; gap: 12px; min-width: 0; }
.document-title h2 { font-size: 20px; margin: 0; line-height: 1.5; overflow-wrap: anywhere; }
.version-select { border: 1px solid var(--border); border-radius: 7px; background: var(--surface-soft); height: 30px; padding: 0 7px; font-size: 12px; }
.document-meta { min-height: 36px; display: flex; align-items: center; flex-wrap: wrap; gap: 14px; padding: 0 24px 18px; font-size: 12px; color: var(--muted); border-bottom: 1px solid var(--border); }
.document-content { flex: 1; min-height: 0; overflow: auto; overscroll-behavior: contain; padding: 4px 24px 24px; }
.rule-section { padding: 21px 0; border-bottom: 1px solid var(--border); }
.section-heading { display: flex; align-items: center; gap: 10px; margin-bottom: 12px; }
.section-number { color: var(--muted); font-size: 12px; font-variant-numeric: tabular-nums; }
.section-heading h3 { flex: 1; margin: 0; font-size: 15px; font-weight: 600; }
.section-heading button { font-size: 12px; }
.rule-section ul { margin: 0; padding-left: 22px; color: var(--text-2); font-size: 13px; line-height: 1.95; }
.rule-section li { margin-bottom: 4px; overflow-wrap: anywhere; }
.sample-section { padding-top: 24px; }
.sample-heading { display: flex; align-items: center; justify-content: space-between; gap: 12px; margin-bottom: 16px; }
.sample-heading h3 { margin: 0; font-size: 15px; }
.sample-heading p { margin: 6px 0 0; font-size: 12px; }
.sample-list { display: grid; grid-template-columns: repeat(auto-fit, minmax(245px, 1fr)); gap: 10px; }
.sample-card { display: flex; align-items: center; gap: 10px; border: 1px solid var(--border); padding: 9px; border-radius: 9px; min-width: 0; }
.sample-card strong { display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; font-size: 12px; line-height: 1.6; font-weight: 500; }
.sample-card .grow>small { display: block; margin-top: 6px; font-size: 11px; }
.sample-cover { position: relative; display: block; width: 72px; height: 50px; flex: none; background: var(--bg-mint); border-radius: 6px; overflow: hidden; }
.sample-cover img { width: 100%; height: 100%; object-fit: cover; }
.sample-cover>small { position: absolute; bottom: 3px; right: 3px; padding: 0 3px; background: #0008; color: white; border-radius: 3px; font-size: 10px; }
.sample-option { display: flex; align-items: center; gap: 12px; width: 100%; padding: 10px 4px; border: 0; border-bottom: 1px solid var(--border); background: transparent; text-align: left; font-size: 13px; }
.sample-option.selected { color: var(--primary-text); }
.skill-note { margin: 0 0 12px; font-size: 12px; line-height: 1.8; }
.skill-loading { height: 280px; }
.skill-source { margin: 0; max-height: 52vh; overflow: auto; padding: 14px 16px; border: 1px solid var(--border); border-radius: 9px; background: var(--surface-soft); font-size: 12px; line-height: 1.75; white-space: pre-wrap; overflow-wrap: anywhere; }
@media (max-width: 1200px) { .intro-card { padding: 30px; gap: 20px; }
.rule-art { width: 180px; transform: scale(.9); }
.guide-steps { gap: 18px; }
.rules-workspace { grid-template-columns: 175px minmax(0, 1fr); }
.document-head, .document-meta { padding-left: 18px; padding-right: 18px; }
.document-content { padding-left: 18px; padding-right: 18px; } }
@media (max-width: 1000px) { .rule-art { display: none; }
.guide-steps { grid-template-columns: 1fr; gap: 20px; }
.rules-workspace { grid-template-columns: 1fr; }
.series { display: flex; gap: 6px; overflow-x: auto; padding: 8px; }
.series-heading { flex: none; padding: 0 5px; }
.series-item { flex: none; width: 160px; margin: 0; }
.rules-workspace { grid-template-rows: auto minmax(0, 1fr); } }
</style>
