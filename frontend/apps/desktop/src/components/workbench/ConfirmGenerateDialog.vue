<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from "vue";
import ModalDialog from "@/components/common/ModalDialog.vue";
import VIcon from "@/components/common/VIcon.vue";
import { modelApi, workbenchApi } from "@/api/modules";
import { ApiError, errorMessage, getToken, newKey } from "@/api/http";
import type { CandidateView, GenerationStage, ImageSelection, PlanDetail, Quote } from "@/types/content";
import { duration, points } from "@/utils/format";
import type { ModelOption } from "@/types/api";

/** 先确认细节图片，再由用户明确确认已选图片与视频报价；提交失败保留本次操作。 */
const props = withDefaults(defineProps<{ open: boolean; planId: number | null; shotId?: number | null; stage?: GenerationStage }>(), { stage: "IMAGES" });
const emit = defineEmits<{ close: []; confirmed: [] }>();
const quote = ref<Quote | null>(null);
const detail = ref<PlanDetail | null>(null);
const models = ref<ModelOption[]>([]);
const selectedModelId = ref<number | null>(null);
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
  models: { imageModelId?: number; videoModelId?: number } } | null = null;
const scope = computed(() => `${props.planId}:${props.shotId ?? "all"}:${props.stage}`);
const visibleShots = computed(() => detail.value?.shots.filter(s => !props.shotId || s.id === props.shotId) ?? []);
const isDesign = computed(() => detail.value?.plan.outputKind === "POSTER" || detail.value?.plan.outputKind === "PRODUCT_IMAGE");
const title = computed(() => isDesign.value ? "确认设计并生成图片" : props.stage === "VIDEOS" ? props.shotId ? "确认图片并生成本镜视频" : "确认图片并生成视频" : props.shotId ? "重做本镜头图片" : "确认方案并生成细节图片");
const shortfall = computed(() => quote.value !== null && Number(quote.value.shortfallMicro) > 0);
const canConfirm = computed(() => !!quote.value && !!detail.value && !loading.value && !busy.value && !shortfall.value && quote.value.blockers.length === 0 && quote.value.units.length > 0);
const inputId = (shotId: number): number | null => quote.value?.units.find(u => u.shotId === shotId)?.inputCandidateId ?? null;
const inputImage = (shotId: number): CandidateView | undefined => images.value.find(c => c.id === inputId(shotId));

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
      props.shotId ? workbenchApi.shotQuote(props.shotId, props.stage, signal) : workbenchApi.quote(props.planId, props.stage, signal),
      workbenchApi.plan(props.planId, signal),
      modelApi.preferences(signal),
    ]);
    if (!current()) return;
    quote.value = pending?.quote ?? estimate;
    detail.value = plan;
    const preference = preferences.find(item => item.kind === (props.stage === "VIDEOS" ? "VIDEO" : "IMAGE"));
    models.value = preference?.options ?? [];
    selectedModelId.value = preference?.selectedModelId ?? null;
    if (props.stage === "VIDEOS" && quote.value.units.some(u => u.inputCandidateId !== null)) {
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
async function changeModel(event: Event): Promise<void> {
  const id = Number((event.target as HTMLSelectElement).value); if (busy.value || !Number.isSafeInteger(id) || id <= 0) return;
  const expected = revision; busy.value = true; error.value = null;
  try { await modelApi.update(props.stage === "VIDEOS" ? "VIDEO" : "IMAGE", id, null); if (expected === revision) { pending = null; uncertain.value = false; await load(); } }
  catch (cause) { if (expected === revision) error.value = errorMessage(cause); }
  finally { busy.value = false; }
}
watch(() => [props.open, props.planId, props.shotId, props.stage], () => { void load(); }, { immediate: true });
onBeforeUnmount(() => { revision++; controller?.abort(); });

async function confirm(): Promise<void> {
  if (!canConfirm.value || !quote.value || !props.planId) return;
  if (loadedToken !== getToken()) { error.value = "登录身份已变化，请重新打开确认窗口"; return; }
  const currentScope = scope.value, version = revision, token = loadedToken;
  pending ??= { scope: currentScope, key: newKey(), quote: quote.value,
    selections: props.stage === "VIDEOS" ? quote.value.units.flatMap(u => u.inputCandidateId === null ? [] : [{ shotId: u.shotId, candidateId: u.inputCandidateId }]) : [],
    models: { imageModelId: quote.value.lines.find(line => line.kind === "IMAGE")?.modelId,
      videoModelId: quote.value.lines.find(line => line.kind === "VIDEO")?.modelId } };
  const submission = pending;
  busy.value = true; error.value = null;
  try {
    if (props.shotId) await workbenchApi.redo(props.shotId, submission.key, submission.quote.totalMicro, props.stage, submission.selections, submission.models);
    else await workbenchApi.confirm(props.planId, submission.key, submission.quote.totalMicro, props.stage, submission.selections, submission.models);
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
      <div class="stage-note">{{ isDesign ? '本次仅生成已确认设计的宣传图片，生成结果会同时出现在对话与画布中。' : stage === 'IMAGES' ? '本次只生成细节图片。逐张查看、修改或优化并确认后，再生成视频。' : '请核对本次镜头和已选图片。确认后只提交下方列出的视频任务。' }}</div>
      <label class="model-select">{{ stage === 'VIDEOS' ? '视频模型' : '图片模型' }}<select :value="selectedModelId ?? ''" :disabled="busy || uncertain" @change="changeModel"><option value="" disabled>请选择可用模型</option><option v-for="model in models" :key="model.id" :value="model.id" :disabled="!model.priceReady">{{ model.displayName }}{{ model.priceReady ? '' : '（不可用）' }}</option></select></label>
      <section class="plan-review">
        <h3>{{ detail.plan.title }} <span class="muted">v{{ detail.plan.versionNo }}</span></h3>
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
          <div class="shot-heading"><strong>{{ isDesign ? '宣传画面' : `镜头 ${shot.shotNo}` }}</strong><span v-if="!isDesign" class="muted">{{ duration(shot.durationMs) }}</span></div>
          <p class="preserve">{{ shot.visual }}</p>
          <p v-if="shot.copyText"><strong>文案：</strong>{{ shot.copyText }}</p>
          <p v-if="shot.subtitle"><strong>字幕：</strong>{{ shot.subtitle }}</p>
          <p v-if="shot.audioNote"><strong>声音：</strong>{{ shot.audioNote }}</p>
          <details><summary>查看生成提示词</summary><p class="preserve">{{ shot.prompt }}</p></details>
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
            <td>{{ line.kind === "IMAGE" ? "图片" : "视频" }}</td><td>{{ line.modelName }}</td>
            <td>{{ points(line.unitPriceMicro) }}</td><td>{{ line.units }} {{ line.kind === "IMAGE" ? "张" : "条" }}</td><td>{{ points(line.subtotalMicro) }}</td>
          </tr></tbody>
        </table>
      </div>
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
      <button type="button" class="btn" :disabled="busy" @click="close">返回修改</button>
      <button type="button" class="btn primary" :disabled="!canConfirm" @click="confirm"><VIcon name="play-fill" :size="14" />{{ busy ? '正在提交…' : isDesign ? '确认费用并生成图片' : stage === 'VIDEOS' ? shotId ? '确认图片并生成本镜视频' : '确认图片并生成视频' : '确认并生成细节图片' }}</button>
    </template>
  </ModalDialog>
</template>

<style scoped>
.model-select { display: flex; align-items: center; gap: 12px; font-size: 14px; margin-block: 12px; }.model-select select { flex: 1; min-width: 0; padding: 9px; border: 1px solid var(--border); border-radius: 7px; color: var(--text); background: var(--surface); }
.stage-note { padding: 12px 14px; background: var(--info-soft); color: var(--info); border-radius: 10px; line-height: 1.7; margin-block: 12px; }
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
</style>
