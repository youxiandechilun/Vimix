<script setup lang="ts">
import ContentTransition from "@/components/common/ContentTransition.vue";
import PageHeader from "@/components/common/PageHeader.vue";
import { computed, onBeforeUnmount, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import VIcon from "@/components/common/VIcon.vue";
import ConfirmGenerateDialog from "@/components/workbench/ConfirmGenerateDialog.vue";
import { assetApi, workbenchApi } from "@/api/modules";
import { errorMessage, newKey } from "@/api/http";
import { useShortfall } from "@/composables/useShortfall";
import { useLibrary } from "@/stores/library";
import { useToast } from "@/stores/toast";
import { useUi } from "@/stores/ui";
import type { PlanDetail, Shot, VideoAspectRatio } from "@/types/content";
import { generationMethods, planTime, planTimeline } from "@/utils/plan-timeline";

/** UI-06：用户主动打开的文案与分镜编辑；直接编辑保存为新版本，已确认版本只读，返回原会话保留上下文。 */
interface ShotDraft { durationMs: number; visual: string; copyText: string; subtitle: string; audioNote: string;
  generationMethod: Shot["generationMethod"]; prompt: string; sourceRange: string | null; assetIds: number[]; shotId: number | null }
const route = useRoute();
const router = useRouter();
const library = useLibrary();
const toast = useToast();
const ui = useUi();
const handleShortfall = useShortfall();
const projectId = computed(() => Number(route.params.projectId));
const detail = ref<PlanDetail | null>(null);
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
const readonly = computed(() => detail.value?.plan.status !== "DRAFT");
const shot = computed(() => shots.value[current.value]);
const timeline = computed(() => planTimeline(shots.value));
const totalDurationMs = computed(() => timeline.value.at(-1)?.endMs ?? 0);
const METHODS = generationMethods;

async function load(): Promise<void> {
  let planId = Number(route.query.plan ?? 0);
  if (!planId) planId = (await workbenchApi.get(projectId.value)).latestPlan?.id ?? 0;
  if (!planId) { detail.value = null; return; }
  const d = await workbenchApi.plan(planId);
  applyDetail(d);
}
function applyDetail(d: PlanDetail): void {
  detail.value = d;
  script.value = d.plan.scriptText;
  voicePlan.value = d.plan.voicePlan ?? "";
  subtitlePlan.value = d.plan.subtitlePlan ?? "";
  changeNotes.value = d.plan.changeNotes ?? "";
  aspectRatio.value = d.plan.aspectRatio === "16:9" ? "16:9" : "9:16";
  shots.value = d.shots.map((s) => ({ durationMs: s.durationMs, visual: s.visual, copyText: s.copyText ?? "", subtitle: s.subtitle ?? "",
    audioNote: s.audioNote ?? "", generationMethod: s.generationMethod, prompt: s.prompt, sourceRange: s.sourceRange,
    assetIds: d.shotAssets[String(s.id)] ?? [], shotId: s.id }));
  current.value = Math.min(current.value, Math.max(0, shots.value.length - 1));
  const requestedShot = shots.value.findIndex(item => item.shotId === Number(route.query.shot));
  if (requestedShot >= 0) current.value = requestedShot;
  dirty.value = false;
}
watch(() => route.fullPath, () => {
  if (/^\/workbench\/\d+\/plan$/.test(route.path)) void load().catch((e) => toast.error(errorMessage(e)));
}, { immediate: true });
const unregister = ui.registerGuard(() => dirty.value);
onBeforeUnmount(unregister);

function touch(): void { if (!readonly.value) dirty.value = true; }

// 镜头缩略图来自已绑定的素材；对话框把修改意见带上镜头编号发回原会话
const assetUrls = ref<Record<number, string>>({});
void assetApi.list("IMAGE", "", 1, 100).then((page) => {
  assetUrls.value = Object.fromEntries(page.list.filter((a) => a.url).map((a) => [a.id, a.url as string]));
}).catch(() => undefined);
function thumb(s: ShotDraft): string | null {
  const id = s.assetIds.find((a) => assetUrls.value[a]);
  return id ? assetUrls.value[id] ?? null : null;
}
const ask = ref("");
const asking = ref(false);
async function sendAsk(): Promise<void> {
  if (!ask.value.trim() || asking.value) return;
  asking.value = true;
  try {
    await workbenchApi.send(projectId.value, { text: `【镜头 ${current.value + 1}】${ask.value.trim()}`, clientMessageId: newKey(),
      textModelId: null, reasoningEffort: null, maxPoints: 20 });
    ask.value = "";
    void router.push(`/workbench/${projectId.value}`);
  } catch (e) {
    if (!handleShortfall(e, route.fullPath)) toast.error(errorMessage(e));
  } finally {
    asking.value = false;
  }
}
function addShot(): void {
  if (shots.value.length >= 120) return;
  shots.value.push({ durationMs: 3000, visual: "", copyText: "", subtitle: "", audioNote: "", generationMethod: "TEXT_TO_VIDEO",
    prompt: "", sourceRange: null, assetIds: [], shotId: null });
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
  try {
    const saved = await workbenchApi.editPlan(detail.value.plan.id, { title: detail.value.plan.title, topic: detail.value.plan.topic,
      scriptText: script.value, voicePlan: voicePlan.value, subtitlePlan: subtitlePlan.value, keepNotes: detail.value.plan.keepNotes,
      changeNotes: changeNotes.value, aspectRatio: aspectRatio.value, shots: shots.value.map(({ shotId: _id, ...s }) => s) });
    applyDetail(saved);
    toast.success(`已保存为方案 v${saved.plan.versionNo}`);
    await router.replace({ query: { plan: String(saved.plan.id) } });
    return true;
  } catch (e) {
    toast.error(errorMessage(e));
    return false;
  } finally {
    saving.value = false;
  }
}

async function confirm(): Promise<void> {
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
    <PageHeader title="文案与分镜" description="先核对每段时间、画面、口播和生成方式；保存与调整方案不会开始媒体生成。">
      <button type="button" class="btn" @click="router.push(`/workbench/${projectId}`)"><VIcon name="arrow-left" :size="16" />返回对话</button>
      <button v-if="!readonly" type="button" class="btn" :disabled="!dirty || saving" @click="save">保存修改</button>
      <button v-if="!readonly" type="button" class="btn primary" :disabled="saving" @click="confirm"><VIcon name="play-fill" :size="15" />生成完整视频</button>
    </PageHeader>
    <div class="crumbs plan-context"><VIcon name="panel" class="muted" :size="16" /><strong>{{ creatorName }}</strong><span class="slash">/</span><strong>{{ project?.title ?? '创作' }}</strong><span v-if="detail" class="status"><i :class="{ ok: detail.plan.status === 'CONFIRMED' }" />{{ detail.plan.status === 'CONFIRMED' ? '已确认' : dirty ? '未保存' : '草稿' }} · v{{ detail.plan.versionNo }}</span></div>
    <div v-if="!detail" class="empty">还没有方案。回到对话让 Agent 准备，或描述你的拍摄想法。</div>
    <template v-else>
      <div class="plan-format">
        <label for="plan-aspect-ratio">视频画幅</label>
        <select id="plan-aspect-ratio" v-model="aspectRatio" class="input" :disabled="readonly || saving" @change="touch"><option value="9:16">竖屏 9:16</option><option value="16:9">横屏 16:9</option></select>
        <span class="muted">{{ shots.length }} 段 · 总时长 {{ planTime(totalDurationMs) }} · 修改后保存为新版本</span>
      </div>
      <div class="tabs" role="tablist">
        <button type="button" role="tab" :aria-selected="tab === 'script'" :class="{ on: tab === 'script' }" @click="tab = 'script'">文案</button>
        <button type="button" role="tab" :aria-selected="tab === 'shots'" :class="{ on: tab === 'shots' }" @click="tab = 'shots'">分镜</button>
      </div>
      <div v-if="readonly" class="ro"><VIcon name="info" :size="16" />该版本已确认或已被替代，只读；如需修改，请在对话中说明，系统会形成新版本。</div>
      <ContentTransition :view-key="`${detail.plan.id}:${tab}`">
        <div v-if="tab === 'script'" class="script card">
        <textarea v-model="script" class="input" rows="14" :readonly="readonly" aria-label="口播文案" @input="touch" />
        <div class="muted small">{{ script.length }} 字 · 修改文案后，关联镜头的字幕与配音会标记为需要更新</div>
      </div>
      <div v-else class="cols">
        <section class="list card">
          <div class="list-head"><strong>分段时间轴</strong><span class="muted">{{ shots.length }} 段 · {{ planTime(totalDurationMs) }}</span></div>
          <button v-for="(s, i) in shots" :key="i" type="button" class="shot" :class="{ on: i === current }" @click="current = i">
            <span class="no">{{ i + 1 }}</span>
            <span class="th"><img v-if="thumb(s)" :src="thumb(s)!" alt="" /><VIcon v-else :name="s.generationMethod.endsWith('VIDEO') ? 'film' : 'image'" /></span>
            <span class="grow"><strong class="ellipsis">{{ s.visual.split(/[，。：；]/)[0] || "未描述镜头" }}</strong>
              <small class="muted">{{ planTime(timeline[i]!.startMs) }} – {{ planTime(timeline[i]!.endMs) }}</small></span>
            <span v-if="detail.shots[i]?.needsUpdate" class="tag warn">需更新</span>
          </button>
          <button v-if="!readonly" type="button" class="btn add" :disabled="shots.length >= 120" @click="addShot"><VIcon name="plus" />新增镜头</button>
        </section>
        <section v-if="shot" class="detail card">
          <ContentTransition :view-key="current">
            <div class="detail-head"><span class="no big">{{ current + 1 }}</span><strong class="grow">{{ shot.visual.split(/[，。：；]/)[0] || "镜头" }}</strong>
            <span class="muted">{{ planTime(timeline[current]!.startMs) }} – {{ planTime(timeline[current]!.endMs) }}</span>
            <button type="button" class="icon" aria-label="上一个镜头" :disabled="current === 0" @click="current--"><VIcon name="chevron-left" /></button>
            <button type="button" class="icon" aria-label="下一个镜头" :disabled="current === shots.length - 1" @click="current++"><VIcon name="chevron-right" /></button></div>
          <label class="lbl"><VIcon name="image" />画面与动作</label>
          <textarea v-model="shot.visual" class="input" rows="3" :readonly="readonly" maxlength="1000" aria-label="本段画面与动作" @input="touch" />
          <label class="lbl"><VIcon name="text" />本段口播／文案</label>
          <textarea v-model="shot.copyText" class="input" rows="2" :readonly="readonly" maxlength="1000" aria-label="本段口播文案" @input="touch" />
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
          <div class="muted small">{{ shot.assetIds.length ? `已绑定素材 ${shot.assetIds.length} 个（在对话中选用素材后由方案引用）` : "未绑定素材：确认生成后按提示词准备首帧与视频" }}</div>
          <div class="shot-actions">
            <button v-if="!readonly" type="button" class="btn danger sm" :disabled="shots.length <= 1" @click="removeShot(current)"><VIcon name="trash" :size="15" />删除镜头</button>
            <button v-if="detail.plan.status === 'CONFIRMED' && shot.shotId" type="button" class="btn sm" @click="redoShotId = shot.shotId; confirmOpen = true">
              <VIcon name="refresh" :size="15" />重做本镜头图片</button>
          </div>
          </ContentTransition>
        </section>
        <section class="aside">
          <div class="card box"><h3><VIcon name="volume" />声音与字幕</h3>
            <label class="lbl2">配音安排</label><textarea v-model="voicePlan" class="input" rows="3" :readonly="readonly" @input="touch" />
            <label class="lbl2">字幕样式</label><textarea v-model="subtitlePlan" class="input" rows="2" :readonly="readonly" @input="touch" />
            <label class="lbl2">本镜声音</label><textarea v-if="shot" v-model="shot.audioNote" class="input" rows="2" :readonly="readonly" @input="touch" /></div>
          <div class="card box"><h3><VIcon name="file" />关联修改说明</h3>
            <textarea v-model="changeNotes" class="input" rows="5" maxlength="300" :readonly="readonly" @input="touch" />
            <div class="muted small right">{{ changeNotes.length }}/300</div></div>
        </section>
      </div>
      </ContentTransition>
    </template>
    <div v-if="detail" class="ask card">
      <textarea v-model="ask" class="text" rows="1" placeholder="告诉我这个镜头怎么改…" aria-label="镜头修改意见"
                @keydown.enter.exact.prevent="sendAsk" />
      <button type="button" class="send" :disabled="!ask.trim() || asking" aria-label="发送到对话" @click="sendAsk"><VIcon name="send" :size="20" /></button>
    </div>
    <ConfirmGenerateDialog :open="confirmOpen" :plan-id="detail?.plan.id ?? null" :shot-id="redoShotId" :stage="redoShotId ? 'IMAGES' : 'CONTINUOUS'" @close="confirmOpen = false; redoShotId = null" @confirmed="generated" />
  </div>
</template>

<style scoped>
.editor { height: 100%; overflow: auto; scrollbar-gutter: stable; padding: 0 28px 28px; }
.crumbs { display: flex; flex-wrap: wrap; align-items: center; gap: 10px; font-size: 13px; }
.plan-context { padding: 0 0 16px; margin-bottom: 14px; border-bottom: 1px solid var(--border); }
.plan-format { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; margin-bottom: 16px; font-size: 13px; }.plan-format select { width: 150px; }
.slash { color: var(--faint); }
.status { display: inline-flex; align-items: center; gap: 6px; height: 30px; padding: 0 12px; border-radius: 8px; border: 1px solid var(--border); font-size: 13px; color: var(--text-2); margin-left: 6px; }
.status i { width: 7px; height: 7px; border-radius: 50%; background: var(--warning); }
.status i.ok { background: var(--accent); }
.tabs { display: flex; gap: 28px; border-bottom: 1px solid var(--border); margin-bottom: 14px; }
.tabs button { height: 40px; border: 0; background: none; font-size: 17px; border-bottom: 3px solid transparent; padding: 0 16px; }
.tabs button.on { color: var(--primary-text); border-bottom-color: var(--primary); font-weight: 700; }
.ro { display: flex; align-items: center; gap: 6px; padding: 10px 14px; border-radius: 10px; background: var(--info-soft); color: var(--info); margin-bottom: 12px; }
.script { padding: 18px; }
.cols { display: grid; grid-template-columns: 320px 1fr 330px; gap: 12px; align-items: start; }
.card { box-shadow: none; }
.list { padding: 14px; display: flex; flex-direction: column; gap: 8px; }
.list-head { display: flex; gap: 10px; align-items: baseline; padding: 4px 4px 8px; }
.shot { display: flex; align-items: center; gap: 12px; padding: 12px; border-radius: 12px; border: 1px solid transparent; background: none; text-align: left; }
.shot:hover { background: var(--surface-soft); }
.shot.on { border-color: var(--accent); background: var(--primary-soft); }
.shot small { display: block; margin-top: 4px; }
.th { width: 92px; height: 70px; border-radius: 8px; overflow: hidden; background: var(--surface-muted); display: grid; place-items: center; color: var(--muted); flex: none; }
.th img { width: 100%; height: 100%; object-fit: cover; }
.ask { position: sticky; bottom: 0; display: flex; align-items: center; gap: 12px; margin-top: 14px; padding: 12px 12px 12px 20px; }
.ask .text { flex: 1; border: 0; outline: none; resize: none; font: inherit; font-size: 15px; background: transparent; }
.ask .send { width: 48px; height: 48px; border-radius: 50%; border: 0; background: var(--primary); color: var(--on-primary); display: grid; place-items: center; }
.ask .send:disabled { background: var(--primary-disabled); color: var(--on-primary-disabled); cursor: not-allowed; }
.no { width: 26px; height: 26px; border-radius: 50%; border: 1px solid var(--border-strong); display: grid; place-items: center; font-size: 13px; flex: none; background: var(--surface); }
.no.big { width: 34px; height: 34px; font-size: 15px; }
.add { margin-top: 6px; }
.detail { padding: 18px 20px; display: flex; flex-direction: column; gap: 8px; }
.detail-head { display: flex; align-items: center; gap: 12px; font-size: 19px; padding-bottom: 10px; border-bottom: 1px solid var(--border); margin-bottom: 6px; }
.icon { width: 32px; height: 32px; border-radius: 50%; border: 1px solid var(--border); background: var(--surface); display: grid; place-items: center; }
.lbl { display: flex; align-items: center; gap: 8px; font-weight: 600; margin-top: 10px; }
.row2 { display: grid; grid-template-columns: 1fr 1fr; gap: 12px; margin-top: 8px; }
.shot-actions { display: flex; gap: 10px; margin-top: 12px; }
.aside { display: flex; flex-direction: column; gap: 12px; }
.box { padding: 16px 18px; display: flex; flex-direction: column; gap: 6px; }
.box h3 { display: flex; align-items: center; gap: 8px; margin: 0 0 8px; font-size: 17px; }
.lbl2 { font-size: 13px; color: var(--text-2); font-weight: 600; margin-top: 6px; }
.small { font-size: 13px; }
.right { text-align: right; }
@media (max-width: 1280px) { .cols { grid-template-columns: 260px minmax(0, 1fr); }.aside { grid-column: 1 / -1; display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); }.th { width: 56px; height: 50px; }.detail-head { flex-wrap: wrap; } }
@media (max-width: 760px) { .editor { padding-inline: 16px; }.cols, .aside { grid-template-columns: minmax(0, 1fr); }.list { max-height: 270px; overflow: auto; }.row2 { grid-template-columns: minmax(0, 1fr); } }
</style>
