<script setup lang="ts">
import ContentTransition from "@/components/common/ContentTransition.vue";
import FrameThumbnail from "@/components/common/FrameThumbnail.vue";
import PageHeader from "@/components/common/PageHeader.vue";
import { computed, onScopeDispose, ref, watch } from "vue";
import { useFrames } from "@/composables/useFrames";
import { useRoute, useRouter } from "vue-router";
import UserAvatar from "@/components/common/UserAvatar.vue";
import VIcon from "@/components/common/VIcon.vue";
import AnalysisDeleteDialog from "@/components/creators/AnalysisDeleteDialog.vue";
import { useAnalysisDeletion } from "@/components/creators/use-analysis-deletion";
import { canvasApi, referenceApi } from "@/api/modules";
import { errorMessage } from "@/api/http";
import { useLibrary } from "@/stores/library";
import { useToast } from "@/stores/toast";
import { useSession } from "@/stores/session";
import { dateOnly, duration } from "@/utils/format";
import { useAnalysisReport } from "./use-analysis-report";
import AnalysisShots from "./AnalysisShots.vue";
import { analysisShotRows, findingEvidenceTime } from "./analysis-presentation";
import ReferenceRuleAction from "@/components/workbench/ReferenceRuleAction.vue";
import TaskRecoveryAction from "@/components/common/TaskRecoveryAction.vue";
import { interruptedTask, interruptionTitle } from "@/utils/task-interruption";

/** UI-13：分析报告。事实／评论／推断分别标注，时间轴与证据、缺失范围可见；修正保存为新版本，不覆盖原依据。 */
const route = useRoute();
const router = useRouter();
const library = useLibrary();
const toast = useToast();
const session = useSession();
const id = computed(() => Number(route.params.videoId));
const versionQuery = computed(() => route.query.version);
const identity = computed(() => session.profile?.id ?? null);
const { video, versions, task, row, report, loading, error, connectionMessage, load, loadLatest } = useAnalysisReport(id, versionQuery, identity);
const transcriptionNote = computed(() => report.value?.transcription?.note
  || (report.value?.transcript?.length ? "已取得语音转写文字。" : "本版报告未提供口播转写文字，请结合覆盖说明查看实际分析范围。"));
const tab = ref<"overview" | "copy" | "shots" | "audio" | "comments">("overview");
const editing = ref(false);
const analysisViewport = ref<HTMLElement | null>(null);
const player = ref<HTMLVideoElement | null>(null);
const shotRows = computed(() => analysisShotRows(report.value));
const describedShots = computed(() => shotRows.value.filter(item => item.described).length);
const editSummary = ref("");
const editTemplate = ref("");
const marked = ref<Set<number>>(new Set());
let deletionRefresh = 0;
watch([() => route.path, identity], () => { deletionRefresh++; }, { flush: "sync" });
onScopeDispose(() => { deletionRefresh++; });
const deletion = useAnalysisDeletion(computed(() => `${session.profile?.id}:${route.fullPath}`), () => {
  toast.success("已删除分析版本");
  editing.value = false;
  marked.value = new Set();
  void afterDelete();
});
async function afterDelete(): Promise<void> {
  const current = ++deletionRefresh;
  const currentPath = route.path;
  const currentAccount = identity.value;
  let expectedRoute = route.fullPath;
  const active = () => current === deletionRefresh && route.path === currentPath && identity.value === currentAccount;
  const query = { ...route.query };
  delete query.version;
  try {
    const destination = { path: currentPath, query };
    const destinationRoute = router.resolve(destination).fullPath;
    await router.replace(destination);
    if (!active() || route.fullPath !== destinationRoute) return;
    expectedRoute = destinationRoute;
    await Promise.all([loadLatest(), library.refresh()]);
  } catch (cause) {
    if (active() && route.fullPath === expectedRoute) toast.error(`报告已删除，刷新失败：${errorMessage(cause)}`);
  }
}
function deleteCurrent(): void {
  if (row.value && video.value) deletion.open({ videoId: id.value, title: video.value.title,
    version: { id: row.value.id, number: row.value.versionNo } });
}
watch([id, versionQuery, identity], () => { editing.value = false; marked.value = new Set(); });
watch([tab, editing, () => row.value?.id], () => {
  if (analysisViewport.value) analysisViewport.value.scrollTop = 0;
}, { flush: "post" });

const evidenceSec = (evidence: string | null | undefined): number | null => findingEvidenceTime(report.value, evidence);
const frameTimes = computed(() => {
  const times = shotRows.value.flatMap(item => item.previewAt === null ? [] : [item.previewAt]);
  for (const f of report.value?.findings ?? []) {
    const sec = evidenceSec(f.evidence);
    if (sec !== null) times.push(sec);
  }
  return times;
});
const frames = useFrames(computed(() => (video.value?.mediaUrl ? id.value : null)), frameTimes);
const byBasis = (basis: string) => (report.value?.findings ?? []).filter((f) => f.basis === basis);
const BASIS: Record<string, [string, string]> = { OBSERVED: ["观察事实", "ok"], COMMENT: ["评论反馈", "info"], INFERRED: ["推断", "infer"] };
function seek(seconds: number): void {
  if (!player.value || !Number.isFinite(seconds) || seconds < 0) return;
  player.value.currentTime = seconds;
}

/** 打开元素画布：沿用该视频最近的复刻项目，没有就新建（不调用模型、不扣积分）。 */
async function openCanvas(): Promise<void> {
  try {
    const { projectId } = await canvasApi.open(id.value);
    void router.push({ path: `/workbench/${projectId}/canvas`, query: { from: "analysis" } });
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
  <div class="page analysis-report-page">
    <PageHeader title="视频分析报告" :description="video ? `${video.title.slice(0, 40)} · 分析版本 ${row ? `v${row.versionNo}` : '—'}` : '查看参考视频的内容结构与分析结果。'">
      <button type="button" class="btn primary" @click="router.push({ path: '/workbench/new', query: { reference: String(id), ...(video?.creatorId ? { creator: String(video.creatorId) } : {}) } })"><VIcon name="play-fill" :size="15" />用于创作</button>
      <button type="button" class="btn soft" :disabled="!row" @click="openCanvas"><VIcon name="layers" :size="16" />元素画布</button>
      <button type="button" class="btn" :disabled="!row" @click="startEdit"><VIcon name="edit" :size="16" />编辑分析</button>
      <button type="button" class="btn" :disabled="!video || task?.status === 'RUNNING' || task?.status === 'QUEUED'" @click="router.push(`/references/${id}`)"><VIcon name="refresh" :size="15" />{{ shotRows.length && describedShots < shotRows.length ? '补全镜头分析' : '重新分析' }}</button>
      <button type="button" class="btn report-delete" :disabled="!row || loading || deletion.busy.value" @click="deleteCurrent"><VIcon name="trash" :size="16" />删除当前版本</button>
    </PageHeader>
    <nav class="crumbs" aria-label="位置"><RouterLink to="/creators">博主库</RouterLink><span class="faint">/</span><RouterLink to="/references">参考视频</RouterLink><span class="faint">/</span><strong>视频分析报告</strong><span v-if="row?.isDev" class="tag dev">开发模拟</span><span v-if="row?.editedByUser" class="tag gray">用户修正</span></nav>
    <ReferenceRuleAction v-if="row" class="report-rule-action" :video-id="id" :analysis-id="row.id" />
    <div v-if="error" class="banner warn" role="status"><VIcon name="alert" />{{ error }}<button type="button" class="link-btn" :disabled="loading" @click="load()">重新加载</button></div>
    <div v-else-if="loading && !row" class="banner info" role="status"><VIcon name="clock" />正在加载分析报告…</div>
    <p v-if="connectionMessage" class="muted" role="status">{{ connectionMessage }}</p>
    <div v-if="task && ['RUNNING', 'QUEUED'].includes(task.status)" class="banner info"><VIcon name="clock" />分析进行中，完成后自动刷新；你可以离开页面。</div>
    <div v-else-if="task?.status === 'FAILED'" class="banner" :class="interruptedTask(task) ? 'info' : 'warn'"><VIcon name="info" /><template v-if="interruptedTask(task)"><span>{{ interruptionTitle(task) }}</span><details><summary>查看中断原因</summary><p>{{ task.errorMessage }}</p></details></template><template v-else>最近一次分析未完成：{{ task.errorMessage }}</template></div>
    <TaskRecoveryAction v-if="task" :task-id="task.id" :status="task.status" @refreshed="load()" />
    <div v-if="!loading && !error && !connectionMessage && !row && !(task && ['RUNNING', 'QUEUED', 'UNKNOWN'].includes(task.status))" class="empty card">该视频尚无分析版本。<button type="button" class="btn primary" @click="router.push(`/references/${id}`)">返回视频详情发起分析</button></div>
    <template v-if="video && row && report">
      <section class="meta card content-reveal">
        <div class="row author"><UserAvatar :src="library.creator(video.creatorId)?.avatarUrl" :name="video.sourceAuthorName ?? '?'" :size="40" />
          <div><strong>{{ video.sourceAuthorName ?? "作者未知" }}</strong><div class="muted">抖音 · {{ dateOnly(video.publishedAt) }} 发布</div></div></div>
        <div class="row sep"><span class="mini"><img v-if="video.coverUrl" :src="video.coverUrl" alt="" /></span>
          <div><small class="muted">来源视频</small><div>{{ video.title.slice(0, 18) }}</div><small class="muted">{{ duration(video.durationMs) }}</small></div></div>
        <div class="sep cov"><small class="muted">覆盖内容</small><div class="coverage-scroll" tabindex="0" role="region" aria-label="分析覆盖内容">{{ report.coverage }}</div></div>
      </section>
      <div class="cols content-reveal">
        <section class="card left" aria-labelledby="report-segments-title">
          <div class="preview">
            <video v-if="video.mediaUrl" ref="player" :src="video.mediaUrl" controls class="player" />
            <div v-else class="player ph"><img v-if="video.coverUrl" :src="video.coverUrl" alt="" /></div>
          </div>
          <h3 id="report-segments-title">镜头索引 <small>{{ describedShots }} / {{ shotRows.length }} 已描述</small></h3>
          <div class="segments-scroll" tabindex="0" role="region" aria-label="关键片段列表">
          <div v-if="!report.shots?.length" class="muted">未取得镜头时间轴</div>
          <div v-for="item in shotRows" :key="item.index" class="seg">
            <span class="no">{{ item.index + 1 }}</span>
            <span v-if="video?.mediaUrl" class="fr"><FrameThumbnail :frame="frames.preview(item.previewAt)" :label="`镜头 ${item.index + 1} 预览`" />
              <small>{{ duration(((item.shot.endSec ?? 0) - (item.shot.startSec ?? 0)) * 1000) }}</small></span>
            <div class="grow"><button type="button" class="segment-time" :disabled="!video.mediaUrl || item.shot.startSec === null" @click="seek(item.shot.startSec ?? 0)">{{ duration((item.shot.startSec ?? 0) * 1000) }} – {{ duration((item.shot.endSec ?? 0) * 1000) }}</button>
              <div class="t">{{ item.shot.subject || item.shot.framing || `镜头 ${item.index + 1}` }}</div><small class="muted">{{ [item.shot.action, item.shot.scene].filter(Boolean).join(" · ") || (item.described ? '查看逐镜拆解' : '画面待补全') }}</small></div>
            <button type="button" class="ck" :class="{ on: marked.has(item.index) }" role="checkbox" :aria-checked="marked.has(item.index)" :aria-label="`标记片段 ${item.index + 1}`" @click="toggleMark(item.index)">
              <VIcon v-if="marked.has(item.index)" name="check" :size="14" :stroke="3" /></button>
          </div>
          </div>
        </section>
        <section class="card right">
          <div class="tabs" role="tablist">
            <button v-for="t in ([['overview', '总览'], ['copy', '文案'], ['shots', '镜头'], ['audio', '声音'], ['comments', '评论需求']] as const)" :key="t[0]" type="button" role="tab"
                    :aria-selected="tab === t[0]" :class="{ on: tab === t[0] }" @click="tab = t[0]">{{ t[1] }}</button>
          </div>
          <div ref="analysisViewport" class="analysis-scroll" tabindex="0" role="region" aria-label="分析内容与证据">
          <ContentTransition :view-key="`${row.id}:${tab}:${editing}`">
            <template v-if="editing">
            <label class="lbl">摘要</label><textarea v-model="editSummary" class="input" rows="4" />
            <label class="lbl">可复用模板</label><textarea v-model="editTemplate" class="input" rows="5" />
            <div class="row"><button type="button" class="btn primary" @click="saveEdit">保存为新版本</button><button type="button" class="btn" @click="editing = false">取消</button></div>
          </template>
          <template v-else-if="tab === 'overview'">
            <div class="report-measures"><span><strong>{{ describedShots }} / {{ shotRows.length }}</strong> 镜头已描述</span><span v-if="report.visualCoverage"><strong>{{ report.visualCoverage.sampledShots }} / {{ report.visualCoverage.totalShots }}</strong> 镜头已取证</span><span v-else>逐镜视觉取证范围未记录</span><span><strong>{{ byBasis('OBSERVED').length }}</strong> 观察结论 · <strong>{{ byBasis('INFERRED').length }}</strong> 推断 · <strong>{{ byBasis('COMMENT').length }}</strong> 评论依据</span></div>
            <div class="block"><VIcon name="file" /><strong>内容结构</strong><p>{{ row.summary }}</p></div>
            <div class="block"><VIcon name="sparkle" /><strong>开头钩子与兑现</strong><p>{{ report.structure?.hook ?? "未分析" }}</p></div>
            <div class="block"><VIcon name="image" /><strong>叙事推进与节奏</strong><p>{{ report.structure?.progression ?? "未分析" }}</p></div>
            <div class="block"><VIcon name="sparkle" /><strong>情绪动机与卖点</strong><p>{{ report.structure?.sellingPoints ?? "未分析" }}</p></div>
            <div class="block"><VIcon name="message" /><strong>结尾回收与互动</strong><p>{{ report.structure?.ending ?? "未分析" }}</p></div>
            <div v-if="report.template" class="block"><VIcon name="layers" /><strong>可复用模板</strong><p>{{ report.template }}</p></div>
          </template>
          <template v-else-if="tab === 'copy'">
            <div class="note" :class="{ warn: report.transcription?.available === false }"><VIcon name="info" />{{ transcriptionNote }}</div>
            <small class="muted">原发布文案（来源：发布文案）</small>
            <p class="prose">{{ video.description || "（无发布文案）" }}</p>
            <div v-for="(t, i) in report.transcript ?? []" :key="i" class="tl"><span class="time">{{ t.startSec == null ? '未提供时间戳' : duration(t.startSec * 1000) }}</span>{{ t.text }} <small class="muted">{{ t.source }}</small></div>
          </template>
          <template v-else-if="tab === 'shots'">
            <AnalysisShots :report="report" :preview="frames.preview" :playable="Boolean(video.mediaUrl)" @seek="seek" />
          </template>
          <template v-else-if="tab === 'audio'"><div class="note"><VIcon name="info" />口播转写：{{ transcriptionNote }}</div><div class="note warn"><VIcon name="alert" />音乐、音效、环境声和真实语气尚未接入音频解释工具，标为未分析；口播文字可在“文案”中查看。</div></template>
          <template v-else>
            <div v-if="!byBasis('COMMENT').length" class="note warn"><VIcon name="alert" />未获取完整评论，相关结论仅覆盖已取得范围；本版分析未引用评论。</div>
            <div v-for="(f, i) in byBasis('COMMENT')" :key="i" class="block comment-block"><strong>{{ f.claim }}</strong><p>{{ f.evidence }}</p></div>
          </template>
          </ContentTransition>
          <h3 class="ev">证据引用</h3>
          <div class="findings">
            <div v-for="(f, i) in report.findings ?? []" :key="i" class="finding card">
              <span v-if="video.mediaUrl && evidenceSec(f.evidence) !== null" class="ef">
                <FrameThumbnail :frame="frames.preview(evidenceSec(f.evidence))" label="证据封面" /><small>{{ duration(evidenceSec(f.evidence)! * 1000) }}</small></span>
              <div class="grow"><span class="badge" :class="BASIS[f.basis]?.[1]">{{ BASIS[f.basis]?.[0] ?? f.basis }}</span>
                <p>{{ f.claim }}</p><small class="muted">依据：{{ f.evidence ?? "未提供" }}</small></div>
            </div>
          </div>
          <div v-if="report.uncertainties?.length" class="note warn"><VIcon name="info" />不确定项：{{ report.uncertainties.join("；") }}</div>
          <div class="versions muted">版本：<button v-for="v in versions" :key="v.id" type="button" class="chip" :class="{ active: v.id === row.id }" @click="load(v.id)">v{{ v.versionNo }}</button></div>
          </div>
        </section>
      </div>
    </template>
    <AnalysisDeleteDialog :target="deletion.target.value" :busy="deletion.busy.value" :error="deletion.error.value" @close="deletion.close" @confirm="deletion.confirm" />
  </div>
</template>

<style scoped>
.analysis-report-page { min-height: 0; display: flex; flex-direction: column; overflow: hidden; padding-bottom: 20px; scrollbar-gutter: auto; }
.analysis-report-page > .page-header { margin-bottom: 12px; }
.report-delete { color: var(--muted); }
.report-delete:hover:not(:disabled) { color: var(--danger); border-color: var(--danger); }
.analysis-report-page :deep(.page-description) { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.crumbs { display: flex; flex: none; flex-wrap: wrap; gap: 10px; align-items: center; font-size: 13px; margin-bottom: 12px; }
.crumbs a { color: var(--text-2); }
.report-rule-action { flex: none; max-height: min(42vh, 330px); overflow: auto; margin-bottom: 12px; }
.banner { display: flex; flex: none; align-items: center; gap: 8px; padding: 10px 14px; border-radius: 10px; margin-bottom: 12px; max-height: 92px; overflow: auto; }
.banner.info { background: var(--info-soft); color: var(--info); }
.banner.warn { background: var(--warning-soft); color: var(--warning); }
.card { box-shadow: none; }
.meta { flex: none; display: grid; grid-template-columns: minmax(180px, .85fr) minmax(180px, .85fr) minmax(0, 1.3fr); align-items: center; padding: 10px 14px; gap: 14px; margin-bottom: 12px; min-width: 0; }
.meta > div, .meta .row > div { min-width: 0; }
.author > div { overflow-wrap: anywhere; }
.sep { border-left: 1px solid var(--border); padding-left: 14px; }
.mini { width: 66px; height: 44px; flex: none; border-radius: 6px; overflow: hidden; background: var(--surface-muted); }
.mini img { width: 100%; height: 100%; object-fit: cover; }
.coverage-scroll { max-height: 44px; overflow: auto; overscroll-behavior: contain; margin-top: 4px; color: var(--text-2); font-size: 13px; line-height: 22px; overflow-wrap: anywhere; }
.cols { flex: 1; min-height: 0; min-width: 0; display: grid; grid-template-columns: minmax(280px, .75fr) minmax(0, 1.25fr); gap: 14px; }
.left, .right { min-width: 0; min-height: 0; display: flex; flex-direction: column; overflow: hidden; }
.left { padding: 12px 12px 0; }
.right { padding: 0 14px; }
.preview { flex: none; min-height: 0; height: clamp(120px, 23vh, 240px); }
.player { width: 100%; height: 100%; border-radius: 10px; background: #111; display: block; object-fit: contain; }
.player.ph img { width: 100%; height: 100%; object-fit: cover; border-radius: 10px; }
h3 { flex: none; font-size: 17px; margin: 14px 0 8px; }
h3 > small { margin-left: 8px; color: var(--muted); font-size: 12px; font-weight: 400; }
.segments-scroll, .analysis-scroll { flex: 1; min-height: 0; min-width: 0; overflow: auto; overscroll-behavior: contain; scrollbar-gutter: stable; }
.segments-scroll { padding: 0 4px 12px 0; }
.analysis-scroll { padding: 14px 4px 14px 0; }
.segments-scroll:focus-visible, .analysis-scroll:focus-visible, .coverage-scroll:focus-visible { outline: 2px solid var(--primary); outline-offset: -2px; }
.seg { display: flex; align-items: center; gap: 12px; padding: 10px 0; border-bottom: 1px solid var(--border); }
.fr { position: relative; width: 104px; height: 64px; border-radius: 8px; overflow: hidden; background: #202020; flex: none; }
.fr img { width: 100%; height: 100%; object-fit: cover; }
.fr small { position: absolute; right: 4px; bottom: 4px; background: rgba(0, 0, 0, .55); color: #fff; font-size: 11px; padding: 0 5px; border-radius: 4px; }
.no { width: 26px; height: 26px; border-radius: 50%; border: 1px solid var(--border-strong); display: grid; place-items: center; font-size: 13px; flex: none; }
.t { font-weight: 600; }
.segment-time { display: block; padding: 0; border: 0; background: none; color: var(--muted); font-size: 12px; text-align: left; }
.segment-time:disabled { opacity: 1; cursor: default; }
.segment-time:not(:disabled):hover { color: var(--text); text-decoration: underline; }
.segment-time:focus-visible { outline: 2px solid var(--primary); outline-offset: 3px; }
.ck { flex: none; width: 22px; height: 22px; border-radius: 5px; border: 1.6px solid var(--border-strong); background: var(--surface); color: #fff; display: grid; place-items: center; padding: 0; }
.ck.on { background: var(--primary); border-color: var(--primary); color: var(--on-primary); }
.tabs { flex: none; display: flex; gap: 4px; overflow-x: auto; border-bottom: 1px solid var(--border); }
.tabs button { flex: 1 0 auto; height: 46px; padding: 0 12px; border: 0; background: none; font-size: 15px; border-bottom: 3px solid transparent; white-space: nowrap; }
.tabs button.on { color: var(--primary-text); border-bottom-color: var(--primary); font-weight: 700; }
.block { display: grid; grid-template-columns: 24px minmax(100px, 130px) minmax(0, 1fr); gap: 10px; align-items: start; padding: 14px; border: 1px solid var(--border); border-radius: 12px; margin-bottom: 10px; overflow-wrap: anywhere; }
.block p { margin: 0; line-height: 1.7; color: var(--text-2); }
.block p { white-space: pre-wrap; }
.report-measures { display: flex; flex-wrap: wrap; gap: 8px 18px; margin-bottom: 14px; padding-bottom: 12px; border-bottom: 1px solid var(--border); color: var(--muted); font-size: 12px; }
.report-measures strong { color: var(--text); font-weight: 600; }
.comment-block { display: block; }
.comment-block p { margin-top: 8px; }
.prose { line-height: 1.8; color: var(--text-2); white-space: pre-wrap; }
.tl { padding: 6px 0; display: flex; gap: 10px; }
.time { color: var(--primary-text); font-weight: 600; }
.note { display: flex; align-items: center; gap: 8px; padding: 10px 14px; border-radius: 10px; margin: 8px 0; font-size: 14px; }
.note.warn { background: var(--warning-soft); color: var(--warning); }
.table { width: 100%; border-collapse: collapse; font-size: 14px; }
.table th, .table td { text-align: left; padding: 9px 6px; border-bottom: 1px solid var(--border); }
.ev { border-left: 3px solid var(--primary); padding-left: 10px; }
.findings { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 12px; }
.finding { padding: 14px; display: flex; gap: 12px; align-items: flex-start; }
.ef { position: relative; width: 96px; height: 72px; border-radius: 8px; overflow: hidden; flex: none; background: #202020; }
.ef img { width: 100%; height: 100%; object-fit: cover; }
.ef small { position: absolute; right: 4px; bottom: 4px; background: rgba(0, 0, 0, .55); color: #fff; font-size: 11px; padding: 0 5px; border-radius: 4px; }
.finding p { margin: 8px 0 6px; font-weight: 500; }
.finding .grow { min-width: 0; overflow-wrap: anywhere; }
.badge { display: inline-block; padding: 2px 10px; border-radius: 6px; font-size: 12.5px; font-weight: 600; }
.badge.ok { background: var(--primary-soft); color: var(--primary-text); }
.badge.info { background: var(--info-soft); color: var(--info); }
.badge.infer { background: var(--violet-soft); color: var(--violet); }
.lbl { font-weight: 600; display: block; margin: 8px 0 6px; }
.versions { display: flex; flex-wrap: wrap; gap: 6px; align-items: center; margin-top: 14px; font-size: 13px; }
@media (max-width: 1450px) {
  .findings { grid-template-columns: minmax(0, 1fr); }
  .block { grid-template-columns: 24px minmax(0, 1fr); }
  .block > p { grid-column: 1 / -1; }
}
@media (max-width: 1100px) {
  .analysis-report-page { padding-right: 20px; padding-left: 20px; }
  .meta { grid-template-columns: minmax(140px, 1fr) minmax(140px, 1fr); gap: 10px; }
  .cov { grid-column: 1 / -1; border: 0; padding: 8px 0 0; border-top: 1px solid var(--border); }
  .coverage-scroll { max-height: 22px; }
  .cols { grid-template-columns: minmax(240px, .85fr) minmax(0, 1.15fr); }
  .fr { width: 84px; height: 54px; }
  .seg { gap: 8px; }
}
@media (max-width: 900px) {
  .cols { grid-template-columns: minmax(0, 1fr); grid-template-rows: minmax(0, 1fr) minmax(0, 1.2fr); gap: 10px; }
  .left { display: grid; grid-template-columns: minmax(120px, .7fr) minmax(0, 1.3fr); grid-template-rows: auto minmax(0, 1fr); column-gap: 12px; padding: 10px; }
  .preview { grid-row: 1 / -1; height: 100%; }
  .left h3 { margin: 0 0 6px; }
  .segments-scroll { padding-bottom: 0; }
}
@media (max-height: 800px) {
  .analysis-report-page > .page-header { margin-bottom: 8px; }
  .analysis-report-page :deep(.page-description) { margin-top: 2px; }
  .crumbs { margin-bottom: 8px; }
  .meta { margin-bottom: 10px; }
  .preview { height: 128px; }
}
</style>
