<script setup lang="ts">
import ContentTransition from "@/components/common/ContentTransition.vue";
import PageHeader from "@/components/common/PageHeader.vue";
import { computed, onBeforeUnmount, onMounted, ref } from "vue";
import { useFrames } from "@/composables/useFrames";
import { useRoute, useRouter } from "vue-router";
import UserAvatar from "@/components/common/UserAvatar.vue";
import VIcon from "@/components/common/VIcon.vue";
import { canvasApi, referenceApi } from "@/api/modules";
import { errorMessage } from "@/api/http";
import { useLibrary } from "@/stores/library";
import { useToast } from "@/stores/toast";
import type { AnalysisReport, AnalysisRow, ReferenceVideo, TaskRow } from "@/types/content";
import { dateOnly, duration } from "@/utils/format";

/** UI-13：分析报告。事实／评论／推断分别标注，时间轴与证据、缺失范围可见；修正保存为新版本，不覆盖原依据。 */
const route = useRoute();
const router = useRouter();
const library = useLibrary();
const toast = useToast();
const id = computed(() => Number(route.params.videoId));
const video = ref<ReferenceVideo | null>(null);
const versions = ref<AnalysisRow[]>([]);
const task = ref<TaskRow | null>(null);
const row = ref<AnalysisRow | null>(null);
const report = ref<AnalysisReport | null>(null);
const transcriptionNote = computed(() => report.value?.transcription?.note
  || (report.value?.transcript?.length ? "已取得语音转写文字。" : "本版报告未提供口播转写文字，请结合覆盖说明查看实际分析范围。"));
const tab = ref<"overview" | "copy" | "shots" | "audio" | "comments">("overview");
const editing = ref(false);
const editSummary = ref("");
const editTemplate = ref("");
const marked = ref<Set<number>>(new Set());
let timer: ReturnType<typeof setTimeout> | null = null;

async function load(versionId?: number): Promise<void> {
  video.value = await referenceApi.get(id.value);
  const list = await referenceApi.analyses(id.value);
  versions.value = list.versions;
  task.value = list.latestTask;
  const target = versionId ?? list.versions[0]?.id;
  if (target) {
    const d = await referenceApi.analysis(target);
    row.value = d.row;
    report.value = d.report;
  }
  if (task.value && ["RUNNING", "QUEUED"].includes(task.value.status)) timer = setTimeout(() => void load(), 2500);
}
onMounted(() => void load().catch((e) => toast.error(errorMessage(e))));
onBeforeUnmount(() => { if (timer) clearTimeout(timer); });

/** 证据指向的时刻：“frame-N”对应第 N 个镜头起点，或文本中的 mm:ss。 */
function evidenceSec(evidence: string | null | undefined): number | null {
  if (!evidence) return null;
  const frame = /frame-(\d+)/i.exec(evidence);
  if (frame) return report.value?.shots?.[Number(frame[1]) - 1]?.startSec ?? null;
  const t = /(\d{1,2}):(\d{2})/.exec(evidence);
  return t ? Number(t[1]) * 60 + Number(t[2]) : null;
}
const frameTimes = computed(() => {
  const times = (report.value?.shots ?? []).map((sh) => (sh.startSec ?? 0) + 0.2);
  for (const f of report.value?.findings ?? []) {
    const sec = evidenceSec(f.evidence);
    if (sec !== null) times.push(sec + 0.2);
  }
  return [...new Set(times.map((t) => Math.round(t * 1000) / 1000))].slice(0, 40);
});
const frames = useFrames(computed(() => (video.value?.mediaUrl ? id.value : null)), frameTimes);
const byBasis = (basis: string) => (report.value?.findings ?? []).filter((f) => f.basis === basis);
const BASIS: Record<string, [string, string]> = { OBSERVED: ["观察事实", "ok"], COMMENT: ["评论反馈", "info"], INFERRED: ["推断", "infer"] };

/** 打开元素画布：沿用该视频最近的复刻项目，没有就新建（不调用模型、不扣积分）。 */
async function openCanvas(): Promise<void> {
  try {
    const { projectId } = await canvasApi.open(id.value);
    void router.push(`/workbench/${projectId}/canvas`);
  } catch (e) {
    toast.error(errorMessage(e));
  }
}

async function saveEdit(): Promise<void> {
  if (!row.value || !report.value) return;
  try {
    const d = await referenceApi.editAnalysis(row.value.id, row.value.contentType, editSummary.value, { ...report.value, template: editTemplate.value });
    toast.success(`已保存为分析版本 v${d.row.versionNo}`);
    editing.value = false;
    await load(d.row.id);
  } catch (e) {
    toast.error(errorMessage(e));
  }
}
function startEdit(): void {
  editSummary.value = row.value?.summary ?? "";
  editTemplate.value = report.value?.template ?? "";
  editing.value = true;
}
function toggleMark(i: number): void {
  const next = new Set(marked.value);
  if (next.has(i)) next.delete(i);
  else next.add(i);
  marked.value = next;
}
</script>

<template>
  <div class="page">
    <PageHeader title="视频分析报告" :description="video ? `${video.title.slice(0, 40)} · 分析版本 ${row ? `v${row.versionNo}` : '—'}` : '查看参考视频的内容结构与分析结果。'">
      <button type="button" class="btn primary" @click="router.push({ path: '/workbench/new', query: { reference: String(id), ...(video?.creatorId ? { creator: String(video.creatorId) } : {}) } })"><VIcon name="play-fill" :size="15" />用于创作</button>
      <button type="button" class="btn soft" :disabled="!row" @click="openCanvas"><VIcon name="layers" :size="16" />元素画布</button>
      <button type="button" class="btn" :disabled="!row" @click="startEdit"><VIcon name="edit" :size="16" />编辑分析</button>
      <button type="button" class="btn" :disabled="!video?.creatorId" @click="router.push(`/creators/${video?.creatorId}?tab=rules`)"><VIcon name="plus" :size="16" />加入规则</button>
    </PageHeader>
    <nav class="crumbs" aria-label="位置"><RouterLink to="/creators">博主库</RouterLink><span class="faint">/</span><RouterLink to="/references">参考视频</RouterLink><span class="faint">/</span><strong>视频分析报告</strong><span v-if="row?.isDev" class="tag dev">开发模拟</span><span v-if="row?.editedByUser" class="tag gray">用户修正</span></nav>
    <div v-if="task && ['RUNNING', 'QUEUED'].includes(task.status)" class="banner info"><VIcon name="clock" />分析进行中，完成后自动刷新；你可以离开页面。</div>
    <div v-else-if="task?.status === 'FAILED'" class="banner warn"><VIcon name="alert" />最近一次分析未完成：{{ task.errorMessage }}（已消耗的 token 按实际计费，未用预占已释放）</div>
    <div v-if="!row && !(task && ['RUNNING', 'QUEUED'].includes(task.status))" class="empty card">该视频尚无分析版本。<button type="button" class="btn primary" @click="router.push(`/references/${id}`)">返回视频详情发起分析</button></div>
    <template v-if="video && row && report">
      <section class="meta card content-reveal">
        <div class="row"><UserAvatar :src="library.creator(video.creatorId)?.avatarUrl" :name="video.sourceAuthorName ?? '?'" :size="70" />
          <div><strong>{{ video.sourceAuthorName ?? "作者未知" }}</strong><div class="muted">抖音 · {{ dateOnly(video.publishedAt) }} 发布</div></div></div>
        <div class="row sep"><span class="mini"><img v-if="video.coverUrl" :src="video.coverUrl" alt="" /></span>
          <div><small class="muted">来源视频</small><div>{{ video.title.slice(0, 18) }}</div><small class="muted">{{ duration(video.durationMs) }}</small></div></div>
        <div class="sep cov"><small class="muted">覆盖内容</small><div>{{ report.coverage }}</div></div>
      </section>
      <div class="cols content-reveal">
        <section class="card left">
          <video v-if="video.mediaUrl" :src="video.mediaUrl" controls class="player" />
          <div v-else class="player ph"><img v-if="video.coverUrl" :src="video.coverUrl" alt="" /></div>
          <h3>关键片段与标记</h3>
          <div v-if="!report.shots?.length" class="muted">未取得镜头时间轴</div>
          <div v-for="(s, i) in report.shots ?? []" :key="i" class="seg">
            <span class="no">{{ i + 1 }}</span>
            <span v-if="video?.mediaUrl" class="fr"><img v-if="frames.at((s.startSec ?? 0) + 0.2)" :src="frames.at((s.startSec ?? 0) + 0.2)!" alt="" />
              <small>{{ duration(((s.endSec ?? 0) - (s.startSec ?? 0)) * 1000) }}</small></span>
            <div class="grow"><small class="muted">{{ duration((s.startSec ?? 0) * 1000) }} – {{ duration((s.endSec ?? 0) * 1000) }}</small>
              <div class="t">{{ s.subject || s.framing || `片段 ${i + 1}` }}</div><small class="muted">{{ [s.framing, s.action, s.scene].filter(Boolean).join(" · ") || "未描述" }}</small></div>
            <button type="button" class="ck" :class="{ on: marked.has(i) }" role="checkbox" :aria-checked="marked.has(i)" :aria-label="`标记片段 ${i + 1}`" @click="toggleMark(i)">
              <VIcon v-if="marked.has(i)" name="check" :size="14" :stroke="3" /></button>
          </div>
        </section>
        <section class="card right">
          <div class="tabs" role="tablist">
            <button v-for="t in ([['overview', '总览'], ['copy', '文案'], ['shots', '镜头'], ['audio', '声音'], ['comments', '评论需求']] as const)" :key="t[0]" type="button" role="tab"
                    :aria-selected="tab === t[0]" :class="{ on: tab === t[0] }" @click="tab = t[0]">{{ t[1] }}</button>
          </div>
          <ContentTransition :view-key="`${row.id}:${tab}:${editing}`">
            <template v-if="editing">
            <label class="lbl">摘要</label><textarea v-model="editSummary" class="input" rows="4" />
            <label class="lbl">可复用模板</label><textarea v-model="editTemplate" class="input" rows="5" />
            <div class="row"><button type="button" class="btn primary" @click="saveEdit">保存为新版本</button><button type="button" class="btn" @click="editing = false">取消</button></div>
          </template>
          <template v-else-if="tab === 'overview'">
            <div class="block"><VIcon name="file" /><strong>内容结构</strong><p>{{ row.summary }}</p></div>
            <div class="block"><VIcon name="sparkle" /><strong>开头吸引方式</strong><p>{{ report.structure?.hook ?? "未分析" }}</p></div>
            <div class="block"><VIcon name="image" /><strong>推进与卖点</strong><p>{{ [report.structure?.progression, report.structure?.sellingPoints].filter(Boolean).join("；") || "未分析" }}</p></div>
            <div class="block"><VIcon name="message" /><strong>结尾互动</strong><p>{{ report.structure?.ending ?? "未分析" }}</p></div>
            <div v-if="report.template" class="block"><VIcon name="layers" /><strong>可复用模板</strong><p>{{ report.template }}</p></div>
          </template>
          <template v-else-if="tab === 'copy'">
            <div class="note" :class="{ warn: report.transcription?.available === false }"><VIcon name="info" />{{ transcriptionNote }}</div>
            <small class="muted">原发布文案（来源：发布文案）</small>
            <p class="prose">{{ video.description || "（无发布文案）" }}</p>
            <div v-for="(t, i) in report.transcript ?? []" :key="i" class="tl"><span class="time">{{ t.startSec == null ? '未提供时间戳' : duration(t.startSec * 1000) }}</span>{{ t.text }} <small class="muted">{{ t.source }}</small></div>
          </template>
          <template v-else-if="tab === 'shots'">
            <table class="table"><thead><tr><th>时间</th><th>景别</th><th>主体</th><th>动作</th><th>转场</th></tr></thead>
              <tbody><tr v-for="(s, i) in report.shots ?? []" :key="i"><td>{{ duration((s.startSec ?? 0) * 1000) }}–{{ duration((s.endSec ?? 0) * 1000) }}</td><td>{{ s.framing ?? "—" }}</td><td>{{ s.subject ?? "—" }}</td><td>{{ s.action ?? "—" }}</td><td>{{ s.transition ?? "—" }}</td></tr></tbody></table>
          </template>
          <template v-else-if="tab === 'audio'"><div class="note"><VIcon name="info" />口播转写：{{ transcriptionNote }}</div><div class="note warn"><VIcon name="alert" />音乐、音效、环境声和真实语气尚未接入音频解释工具，标为未分析；口播文字可在“文案”中查看。</div></template>
          <template v-else>
            <div v-if="!byBasis('COMMENT').length" class="note warn"><VIcon name="alert" />未获取完整评论，相关结论仅覆盖已取得范围；本版分析未引用评论。</div>
            <div v-for="(f, i) in byBasis('COMMENT')" :key="i" class="block"><strong>{{ f.claim }}</strong><p>{{ f.evidence }}</p></div>
          </template>
          </ContentTransition>
          <h3 class="ev">证据引用</h3>
          <div class="findings">
            <div v-for="(f, i) in report.findings ?? []" :key="i" class="finding card">
              <span v-if="evidenceSec(f.evidence) !== null && frames.at(evidenceSec(f.evidence)! + 0.2)" class="ef">
                <img :src="frames.at(evidenceSec(f.evidence)! + 0.2)!" alt="" /><small>{{ duration(evidenceSec(f.evidence)! * 1000) }}</small></span>
              <div class="grow"><span class="badge" :class="BASIS[f.basis]?.[1]">{{ BASIS[f.basis]?.[0] ?? f.basis }}</span>
                <p>{{ f.claim }}</p><small class="muted">依据：{{ f.evidence ?? "未提供" }}</small></div>
            </div>
          </div>
          <div v-if="report.uncertainties?.length" class="note warn"><VIcon name="info" />不确定项：{{ report.uncertainties.join("；") }}</div>
          <div class="versions muted">版本：<button v-for="v in versions" :key="v.id" type="button" class="chip" :class="{ active: v.id === row.id }" @click="load(v.id)">v{{ v.versionNo }}</button></div>
        </section>
      </div>
    </template>
  </div>
</template>

<style scoped>
.crumbs { display: flex; flex-wrap: wrap; gap: 10px; align-items: center; font-size: 13px; margin-bottom: 16px; }
.crumbs a { color: var(--text-2); }
.banner { display: flex; align-items: center; gap: 8px; padding: 10px 14px; border-radius: 10px; margin-bottom: 12px; }
.banner.info { background: var(--info-soft); color: var(--info); }
.banner.warn { background: var(--warning-soft); color: var(--warning); }
.card { box-shadow: none; }
.meta { display: grid; grid-template-columns: 360px 340px 1fr; padding: 14px 18px; gap: 18px; margin-bottom: 14px; }
.sep { border-left: 1px solid var(--border); padding-left: 18px; }
.mini { width: 94px; height: 64px; border-radius: 8px; overflow: hidden; background: var(--surface-muted); }
.mini img { width: 100%; height: 100%; object-fit: cover; }
.cov div { margin-top: 6px; color: var(--text-2); font-size: 14px; }
.cols { display: grid; grid-template-columns: 490px 1fr; gap: 14px; align-items: start; }
.left, .right { padding: 14px 16px; }
.player { width: 100%; aspect-ratio: 16 / 9; border-radius: 10px; background: #111; display: block; object-fit: contain; }
.player.ph img { width: 100%; height: 100%; object-fit: cover; border-radius: 10px; }
h3 { font-size: 17px; margin: 16px 0 8px; }
.seg { display: flex; align-items: center; gap: 12px; padding: 10px 0; border-bottom: 1px solid var(--border); }
.fr { position: relative; width: 104px; height: 64px; border-radius: 8px; overflow: hidden; background: #202020; flex: none; }
.fr img { width: 100%; height: 100%; object-fit: cover; }
.fr small { position: absolute; right: 4px; bottom: 4px; background: rgba(0, 0, 0, .55); color: #fff; font-size: 11px; padding: 0 5px; border-radius: 4px; }
.no { width: 26px; height: 26px; border-radius: 50%; border: 1px solid var(--border-strong); display: grid; place-items: center; font-size: 13px; flex: none; }
.t { font-weight: 600; }
.ck { width: 22px; height: 22px; border-radius: 5px; border: 1.6px solid var(--border-strong); background: var(--surface); color: #fff; display: grid; place-items: center; padding: 0; }
.ck.on { background: var(--primary); border-color: var(--primary); color: var(--on-primary); }
.tabs { display: flex; gap: 6px; border-bottom: 1px solid var(--border); margin-bottom: 14px; }
.tabs button { height: 44px; padding: 0 26px; border: 0; background: none; font-size: 16px; border-bottom: 3px solid transparent; }
.tabs button.on { color: var(--primary-text); border-bottom-color: var(--primary); font-weight: 700; }
.block { display: grid; grid-template-columns: 26px 150px 1fr; gap: 10px; align-items: start; padding: 16px; border: 1px solid var(--border); border-radius: 12px; margin-bottom: 10px; }
.block p { margin: 0; line-height: 1.7; color: var(--text-2); }
.prose { line-height: 1.8; color: var(--text-2); white-space: pre-wrap; }
.tl { padding: 6px 0; display: flex; gap: 10px; }
.time { color: var(--primary-text); font-weight: 600; }
.note { display: flex; align-items: center; gap: 8px; padding: 10px 14px; border-radius: 10px; margin: 8px 0; font-size: 14px; }
.note.warn { background: var(--warning-soft); color: var(--warning); }
.table { width: 100%; border-collapse: collapse; font-size: 14px; }
.table th, .table td { text-align: left; padding: 9px 6px; border-bottom: 1px solid var(--border); }
.ev { border-left: 3px solid var(--primary); padding-left: 10px; }
.findings { display: grid; grid-template-columns: 1fr 1fr; gap: 12px; }
.finding { padding: 14px; display: flex; gap: 12px; align-items: flex-start; }
.ef { position: relative; width: 96px; height: 72px; border-radius: 8px; overflow: hidden; flex: none; background: #202020; }
.ef img { width: 100%; height: 100%; object-fit: cover; }
.ef small { position: absolute; right: 4px; bottom: 4px; background: rgba(0, 0, 0, .55); color: #fff; font-size: 11px; padding: 0 5px; border-radius: 4px; }
.finding p { margin: 8px 0 6px; font-weight: 500; }
.badge { display: inline-block; padding: 2px 10px; border-radius: 6px; font-size: 12.5px; font-weight: 600; }
.badge.ok { background: var(--primary-soft); color: var(--primary-text); }
.badge.info { background: var(--info-soft); color: var(--info); }
.badge.infer { background: var(--violet-soft); color: var(--violet); }
.lbl { font-weight: 600; display: block; margin: 8px 0 6px; }
.versions { display: flex; gap: 6px; align-items: center; margin-top: 14px; font-size: 13px; }
</style>
