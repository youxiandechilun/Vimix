<script setup lang="ts">
import ContentTransition from "@/components/common/ContentTransition.vue";
import PageHeader from "@/components/common/PageHeader.vue";
import { computed, onBeforeUnmount, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import VIcon from "@/components/common/VIcon.vue";
import ConfirmGenerateDialog from "@/components/workbench/ConfirmGenerateDialog.vue";
import PlanShotPreview from "@/components/workbench/PlanShotPreview.vue";
import ShotExecutionEditor from "@/components/workbench/ShotExecutionEditor.vue";
import AudioTimingRepairNote from "@/components/workbench/AudioTimingRepairNote.vue";
import { readVideoExecution } from "@/utils/video-execution";
import { workbenchApi } from "@/api/modules";
import { errorMessage, getToken, newKey } from "@/api/http";
import { useShortfall } from "@/composables/useShortfall";
import { usePlanEditorMedia } from "@/composables/use-plan-editor-media";
import { useLibrary } from "@/stores/library";
import { useSession } from "@/stores/session";
import { useToast } from "@/stores/toast";
import { useUi } from "@/stores/ui";
import type { PlanDetail, Shot, VideoAspectRatio, VideoExecution } from "@/types/content";
import { generationMethods, planTime, planTimeline } from "@/utils/plan-timeline";
import { generationGuardText } from "@/utils/generation-guard";

/** UI-06：用户主动打开的文案与分镜编辑；直接编辑保存为新版本，已确认版本只读，返回原会话保留上下文。 */
interface ShotDraft { durationMs: number; visual: string; copyText: string; subtitle: string; audioNote: string;
  generationMethod: Shot["generationMethod"]; prompt: string; sourceRange: string | null; assetIds: number[]; firstFrameAssetId: number | null; shotId: number | null; execution: VideoExecution | null }
const route = useRoute();
const router = useRouter();
const library = useLibrary();
const session = useSession();
const toast = useToast();
const ui = useUi();
const handleShortfall = useShortfall();
const projectId = computed(() => Number(route.params.projectId));
const detail = ref<PlanDetail | null>(null);
const loading = ref(false);
const loadError = ref("");
const tab = ref<"script" | "shots">("shots");
const current = ref(0);
const script = ref("");
const voicePlan = ref("");
const subtitlePlan = ref("");
const changeNotes = ref("");
const aspectRatio = ref<VideoAspectRatio>("9:16");
const shots = ref<ShotDraft[]>([]);
const dirty = ref(false);
const saving = ref(false);
const confirmOpen = ref(false);
const redoShotId = ref<number | null>(null);
const project = computed(() => library.projects.find((p) => p.id === projectId.value));
const creatorName = computed(() => library.creator(project.value?.creatorId)?.nickname ?? "未选博主");
const editingNewVersion = ref(false);
const readonly = computed(() => detail.value?.plan.status !== "DRAFT" && !editingNewVersion.value);
const shot = computed(() => shots.value[current.value]);
const timeline = computed(() => planTimeline(shots.value));
const totalDurationMs = computed(() => timeline.value.at(-1)?.endMs ?? 0);
const METHODS = generationMethods;
const media = usePlanEditorMedia(detail, computed(() => session.profile?.id ?? null));
const previews = computed(() => shots.value.map(item => media.media(item.shotId, item.assetIds, item.firstFrameAssetId)));
const scope = computed(() => `${session.profile?.id ?? ""}:${route.fullPath}`);
let version = 0;
let active = true;
let controller: AbortController | null = null;
function currentRequest() {
  const expected = version;
  const token = getToken();
  return () => active && expected === version && token === getToken();
}

async function load(): Promise<void> {
  version++;
  controller?.abort();
  controller = new AbortController();
  const signal = controller.signal;
  const current = currentRequest();
  const id = projectId.value;
  detail.value = null;
  editingNewVersion.value = false;
  shots.value = [];
  loading.value = true;
  loadError.value = "";
  dirty.value = false;
  confirmOpen.value = false;
  redoShotId.value = null;
  try {
    let planId = Number(route.query.plan ?? 0);
    if (!planId) planId = (await workbenchApi.get(id, signal)).latestPlan?.id ?? 0;
    if (!current() || !planId) return;
    const d = await workbenchApi.plan(planId, signal);
    if (current() && d.plan.projectId === id) { applyDetail(d); editingNewVersion.value = route.query.edit === "new" && d.plan.status !== "DRAFT"; }
  } catch (cause) { if (current()) loadError.value = errorMessage(cause); }
  finally { if (current()) loading.value = false; }
}
function applyDetail(d: PlanDetail): void {
  editingNewVersion.value = false;
  detail.value = d;
  script.value = d.plan.scriptText;
  voicePlan.value = d.plan.voicePlan ?? "";
  subtitlePlan.value = d.plan.subtitlePlan ?? "";
  changeNotes.value = d.plan.changeNotes ?? "";
  aspectRatio.value = d.plan.aspectRatio === "16:9" ? "16:9" : "9:16";
  shots.value = d.shots.map((s) => ({ durationMs: s.durationMs, visual: s.visual, copyText: s.copyText ?? "", subtitle: s.subtitle ?? "",
    audioNote: s.audioNote ?? "", generationMethod: s.generationMethod, prompt: s.prompt, sourceRange: s.sourceRange,
    assetIds: d.shotAssets[String(s.id)] ?? [], firstFrameAssetId: d.firstFrameAssets?.[String(s.id)] ?? null,
    shotId: s.id, execution: readVideoExecution(s.executionJson) }));
  current.value = Math.min(current.value, Math.max(0, shots.value.length - 1));
  const requestedShot = shots.value.findIndex(item => item.shotId === Number(route.query.shot));
  if (requestedShot >= 0) current.value = requestedShot;
  else { const requestedNo = Number(route.query.shotNo); if (Number.isSafeInteger(requestedNo) && requestedNo > 0 && requestedNo <= shots.value.length) current.value = requestedNo - 1; }
  dirty.value = false;
}
watch(scope, () => {
  ask.value = "";
  if (/^\/workbench\/\d+\/plan$/.test(route.path)) void load();
  else { version++; controller?.abort(); }
}, { immediate: false, flush: "sync" });
const unregister = ui.registerGuard(() => dirty.value);
onBeforeUnmount(() => { active = false; version++; controller?.abort(); unregister(); });

function touch(): void { if (!readonly.value) dirty.value = true; }
function copyChanged(): void {
  if (shot.value?.execution?.speech.length === 1) shot.value.execution.speech[0]!.text = shot.value.copyText;
  touch();
}

const ask = ref("");
const asking = ref(false);
void load();
async function sendAsk(): Promise<void> {
  if (!ask.value.trim() || asking.value) return;
  const currentPage = currentRequest();
  const id = projectId.value;
  const submitted = ask.value;
  asking.value = true;
  try {
    await workbenchApi.send(id, { text: `【镜头 ${current.value + 1}】${submitted.trim()}`, clientMessageId: newKey(),
      textModelId: null, reasoningEffort: null, maxPoints: 20, audioIntent: "ARRANGE", audioAssetIds: [] });
    if (!currentPage()) return;
    if (ask.value === submitted) ask.value = "";
    void router.push(`/workbench/${id}`);
  } catch (e) {
    if (currentPage() && !handleShortfall(e, route.fullPath)) toast.error(errorMessage(e));
  } finally {
    asking.value = false;
  }
}
function addShot(): void {
  if (shots.value.length >= 120) return;
  shots.value.push({ durationMs: 3000, visual: "", copyText: "", subtitle: "", audioNote: "", generationMethod: "TEXT_TO_VIDEO",
    prompt: "", sourceRange: null, assetIds: [], firstFrameAssetId: null, shotId: null, execution: null });
  current.value = shots.value.length - 1;
  touch();
}
function removeShot(i: number): void {
  if (shots.value.length <= 1) return;
  shots.value.splice(i, 1);
  current.value = Math.max(0, i - 1);
  touch();
}

async function save(): Promise<boolean> {
  if (!detail.value || saving.value || readonly.value) return false;
  if (!shots.value.length || shots.value.length > 120 || shots.value.some(item => !Number.isFinite(item.durationMs) || item.durationMs < 1000 || item.durationMs > 60000)) {
    toast.error("方案须包含 1–120 段，每段时长为 1–60 秒；实际生成还需符合所选模型上限"); return false;
  }
  saving.value = true;
  const currentPage = currentRequest();
  try {
    const saved = await workbenchApi.editPlan(detail.value.plan.id, { title: detail.value.plan.title, topic: detail.value.plan.topic,
      scriptText: script.value, voicePlan: voicePlan.value, subtitlePlan: subtitlePlan.value, keepNotes: detail.value.plan.keepNotes,
      changeNotes: changeNotes.value, aspectRatio: aspectRatio.value, shots: shots.value.map(({ shotId: _id, ...s }) => s) });
    if (!currentPage()) return false;
    applyDetail(saved);
    toast.success(`已保存为方案 v${saved.plan.versionNo}`);
    await router.replace({ query: { plan: String(saved.plan.id) } });
    return true;
  } catch (e) {
    if (currentPage()) toast.error(errorMessage(e));
    return false;
  } finally {
    saving.value = false;
  }
}

async function confirm(): Promise<void> {
  const currentPage=currentRequest();
  await media.reload();
  if (!currentPage()) return;
  if (media.pendingTask.value) { toast.error(generationGuardText(media.pendingTask.value)); return; }
  if (media.failed.value) { toast.error("任务与预览状态尚未完整读取，请刷新后再生成"); return; }
  if (dirty.value && !(await save())) return;
  confirmOpen.value = true;
}

function generated(): void {
  confirmOpen.value = false;
  redoShotId.value = null;
  void router.push(`/workbench/${projectId.value}`);
}
</script>

<template>
  <div class="editor">
    <PageHeader title="文案与分镜" description="逐段核对画面与声音，保存为新版本；确认费用后才开始生成。">
      <button type="button" class="btn" @click="router.push(`/workbench/${projectId}`)"><VIcon name="arrow-left" :size="16" />返回对话</button>
      <button v-if="detail && readonly" type="button" class="btn" @click="editingNewVersion = true">编辑为新版本</button>
      <button v-if="!readonly" type="button" class="btn" :disabled="!dirty || saving" @click="save">{{ editingNewVersion ? '保存为新版本' : '保存修改' }}</button>
      <button v-if="media.pendingTask.value" type="button" class="btn primary" @click="router.push(`/workbench/${projectId}?task=${media.pendingTask.value.id}`)"><VIcon name="play-fill" :size="15" />查看原任务与结果</button>
      <button v-else-if="!readonly" type="button" class="btn primary" :disabled="saving || media.loading.value" @click="confirm"><VIcon name="play-fill" :size="15" />生成完整视频</button>
    </PageHeader>
    <div class="crumbs plan-context"><VIcon name="panel" class="muted" :size="16" /><strong>{{ creatorName }}</strong><span class="slash">/</span><strong>{{ project?.title ?? '创作' }}</strong><span v-if="detail" class="status"><i :class="{ ok: detail.plan.status === 'CONFIRMED' && !editingNewVersion }" />{{ editingNewVersion ? '新版本编辑' : detail.plan.status === 'CONFIRMED' ? '已确认' : dirty ? '未保存' : '草稿' }} · v{{ detail.plan.versionNo }}</span></div>
    <p v-if="editingNewVersion" class="new-version-note">保存后形成新方案版本，原任务继续保留已确认的输入和结果。</p>
    <AudioTimingRepairNote v-if="media.repairTask.value" :repair="media.repairTask.value.audioTimingRepair" />
    <div v-if="loading" class="empty" role="status">正在读取创作方案…</div>
    <div v-else-if="loadError" class="empty"><p>{{ loadError }}</p><button type="button" class="btn" @click="load">重试读取方案</button></div>
    <div v-else-if="!detail" class="empty">还没有方案。回到对话让 Agent 准备，或描述你的拍摄想法。</div>
    <template v-else>
      <div class="plan-toolbar"><div class="plan-format">
        <label for="plan-aspect-ratio">视频画幅</label>
        <select id="plan-aspect-ratio" v-model="aspectRatio" class="input" :disabled="readonly || saving" @change="touch"><option value="9:16">竖屏 9:16</option><option value="16:9">横屏 16:9</option></select>
        <span class="muted">{{ shots.length }} 段 · 总时长 {{ planTime(totalDurationMs) }}</span>
      </div>
      <div class="tabs" role="tablist">
        <button type="button" role="tab" :aria-selected="tab === 'script'" :class="{ on: tab === 'script' }" @click="tab = 'script'">文案</button>
        <button type="button" role="tab" :aria-selected="tab === 'shots'" :class="{ on: tab === 'shots' }" @click="tab = 'shots'">分镜</button>
      </div></div>
      <div v-if="readonly" class="ro"><VIcon name="info" :size="16" />该版本已确认或已被替代，只读；如需修改，请在对话中说明，系统会形成新版本。</div>
      <ContentTransition :view-key="`${detail.plan.id}:${tab}`" fill class="editor-content">
        <div v-if="tab === 'script'" class="script card">
        <textarea v-model="script" class="input" rows="14" :readonly="readonly" aria-label="口播文案" @input="touch" />
        <div class="muted small">{{ script.length }} 字 · 修改文案后，关联镜头的字幕与配音会标记为需要更新</div>
      </div>
      <div v-else class="cols">
        <section class="list card" aria-label="分段时间轴">
          <div class="list-head"><strong>分段时间轴</strong><button type="button" class="icon" :disabled="media.loading.value" aria-label="刷新分镜预览" title="刷新已生成结果与参考素材" @click="media.reload"><VIcon name="refresh" :size="15" /></button></div>
          <p v-if="media.failed.value" class="preview-warning">部分预览未能读取，可点击上方刷新重试。</p>
          <div class="shot-list">
          <button v-for="(s, i) in shots" :key="s.shotId ?? `new-${i}`" type="button" class="shot" :class="{ on: i === current }" :aria-current="i === current ? 'step' : undefined" :aria-label="`编辑镜头 ${i + 1}`" @click="current = i">
            <PlanShotPreview :media="previews[i]!" compact />
            <span class="shot-copy"><span class="shot-time">{{ String(i + 1).padStart(2, '0') }} <span>{{ planTime(timeline[i]!.startMs) }} – {{ planTime(timeline[i]!.endMs) }}</span></span>
              <strong class="shot-title" :title="s.visual">{{ s.visual.split(/[，。：；]/)[0] || "未描述镜头" }}</strong>
              <span class="shot-origin">{{ previews[i]!.label }}</span>
              <span v-if="detail.shots.find(item => item.id === s.shotId)?.needsUpdate" class="shot-update">内容已修改</span></span>
          </button>
          </div>
          <button v-if="!readonly" type="button" class="btn add" :disabled="shots.length >= 120" @click="addShot"><VIcon name="plus" />新增镜头</button>
        </section>
        <div class="editing-area">
        <section v-if="shot" class="detail card" aria-label="镜头内容编辑">
          <ContentTransition :view-key="current">
            <div class="detail-head"><div class="detail-heading"><span class="eyebrow">镜头 {{ current + 1 }} / {{ shots.length }} · {{ planTime(timeline[current]!.startMs) }} – {{ planTime(timeline[current]!.endMs) }}</span><h2>{{ shot.visual.split(/[，。：；]/)[0] || "未描述镜头" }}</h2></div>
            <button type="button" class="icon" aria-label="上一个镜头" :disabled="current === 0" @click="current--"><VIcon name="chevron-left" /></button>
            <button type="button" class="icon" aria-label="下一个镜头" :disabled="current === shots.length - 1" @click="current++"><VIcon name="chevron-right" /></button></div>
          <PlanShotPreview :media="previews[current]!" />
          <label class="lbl"><VIcon name="image" />画面与动作</label>
          <textarea v-model="shot.visual" class="input" rows="3" :readonly="readonly" maxlength="1000" aria-label="本段画面与动作" @input="touch" />
          <label class="lbl"><VIcon name="text" />本段口播／文案</label>
          <textarea v-model="shot.copyText" class="input" rows="2" :readonly="readonly" maxlength="1000" aria-label="本段口播文案" @input="copyChanged" />
          <label class="lbl"><VIcon name="text" />本段字幕</label>
          <textarea v-model="shot.subtitle" class="input" rows="2" :readonly="readonly" maxlength="500" aria-label="本段字幕" placeholder="填写实际展示的字幕文字；无需字幕时留空" @input="touch" />
          <label class="lbl"><VIcon name="sparkle" />提示词</label>
          <textarea v-model="shot.prompt" class="input" rows="3" :readonly="readonly" maxlength="4000" aria-label="本段生成提示词" @input="touch" />
          <div class="row2">
            <div class="field"><label>生成方式</label>
              <select v-model="shot.generationMethod" class="input" :disabled="readonly" aria-label="本段生成方式" @change="touch"><option v-for="[v, l] in METHODS" :key="v" :value="v">{{ l }}</option></select></div>
            <div class="field"><label>时长（秒）</label>
              <input class="input" type="number" min="1" max="60" step="0.1" aria-label="本段时长（秒）" :value="shot.durationMs / 1000" :readonly="readonly"
                     @input="shot.durationMs = Math.round(Number(($event.target as HTMLInputElement).value) * 1000); touch()" /></div>
          </div>
          <label class="lbl"><VIcon name="folder" />使用素材</label>
          <div class="muted small">{{ shot.assetIds.length ? `本镜引用 ${shot.assetIds.length} 个素材，用于生成参考；引用素材不代表已生成本镜画面。` : "未绑定参考素材；确认费用后按方案生成。" }}</div>
          <ShotExecutionEditor v-model="shot.execution" v-model:copy="shot.copyText" :duration-ms="shot.durationMs" :readonly="readonly" @update:model-value="touch" />
          <div class="shot-actions">
            <button v-if="!readonly" type="button" class="btn danger sm" :disabled="shots.length <= 1" @click="removeShot(current)"><VIcon name="trash" :size="15" />删除镜头</button>
            <button v-if="detail.plan.status === 'CONFIRMED' && shot.shotId && !media.pendingTask.value" type="button" class="btn sm" @click="redoShotId = shot.shotId; confirmOpen = true">
              <VIcon name="refresh" :size="15" />重做本镜头图片</button>
          </div>
          </ContentTransition>
        </section>
        <section class="aside" aria-label="声音字幕与修改说明">
          <div class="card box"><h3><VIcon name="volume" />声音与字幕</h3>
            <label class="lbl2">全片配音安排</label><textarea v-model="voicePlan" class="input" rows="5" :readonly="readonly" aria-label="全片配音安排" @input="touch" />
            <label class="lbl2">全片字幕样式</label><textarea v-model="subtitlePlan" class="input" rows="3" :readonly="readonly" aria-label="全片字幕样式" @input="touch" />
            <label class="lbl2">镜头 {{ current + 1 }} 的声音</label><textarea v-if="shot" v-model="shot.audioNote" class="input" rows="4" :readonly="readonly" aria-label="本镜声音" @input="touch" /></div>
          <div class="card box"><h3><VIcon name="file" />关联修改说明</h3>
            <textarea v-model="changeNotes" class="input" rows="5" maxlength="300" :readonly="readonly" aria-label="关联修改说明" @input="touch" />
            <div class="muted small right">{{ changeNotes.length }} 字</div></div>
        </section>
        </div>
      </div>
      </ContentTransition>
    </template>
    <div v-if="detail" class="ask">
      <div class="ask-field"><label for="shot-change-request">对话修改 · 镜头 {{ current + 1 }}</label><textarea id="shot-change-request" v-model="ask" class="text" rows="2" placeholder="描述想调整的画面、口播或节奏…" aria-label="镜头修改意见"
                @keydown.enter.exact.prevent="sendAsk" />
      </div>
      <button type="button" class="send" :disabled="!ask.trim() || asking" aria-label="发送到对话" @click="sendAsk"><VIcon name="send" :size="20" /></button>
    </div>
    <ConfirmGenerateDialog :open="confirmOpen" :plan-id="detail?.plan.id ?? null" :shot-id="redoShotId" :stage="redoShotId ? 'IMAGES' : 'SMART'" @close="confirmOpen = false; redoShotId = null" @confirmed="generated" />
  </div>
</template>

<style scoped>
.new-version-note { margin: 0 24px 12px; padding: 10px 12px; border: 1px solid var(--border); border-radius: 8px; color: var(--muted); font-size: 12px; line-height: 1.6; }
.editor { height: 100%; min-height: 0; min-width: 0; overflow: hidden; display: flex; flex-direction: column; padding: 0 20px 12px; container: plan-editor / inline-size; }
.editor :deep(.page-header) { margin-bottom: 12px; gap: 12px; }.editor :deep(.page-title) { font-size: 24px; line-height: 30px; }.editor :deep(.page-description) { font-size: 12px; margin-top: 4px; }
.crumbs { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; font-size: 12px; flex: none; min-width: 0; }
.plan-context { margin-bottom: 10px; }.plan-context strong { font-weight: 500; max-width: 38%; overflow: hidden; white-space: nowrap; text-overflow: ellipsis; }
.plan-toolbar { display: flex; justify-content: space-between; align-items: center; gap: 12px; flex: none; padding-bottom: 10px; margin-bottom: 10px; border-bottom: 1px solid var(--border); }
.plan-format { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; font-size: 12px; }.plan-format select { width: 134px; min-height: 34px; padding-block: 5px; }
.slash { color: var(--faint); }
.status { display: inline-flex; align-items: center; gap: 6px; font-size: 12px; color: var(--text-2); margin-left: auto; }
.status i { width: 7px; height: 7px; border-radius: 50%; background: var(--warning); }
.status i.ok { background: var(--accent); }
.tabs { display: flex; gap: 3px; flex: none; padding: 3px; background: var(--surface-soft); border-radius: 8px; }
.tabs button { height: 30px; border: 0; border-radius: 6px; background: none; color: var(--muted); font-size: 13px; padding: 0 14px; }
.tabs button.on { color: var(--text); background: var(--surface); box-shadow: 0 1px 3px #0000000d; font-weight: 500; }
.ro { display: flex; align-items: center; gap: 6px; flex: none; padding: 0 0 10px; color: var(--muted); font-size: 12px; }
.editor-content { overflow: hidden; }.script { flex: 1; min-height: 0; padding: 18px; overflow: auto; }.script textarea { min-height: 260px; }
.cols { flex: 1; min-height: 0; min-width: 0; display: grid; grid-template-columns: minmax(210px, 270px) minmax(0, 1fr); gap: 12px; overflow: hidden; }
.editing-area { min-width: 0; min-height: 0; display: grid; grid-template-columns: minmax(0, 1fr) minmax(230px, .52fr); gap: 12px; overflow: hidden; }
.card { box-shadow: none; }
.list { min-width: 0; min-height: 0; padding: 10px; display: flex; flex-direction: column; gap: 8px; overflow: hidden; }
.list-head { display: flex; justify-content: space-between; gap: 8px; align-items: center; flex: none; font-size: 13px; padding: 0 2px; }.list-head strong { font-weight: 600; }
.shot-list { min-height: 0; overflow-y: auto; overflow-x: hidden; overscroll-behavior: contain; scrollbar-gutter: stable; display: flex; flex-direction: column; gap: 6px; }
.shot { min-width: 0; display: flex; align-items: center; gap: 9px; padding: 9px 7px; border-radius: 8px; border: 1px solid transparent; background: none; text-align: left; }
.shot:hover { background: var(--surface-soft); }
.shot.on { border-color: var(--border-strong); background: var(--surface-soft); }
.shot-copy { flex: 1; min-width: 0; display: flex; flex-direction: column; gap: 4px; }.shot-title { display: -webkit-box; -webkit-box-orient: vertical; -webkit-line-clamp: 2; overflow: hidden; overflow-wrap: anywhere; font-size: 12px; font-weight: 500; line-height: 1.5; }
.shot-time { font-size: 11px; color: var(--text-2); font-variant-numeric: tabular-nums; display: flex; gap: 6px; flex-wrap: wrap; }.shot-time span { white-space: nowrap; }.shot-origin, .shot-update { font-size: 10px; line-height: 1.4; color: var(--muted); }.shot-update { color: var(--warning); }
.preview-warning { margin: 0; font-size: 11px; color: var(--muted); line-height: 1.5; }
.ask { flex: none; min-width: 0; display: flex; align-items: flex-end; gap: 12px; margin-top: 10px; padding: 10px 12px; border: 1px solid var(--border); border-radius: 14px; background: var(--surface); }
.ask-field { flex: 1; min-width: 0; }.ask-field label { display: block; margin-bottom: 4px; color: var(--muted); font-size: 11px; }
.ask .text { display: block; width: 100%; min-width: 0; max-height: 88px; border: 0; outline: none; resize: none; font: inherit; font-size: 13px; line-height: 1.5; color: var(--text); background: transparent; }
.ask .send { width: 36px; height: 36px; flex: none; border-radius: 50%; border: 0; background: var(--primary); color: var(--on-primary); display: grid; place-items: center; }
.ask .send:disabled { background: var(--primary-disabled); color: var(--on-primary-disabled); cursor: not-allowed; }
.add { flex: none; min-height: 32px; font-size: 12px; }
.detail { min-width: 0; min-height: 0; padding: 16px; overflow-y: auto; overflow-x: hidden; overscroll-behavior: contain; scrollbar-gutter: stable; }
.detail-head { display: flex; align-items: center; gap: 8px; padding-bottom: 12px; margin-bottom: 12px; border-bottom: 1px solid var(--border); }.detail-heading { min-width: 0; flex: 1; }.eyebrow { font-size: 11px; color: var(--muted); font-variant-numeric: tabular-nums; }.detail-heading h2 { font-size: 16px; font-weight: 600; line-height: 1.5; margin: 4px 0 0; overflow-wrap: anywhere; }
.icon { width: 28px; height: 28px; flex: none; border-radius: 7px; border: 1px solid var(--border); background: var(--surface); display: grid; place-items: center; }.icon:disabled { opacity: .45; }
.lbl { display: flex; align-items: center; gap: 7px; font-size: 13px; font-weight: 500; margin: 16px 0 6px; }
.editor textarea.input { width: 100%; min-width: 0; line-height: 1.7; font-size: 13px; resize: vertical; }.editor .input { max-width: 100%; }.row2 { display: grid; grid-template-columns: minmax(0, 1fr) minmax(0, .6fr); gap: 12px; margin-top: 14px; }.field { min-width: 0; }.field label { font-size: 12px; }
.shot-actions { display: flex; gap: 10px; flex-wrap: wrap; margin-top: 16px; padding-top: 12px; border-top: 1px solid var(--border); }
.aside { min-width: 0; min-height: 0; display: flex; flex-direction: column; gap: 12px; overflow-y: auto; overflow-x: hidden; overscroll-behavior: contain; scrollbar-gutter: stable; }
.box { flex: none; min-width: 0; padding: 14px; display: flex; flex-direction: column; gap: 6px; }
.box h3 { display: flex; align-items: center; gap: 7px; margin: 0 0 6px; font-size: 14px; font-weight: 600; }
.lbl2 { font-size: 12px; color: var(--text-2); font-weight: 500; margin-top: 8px; }
.small { font-size: 12px; line-height: 1.6; }
.right { text-align: right; }
@container plan-editor (max-width: 1120px) { .cols { grid-template-columns: minmax(190px, 230px) minmax(0, 1fr); }.editing-area { display: block; overflow-y: auto; overscroll-behavior: contain; scrollbar-gutter: stable; }.detail, .aside { overflow: visible; }.aside { margin-top: 12px; }.editor :deep(.page-description) { max-width: 400px; } }
@container plan-editor (max-width: 640px) { .cols { display: flex; flex-direction: column; }.list { flex: none; max-height: 188px; }.shot-list { flex: 0 0 84px; flex-direction: row; overflow-x: auto; overflow-y: hidden; }.shot { flex: 0 0 230px; padding-block: 6px; }.shot-time { flex-wrap: nowrap; }.shot-title { -webkit-line-clamp: 1; }.shot-update { display: none; }.list-head { padding: 0; }.add { align-self: flex-start; padding: 3px 9px; min-height: 25px; }.editing-area { flex: 1; }.detail :deep(.preview-surface) { height: 116px; }.plan-toolbar { flex-wrap: wrap; gap: 6px; }.plan-format { flex: 1; }.plan-format > label { display: none; }.plan-format select { width: 118px; }.row2 { grid-template-columns: minmax(0, 1fr); }.editor :deep(.page-description) { display: none; }.editor :deep(.page-header) { gap: 8px; }.editor :deep(.page-actions) { gap: 6px; }.editor :deep(.page-actions .btn) { font-size: 12px; padding-inline: 9px; min-height: 32px; }.ro { font-size: 11px; } }
@container plan-editor (max-width: 480px) { .editor :deep(.page-header) { flex-wrap: wrap; }.editor :deep(.page-heading) { flex: 1 1 100%; }.editor :deep(.page-title) { font-size: 20px; line-height: 26px; }.editor :deep(.page-actions) { justify-content: flex-start; } }
@media (max-height: 650px) { .editor :deep(.page-description) { display: none; }.editor :deep(.page-header) { margin-bottom: 8px; }.plan-context { margin-bottom: 7px; }.ask { padding-block: 7px; }.ask .text { max-height: 40px; } }
</style>
