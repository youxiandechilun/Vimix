<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from "vue";
import ModalDialog from "@/components/common/ModalDialog.vue";
import VIcon from "@/components/common/VIcon.vue";
import ShotExecutionSummary from "./ShotExecutionSummary.vue";
import { modelApi, workbenchApi } from "@/api/modules";
import { ApiError, errorMessage, getToken, newKey } from "@/api/http";
import type { CandidateView, GenerationStage, ImageSelection, PlanDetail, Quote, VideoReviewQuote } from "@/types/content";
import { duration, points } from "@/utils/format";
import { generationMethodLabel, planTime, planTimeline, videoAspectLabel } from "@/utils/plan-timeline";
import type { ModelOption } from "@/types/api";

/** 自动成片一次确认完整报价；兼容手动图片／视频阶段，未知提交结果沿用同一次请求。 */
const props = withDefaults(defineProps<{ open: boolean; planId: number | null; shotId?: number | null; stage?: GenerationStage; resumeTaskId?: number | null }>(), { stage: "IMAGES" });
const emit = defineEmits<{ close: []; confirmed: [] }>();
const quote = ref<Quote | null>(null);
const detail = ref<PlanDetail | null>(null);
const stage = ref<GenerationStage>(props.stage);
const imageModels = ref<ModelOption[]>([]);
const videoModels = ref<ModelOption[]>([]);
const speechModels = ref<ModelOption[]>([]);
const selectedSpeechModelId = ref<number | null>(null);
const selectedImageModelId = ref<number | null>(null);
const selectedVideoModelId = ref<number | null>(null);
const images = ref<CandidateView[]>([]);
const error = ref<string | null>(null);
const previewError = ref<string | null>(null);
const loading = ref(false);
const busy = ref(false);
const uncertain = ref(false);
const expandedImage = ref<number | null>(null);
let controller: AbortController | null = null;
let revision = 0;
let loadedToken: string | null = null;
let pending: { scope: string; key: string; quote: Quote; selections: ImageSelection[];
  models: { imageModelId?: number; videoModelId?: number; speechModelId?: number; expectedReview?: VideoReviewQuote | null } } | null = null;
const scope = computed(() => `${props.resumeTaskId ?? "new"}:${props.planId}:${props.shotId ?? "all"}:${stage.value}`);
const visibleShots = computed(() => detail.value?.shots.filter(s => props.resumeTaskId ? quote.value?.units.some(unit => unit.shotId === s.id) : !props.shotId || s.id === props.shotId) ?? []);
const composeOnly = computed(() => !!props.resumeTaskId && quote.value?.units.length === 0);
const timeline = computed(() => planTimeline(detail.value?.shots ?? []));
const ranges = computed(() => new Map(timeline.value.map(row => [row.shot.id, `${planTime(row.startMs)} – ${planTime(row.endMs)}`])));
const isDesign = computed(() => ["IMAGE", "POSTER", "PRODUCT_IMAGE"].includes(detail.value?.plan.outputKind ?? ""));
const automatic = computed(() => ["AUTO", "CONTINUOUS", "SMART"].includes(stage.value));
const canChooseFlow = computed(() => !props.resumeTaskId && !isDesign.value && !props.shotId && ["AUTO", "CONTINUOUS", "SMART"].includes(props.stage));
const title = computed(() => props.resumeTaskId ? composeOnly.value ? "确认重新合成" : "确认继续生成" : isDesign.value ? "确认设计并生成图片" : stage.value === "DIRECT_VIDEO" ? "确认并生成视频" : automatic.value ? "确认并生成完整视频" : stage.value === "VIDEOS" ? props.shotId ? "确认图片并生成本镜视频" : "确认图片并生成视频" : props.shotId ? "重做本镜头图片" : "确认方案并生成细节图片");
const stageNote = computed(() => props.resumeTaskId ? composeOnly.value ? "已交付的图片与视频全部保留，本次只重新合成，不调用生成模型，不重复扣生成积分。" : "沿用原任务确认的方案、模型与输入，保留已交付结果，只生成下方缺失步骤。确认本次报价后会创建后续任务，完成后自动合成。" : isDesign.value ? "本次仅生成已确认的图片方案，生成结果会保留在项目中。"
  : stage.value === "DIRECT_VIDEO" ? "本次仅调用视频模型。首帧图确定视频开始的画面，辅助参考图约束人物、场景或风格；未指定首帧时由视频模型生成起始画面。不额外生成图片、执行内容验收或自动合成，请在生成后检查视频内容。"
  : stage.value === "SMART" ? "按每镜设置选择首帧重建或末帧续接；新增人物、素材或更换场景、机位时重建首帧。执行配音、内容验收和本地后期后自动合成，验收未通过会暂停。"
  : stage.value === "CONTINUOUS" ? "同场景动作使用前段末帧续接；新增素材或场景、机位变化时重建首帧。每镜交付后核对实际内容，再继续后续生成与合成。"
  : stage.value === "AUTO" ? "为每个镜头生成首帧图片和视频，全部完成后按分镜顺序自动拼接成片。确认一次即可，无需逐张审核。"
  : stage.value === "IMAGES" ? "本次只生成细节图片。逐张查看、修改或优化并确认后，再生成视频。"
  : "请核对本次镜头和已选图片。画内对白由视频生成；旁白和画外对白按下方报价生成独立配音，后续合成时一起使用。");
const shortfall = computed(() => quote.value !== null && Number(quote.value.shortfallMicro) > 0);
const canConfirm = computed(() => !!quote.value && quote.value.stage === stage.value && !!detail.value && !loading.value && !busy.value && !shortfall.value && quote.value.blockers.length === 0 && (quote.value.units.length > 0 || !!props.resumeTaskId));
const inputId = (shotId: number): number | null => quote.value?.units.find(u => u.shotId === shotId && u.stepType === 'VIDEO')?.inputCandidateId ?? null;
const inputImage = (shotId: number): CandidateView | undefined => images.value.find(c => c.id === inputId(shotId));
const videoInputSummary = computed(() => {
  const units = quote.value?.units.filter(unit => unit.stepType === "VIDEO") ?? [];
  const frames = units.filter(unit => unit.inputAssetId != null).length;
  const references = new Set(units.flatMap(unit => unit.referenceAssetIds ?? [])).size;
  return { frames, references };
});

function close(): void { if (!busy.value) emit("close"); }

async function load(): Promise<void> {
  controller?.abort();
  const version = ++revision;
  quote.value = null; detail.value = null; images.value = []; error.value = null; previewError.value = null;
  expandedImage.value = null; loading.value = false;
  if (!props.open || !props.planId) return;
  controller = new AbortController();
  const signal = controller.signal, currentScope = scope.value, token = getToken();
  if (pending?.scope !== currentScope || token !== loadedToken) { pending = null; uncertain.value = false; }
  loadedToken = token;
  loading.value = true;
  const current = (): boolean => version === revision && !signal.aborted && token === getToken();
  try {
    const [estimate, plan, preferences] = await Promise.all([
      props.resumeTaskId ? workbenchApi.generationResumeQuote(props.resumeTaskId, signal) : props.shotId ? workbenchApi.shotQuote(props.shotId, stage.value, signal) : workbenchApi.quote(props.planId, stage.value, signal),
      workbenchApi.plan(props.planId, signal),
      props.resumeTaskId ? Promise.resolve([]) : modelApi.preferences(signal),
    ]);
    if (!current()) return;
    quote.value = pending?.quote ?? estimate;
    detail.value = plan;
    const imagePreference = preferences.find(item => item.kind === "IMAGE");
    const videoPreference = preferences.find(item => item.kind === "VIDEO");
    const speechPreference = preferences.find(item => item.kind === "SPEECH");
    imageModels.value = imagePreference?.options ?? [];
    videoModels.value = videoPreference?.options ?? [];
    speechModels.value = speechPreference?.options ?? [];
    selectedSpeechModelId.value = quote.value.lines.find(line => line.kind === "SPEECH")?.modelId ?? speechPreference?.selectedModelId ?? null;
    selectedImageModelId.value = quote.value.lines.find(line => line.kind === "IMAGE")?.modelId ?? imagePreference?.selectedModelId ?? null;
    selectedVideoModelId.value = quote.value.lines.find(line => line.kind === "VIDEO")?.modelId ?? videoPreference?.selectedModelId ?? null;
    if (stage.value === "VIDEOS" && quote.value.units.some(u => u.inputCandidateId !== null)) {
      try {
        const messages = await workbenchApi.messages(plan.plan.projectId, signal);
        if (current()) images.value = messages.flatMap(m => m.task?.candidates ?? []);
      } catch (e) {
        if (current()) previewError.value = `已选图片的预览暂不可用：${errorMessage(e)}`;
      }
    }
  } catch (e) {
    if (current()) error.value = errorMessage(e);
  } finally {
    if (version === revision) loading.value = false;
  }
}
async function changeModel(kind: "IMAGE" | "VIDEO" | "SPEECH", event: Event): Promise<void> {
  const id = Number((event.target as HTMLSelectElement).value); if (busy.value || uncertain.value || !Number.isSafeInteger(id) || id <= 0) return;
  if (loadedToken !== getToken()) { error.value = "登录身份已变化，请重新打开确认窗口"; return; }
  const expected = revision; busy.value = true; error.value = null;
  try { await modelApi.update(kind, id, null); if (expected === revision) { pending = null; uncertain.value = false; await load(); } }
  catch (cause) { if (expected === revision) error.value = errorMessage(cause); }
  finally { busy.value = false; }
}
function changeStage(value: GenerationStage): void {
  if (busy.value || uncertain.value || stage.value === value) return;
  stage.value = value;
  void load();
}
watch(() => [props.open, props.planId, props.shotId, props.stage, props.resumeTaskId] as const, (value, previous) => {
  if (!previous || value.slice(1).some((part, index) => part !== previous[index + 1])) stage.value = props.stage;
  void load();
}, { immediate: true });
onBeforeUnmount(() => { revision++; controller?.abort(); });

async function confirm(): Promise<void> {
  if (!canConfirm.value || !quote.value || !props.planId) return;
  if (loadedToken !== getToken()) { error.value = "登录身份已变化，请重新打开确认窗口"; return; }
  const currentScope = scope.value, version = revision, token = loadedToken;
  pending ??= { scope: currentScope, key: newKey(), quote: quote.value,
    selections: stage.value === "VIDEOS" ? quote.value.units.flatMap(u => u.inputCandidateId === null ? [] : [{ shotId: u.shotId, candidateId: u.inputCandidateId }]) : [],
    models: { imageModelId: quote.value.lines.find(line => line.kind === "IMAGE")?.modelId,
      videoModelId: quote.value.lines.find(line => line.kind === "VIDEO")?.modelId,
      ...(quote.value.lines.some(line => line.kind === 'SPEECH') ? { speechModelId: quote.value.lines.find(line => line.kind === "SPEECH")!.modelId } : {}),
      ...(quote.value.review ? { expectedReview: quote.value.review } : {}) } };
  const submission = pending;
  busy.value = true; error.value = null;
  try {
    if (props.resumeTaskId) await workbenchApi.generationResume(props.resumeTaskId, submission.key, submission.quote.totalMicro, submission.quote.review);
    else if (props.shotId) await workbenchApi.redo(props.shotId, submission.key, submission.quote.totalMicro, submission.quote.stage, submission.selections, submission.models);
    else await workbenchApi.confirm(props.planId, submission.key, submission.quote.totalMicro, submission.quote.stage, submission.selections, submission.models);
    pending = null; uncertain.value = false;
    if (props.open && version === revision && scope.value === currentScope && token === getToken()) emit("confirmed");
  } catch (e) {
    if (version !== revision || token !== getToken()) return;
    error.value = errorMessage(e);
    uncertain.value = !(e instanceof ApiError && e.status >= 400 && e.status < 500);
    if (!uncertain.value) pending = null;
  } finally {
    busy.value = false;
  }
}
</script>

<template>
  <ModalDialog :open="open" :title="title" :width="820" @close="close">
    <div v-if="loading" class="skeleton" role="status" aria-label="正在读取方案与报价" style="height: 160px" />
    <div v-if="error" class="note warn" role="alert"><VIcon name="alert" />{{ error }}</div>
    <div v-if="uncertain" class="note" role="status">上次提交结果尚未确认，重试会核对同一次提交。</div>
    <button v-if="error && !uncertain && !busy" type="button" class="btn refresh" @click="load">刷新方案与报价</button>
    <template v-if="quote && detail && !loading">
      <fieldset v-if="canChooseFlow" class="flow-choice" :disabled="busy || uncertain">
        <legend>生成方式</legend>
        <button type="button" :aria-pressed="stage === 'SMART'" :class="{ chosen: stage === 'SMART' }" @click="changeStage('SMART')"><strong>按分镜衔接 · 推荐</strong><span>按场景与动作选择首帧或续接</span></button>
        <button type="button" :aria-pressed="stage === 'CONTINUOUS'" :class="{ chosen: stage === 'CONTINUOUS' }" @click="changeStage('CONTINUOUS')"><strong>连续续接</strong><span>上一段末帧继续下一段</span></button>
        <button type="button" :aria-pressed="stage === 'AUTO'" :class="{ chosen: stage === 'AUTO' }" @click="changeStage('AUTO')"><strong>独立分镜</strong><span>各镜头分别生成首帧</span></button>
        <button type="button" :aria-pressed="stage === 'IMAGES'" :class="{ chosen: stage === 'IMAGES' }" @click="changeStage('IMAGES')"><strong>逐步审核</strong><span>先看图片，再确认视频</span></button>
      </fieldset>
      <div class="stage-note">{{ stageNote }}</div>
      <div v-if="stage === 'DIRECT_VIDEO'" class="video-input-summary" aria-label="本次视频图片输入"><span>{{ videoInputSummary.frames ? `指定首帧图 ${videoInputSummary.frames} 张` : '未指定首帧图' }}</span><span>{{ videoInputSummary.references ? `辅助参考图 ${videoInputSummary.references} 张` : '未使用辅助参考图' }}</span></div>
      <div v-if="!resumeTaskId" class="model-grid" :class="{ dual: automatic }">
        <label v-if="stage !== 'VIDEOS' && stage !== 'DIRECT_VIDEO'" class="model-select">图片模型<select :value="selectedImageModelId ?? ''" :disabled="busy || uncertain" @change="changeModel('IMAGE', $event)"><option value="" disabled>请选择可用模型</option><option v-for="model in imageModels" :key="model.id" :value="model.id" :disabled="!model.priceReady">{{ model.displayName }}{{ model.priceReady ? '' : '（不可用）' }}</option></select></label>
        <label v-if="stage !== 'IMAGES'" class="model-select">视频模型<select :value="selectedVideoModelId ?? ''" :disabled="busy || uncertain" @change="changeModel('VIDEO', $event)"><option value="" disabled>请选择可用模型</option><option v-for="model in videoModels" :key="model.id" :value="model.id" :disabled="!model.priceReady">{{ model.displayName }}{{ model.priceReady ? '' : '（不可用）' }}</option></select></label>
        <label v-if="quote.units.some(u => u.stepType === 'SPEECH')" class="model-select">口播配音模型<select :value="selectedSpeechModelId ?? ''" :disabled="busy || uncertain" @change="changeModel('SPEECH', $event)"><option value="" disabled>请选择可用模型</option><option v-for="model in speechModels" :key="model.id" :value="model.id" :disabled="!model.priceReady">{{ model.displayName }}</option></select></label>
      </div>
      <section class="plan-review">
        <h3>{{ detail.plan.title }} <span class="muted">v{{ detail.plan.versionNo }}</span></h3>
        <p v-if="!isDesign" class="muted">{{ videoAspectLabel(detail.plan.aspectRatio) }} · {{ detail.shots.length }} 段 · 总时长 {{ planTime(timeline.at(-1)?.endMs ?? 0) }}</p>
        <p v-if="detail.plan.topic" class="topic">{{ detail.plan.topic }}</p>
        <details><summary>{{ isDesign ? '查看完整图片设计' : '查看完整方案文案与声音安排' }}</summary>
          <p class="preserve">{{ detail.plan.scriptText }}</p>
          <p v-if="detail.plan.voicePlan"><strong>配音：</strong>{{ detail.plan.voicePlan }}</p>
          <p v-if="detail.plan.subtitlePlan"><strong>字幕：</strong>{{ detail.plan.subtitlePlan }}</p>
          <p v-if="detail.plan.keepNotes"><strong>保留内容：</strong>{{ detail.plan.keepNotes }}</p>
          <p v-if="detail.plan.changeNotes"><strong>修改说明：</strong>{{ detail.plan.changeNotes }}</p>
        </details>
      </section>
      <ol class="shots">
        <li v-for="shot in visibleShots" :key="shot.id" class="shot-review">
          <div class="shot-heading"><strong>{{ isDesign ? detail?.plan.outputKind === 'IMAGE' ? `图片 ${shot.shotNo}` : '宣传画面' : `镜头 ${shot.shotNo}` }}</strong><span v-if="!isDesign" class="muted">{{ ranges.get(shot.id) }} · {{ duration(shot.durationMs) }}</span></div>
          <p v-if="resumeTaskId">本次补齐：{{ quote.units.filter(unit => unit.shotId === shot.id).map(unit => unit.stepType === 'IMAGE' ? '首帧图片' : unit.stepType === 'SPEECH' ? '独立配音' : '视频片段').join('、') }}</p>
          <p v-if="!isDesign" class="muted">计划生成方式：{{ generationMethodLabel(shot.generationMethod) }}</p>
          <p class="preserve">{{ shot.visual }}</p>
          <p v-if="shot.copyText"><strong>文案：</strong>{{ shot.copyText }}</p>
          <p v-if="shot.subtitle"><strong>字幕：</strong>{{ shot.subtitle }}</p>
          <p v-if="shot.audioNote"><strong>声音：</strong>{{ shot.audioNote }}</p>
          <details><summary>查看生成提示词</summary><p class="preserve">{{ shot.prompt }}</p></details>
          <ShotExecutionSummary :value="shot.executionJson" />
          <div v-if="stage === 'VIDEOS'" class="selected-image">
            <template v-if="inputId(shot.id)">
              <button v-if="inputImage(shot.id)?.url" type="button" class="thumbnail" :aria-label="`查看镜头 ${shot.shotNo} 已选图片`"
                      :aria-expanded="expandedImage === shot.id" @click="expandedImage = expandedImage === shot.id ? null : shot.id">
                <img :src="inputImage(shot.id)!.url!" :alt="inputImage(shot.id)!.title" />
              </button>
              <span>已选图片：{{ inputImage(shot.id)?.title ?? `候选 #${inputId(shot.id)}` }}</span>
              <img v-if="expandedImage === shot.id && inputImage(shot.id)?.url" class="expanded-image" :src="inputImage(shot.id)!.url!" :alt="inputImage(shot.id)!.title" />
            </template>
            <span v-else class="muted">尚未选择生成图片，请返回会话逐张选择</span>
          </div>
        </li>
      </ol>
      <div v-if="previewError" class="note warn">{{ previewError }}</div>
      <div class="pricing">
        <table class="lines">
          <thead><tr><th>类型</th><th>实际模型</th><th>积分／成功单位</th><th>数量</th><th>小计</th></tr></thead>
          <tbody><tr v-for="line in quote.lines" :key="`${line.kind}:${line.modelId}`">
            <td>{{ line.kind === "IMAGE" ? "图片" : line.kind === "SPEECH" ? "配音" : "视频" }}</td><td>{{ line.modelName }}</td>
            <td>{{ points(line.unitPriceMicro) }}</td><td>{{ line.units }} {{ line.kind === "IMAGE" ? "张" : line.kind === "SPEECH" ? "段" : "条" }}</td><td>{{ points(line.subtotalMicro) }}</td>
          </tr></tbody>
        </table>
      </div>
      <section v-if="quote.review" class="review-budget">
        <strong>逐镜内容验收 · {{ quote.review.modelName }}</strong>
        <p>{{ quote.review.units }} 段，每段文字模型授权最多 {{ points(quote.review.unitBudgetMicro) }} 积分，合计上限 {{ points(quote.review.maxMicro) }} 积分，已计入本次预占。按实际用量结算，未使用预算释放。</p>
        <p>核对动作、人物、衔接和实际台词；音轨使用本机 Whisper 核对。无法在已确认范围内完成时暂停，保留片段供查看。采样验收无法保证精确口型，同步要求不明确时会提示人工复核。</p>
      </section>
      <p v-if="automatic && !resumeTaskId && !shotId" class="repair-authorization" aria-label="本次AI修复范围">参考复刻内容验收失败且修复条件满足时，AI最多自动修复2轮。文字规划、重生成、复检和已发生费用合计不超过本次确认上限；设定、模型、价格变化或额度不足时暂停。</p>
      <div class="total"><span>本次预占</span><strong>{{ points(quote.totalMicro) }} 积分</strong><span class="muted">可用 {{ points(quote.availableMicro) }} 积分</span></div>
      <div v-if="shortfall" class="note warn" role="alert">积分不足，还差 {{ points(quote.shortfallMicro) }} 积分。请在设置中补充积分后刷新报价。
        <button type="button" class="btn" :disabled="busy" @click="load">刷新报价</button>
      </div>
      <ul class="facts">
        <li>按成功交付的张／条结算；未交付不扣积分，成功但不满意仍计费。</li>
        <li>合成、导出、下载不重复扣生成积分；未保存结果最长保留 24 小时。</li>
      </ul>
      <div v-for="blocker in quote.blockers" :key="blocker" class="note warn"><VIcon name="alert" />{{ blocker }}</div>
      <div v-if="quote.lines.some(line => line.isDev)" class="note dev"><span class="tag dev">开发模拟</span>当前为本机开发模拟模型，结果不代表真实生成效果。</div>
    </template>
    <template #footer>
      <div v-if="quote && !loading" class="footer-price" aria-live="polite">
        <div>本次预占 <strong>{{ points(quote.totalMicro) }} 积分</strong></div>
        <span :class="shortfall ? 'shortfall' : 'muted'">{{ shortfall ? `还差 ${points(quote.shortfallMicro)} 积分` : `可用 ${points(quote.availableMicro)} 积分` }}</span>
      </div>
      <span v-else-if="loading" class="footer-price muted" role="status">正在更新报价…</span>
      <button type="button" class="btn" :disabled="busy" @click="close">{{ resumeTaskId ? '返回任务' : '返回修改' }}</button>
      <button type="button" class="btn primary" :disabled="!canConfirm" @click="confirm"><VIcon name="play-fill" :size="14" />{{ busy ? '正在提交…' : resumeTaskId ? composeOnly ? '确认重新合成' : '确认费用并继续生成' : isDesign ? '确认费用并生成图片' : stage === 'DIRECT_VIDEO' ? '确认费用并生成视频' : automatic ? '确认费用并自动成片' : stage === 'VIDEOS' ? shotId ? '确认图片并生成本镜视频' : '确认图片并生成视频' : '确认并生成细节图片' }}</button>
    </template>
  </ModalDialog>
</template>

<style scoped>
.repair-authorization{font-size:12px;line-height:1.8;color:var(--muted);margin:12px 0}
.flow-choice { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 8px; border: 0; padding: 0; margin: 8px 0 14px; }
.review-budget { margin: 14px 0; padding: 12px 14px; border: 1px solid var(--border); border-radius: 10px; font-size: 13px; line-height: 1.7; }.review-budget p { margin: 6px 0 0; color: var(--text-2); }
.flow-choice legend { font-size: 13px; color: var(--text-2); margin-bottom: 10px; }
.flow-choice button { display: flex; flex-direction: column; gap: 6px; padding: 12px; text-align: left; border: 1px solid var(--border); border-radius: 9px; background: var(--surface); color: var(--text); }
.flow-choice button.chosen { border-color: var(--text); background: var(--surface-muted); }
.flow-choice strong { font-size: 14px; }.flow-choice span { font-size: 12px; color: var(--muted); line-height: 1.5; }
.flow-choice:disabled { opacity: .6; }.flow-choice:disabled button { cursor: default; }
.model-grid.dual { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 16px; }
.model-grid.dual .model-select { align-items: stretch; flex-direction: column; gap: 8px; }
.model-select { display: flex; align-items: center; gap: 12px; font-size: 14px; margin-block: 12px; }.model-select select { flex: 1; min-width: 0; padding: 9px; border: 1px solid var(--border); border-radius: 7px; color: var(--text); background: var(--surface); }
.stage-note { padding: 12px 14px; background: var(--info-soft); color: var(--info); border-radius: 10px; line-height: 1.7; margin-block: 12px; }
.video-input-summary { display: flex; flex-wrap: wrap; gap: 8px 20px; color: var(--text-2); font-size: 12px; margin: 12px 0 18px; }
.plan-review { border-bottom: 1px solid var(--border); padding-bottom: 14px; }
h3 { display: flex; flex-wrap: wrap; align-items: baseline; gap: 8px; margin: 8px 0; font-size: 17px; }
h3 span { font-size: 13px; font-weight: 500; }
p { margin: 8px 0; overflow-wrap: anywhere; line-height: 1.7; font-size: 14px; }
.preserve { white-space: pre-wrap; }
summary { cursor: pointer; color: var(--text-2); font-size: 13px; padding-block: 5px; }
.shots { list-style: none; padding: 0; margin: 0; }
.shot-review { padding-block: 14px; border-bottom: 1px solid var(--border); }
.shot-heading { display: flex; align-items: baseline; justify-content: space-between; gap: 12px; font-size: 14px; }
.selected-image { display: flex; align-items: center; flex-wrap: wrap; gap: 12px; margin-top: 10px; font-size: 13px; }
.thumbnail { border: 1px solid var(--border); background: var(--surface); padding: 0; border-radius: 8px; overflow: hidden; cursor: zoom-in; }
.thumbnail img { display: block; width: 100px; height: 76px; object-fit: contain; }
.expanded-image { display: block; width: 100%; max-height: 500px; object-fit: contain; }
.pricing { overflow-x: auto; margin-top: 14px; }
.lines { width: 100%; border-collapse: collapse; font-size: 13px; min-width: 450px; }
.lines th { text-align: left; color: var(--muted); font-weight: 500; padding: 8px 6px; border-bottom: 1px solid var(--border); }
.lines td { padding: 10px 6px; border-bottom: 1px solid var(--border); }
.total { display: flex; align-items: baseline; flex-wrap: wrap; gap: 12px; margin: 14px 0 8px; }
.total strong { font-size: 22px; color: var(--primary-text); }
.facts { margin: 6px 0; padding-left: 18px; color: var(--text-2); font-size: 13px; line-height: 1.8; }
.note { display: flex; align-items: center; gap: 8px; padding: 10px 14px; border-radius: 10px; margin-top: 10px; font-size: 14px; overflow-wrap: anywhere; }
.note.warn { background: var(--warning-soft); color: var(--warning); }
.note.dev { background: var(--violet-soft); color: var(--violet); }
.refresh { margin-top: 10px; }
.footer-price { align-self: center; margin-inline-end: auto; font-size: 13px; line-height: 1.5; }
.footer-price strong { margin-inline-start: 4px; font-size: 17px; color: var(--text); }
.footer-price > span { font-size: 12px; }.footer-price .shortfall { color: var(--warning); }
@media (max-width: 560px) { .flow-choice { grid-template-columns: 1fr; }.model-grid.dual { grid-template-columns: 1fr; gap: 0; }.footer-price { flex-basis: 100%; } }
</style>
