<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from "vue";
import ModalDialog from "@/components/common/ModalDialog.vue";
import { workbenchApi } from "@/api/modules";
import { errorMessage, getToken } from "@/api/http";
import type { TaskView, VideoQualityReview } from "@/types/content";
const props = defineProps<{ task: TaskView }>();
const emit = defineEmits<{ accepted: []; resume: [] }>();
const selected = ref<VideoQualityReview | null>(null), busy = ref(false), error = ref('');
const accepted = ref<number[]>([]);
const rows = computed(() => props.task.qualityReviews ?? []);
const showAll = ref(false), page = ref(0);
const pageSize = 10;
const stateLabels: Record<string, string> = { PENDING: '待验收', RUNNING: '验收中', PASS: '通过', REWORK: '需修改', NEEDS_REVIEW: '待复核', ACCEPTED: '已明确接受', CANCELLED: '未执行' };
const checkLabels: Record<string, string> = { ACTION: '动作执行', CONTINUITY: '镜头衔接', IDENTITY: '人物与参考', FRAMING: '构图与场景', AUDIO: '实际台词与配音', LIP_SYNC: '口型同步', EXECUTION: '执行检查' };
const resultLabels: Record<string, string> = { PASS: '通过', FAIL: '未通过', UNCERTAIN: '无法确认', NOT_REQUIRED: '无需检查' };
const video = computed(() => props.task.candidates.find(c => c.kind === 'VIDEO' && c.shotNo === selected.value?.shotNo && c.url && ['AVAILABLE', 'SAVED'].includes(c.status)));
const needsDecision = (row: VideoQualityReview) => !accepted.value.includes(row.stepId) && ['REWORK', 'NEEDS_REVIEW'].includes(row.state);
const attentionRows = computed(() => rows.value.filter(needsDecision));
const filteredRows = computed(() => showAll.value ? rows.value : attentionRows.value);
const displayedRows = computed(() => filteredRows.value.slice(page.value * pageSize, (page.value + 1) * pageSize));
const pageCount = computed(() => Math.max(1, Math.ceil(filteredRows.value.length / pageSize)));
let active = true, scope = 0;
watch(() => props.task.id, () => { scope++; selected.value = null; accepted.value = []; error.value = ''; showAll.value = false; page.value = 0; });
watch(pageCount, count => { page.value = Math.min(page.value, count - 1); });
onBeforeUnmount(() => { active = false; scope++; });
function open(row: VideoQualityReview): void { if (!busy.value) { selected.value = row; error.value = ''; } }
function close(): void { if (!busy.value) selected.value = null; }
async function accept(): Promise<void> {
  const row = selected.value;
  if (!row || busy.value || !needsDecision(row) || props.task.status !== 'PARTIAL') return;
  const token = getToken(), version = scope, taskId = props.task.id;
  busy.value = true; error.value = '';
  try {
    await workbenchApi.acceptVideoReview(taskId, row.stepId);
    if (!active || version !== scope || token !== getToken()) return;
    accepted.value.push(row.stepId); selected.value = null; emit('accepted');
  } catch (cause) { if (active && version === scope && token === getToken()) error.value = errorMessage(cause); }
  finally { busy.value = false; }
}
</script>
<template>
  <section v-if="rows.length" class="reviews" aria-label="逐镜内容验收">
    <details :open="rows.some(needsDecision)"><summary>逐镜内容验收 <span class="summary-count">{{ attentionRows.length }} 镜需处理 · 共 {{ rows.length }} 镜</span></summary>
      <div class="review-controls"><span class="muted">{{ showAll ? '全部镜头' : '需处理的镜头' }}</span><button type="button" class="link-btn" @click="showAll = !showAll; page = 0">{{ showAll ? '只看需处理' : '查看全部镜头' }}</button></div>
      <p v-if="!displayedRows.length" class="muted empty">暂无需要处理的镜头</p>
      <div v-for="row in displayedRows" :key="row.stepId" class="review-row">
        <span>镜头 {{ row.shotNo }}</span><span class="tag" :class="needsDecision(row) ? 'warn' : 'gray'">{{ stateLabels[accepted.includes(row.stepId) ? 'ACCEPTED' : row.state] ?? row.state }}</span>
        <span class="muted">{{ row.report?.summary }}</span><button v-if="row.report" type="button" class="link-btn" :aria-label="`查看镜头 ${row.shotNo} 验收意见`" @click="open(row)">查看意见与片段</button>
      </div>
      <div v-if="pageCount > 1" class="pagination"><button type="button" class="btn" :disabled="page === 0" @click="page--">上一页</button><span>第 {{ page + 1 }} / {{ pageCount }} 页</span><button type="button" class="btn" :disabled="page + 1 >= pageCount" @click="page++">下一页</button></div>
    </details>
    <ModalDialog :open="!!selected" :title="`镜头 ${selected?.shotNo ?? ''} · 内容验收`" :width="740" @close="close">
      <template v-if="selected">
        <p>{{ selected.report?.summary }}</p>
        <video v-if="video?.url" :src="video.url" controls preload="metadata" :aria-label="`试听镜头 ${selected.shotNo}`" />
        <p v-else class="muted">片段预览已不可用，可返回原任务查找已保存结果。</p>
        <ul class="checks"><li v-for="check in selected.report?.checks ?? []" :key="check.name"><strong>{{ checkLabels[check.name] ?? check.name }} · {{ resultLabels[check.result] ?? check.result }}</strong><p>{{ check.detail }}</p></li></ul>
        <p v-if="needsDecision(selected)" class="muted">可返回方案修改。若试听查看后决定使用当前片段，可明确接受；此操作保留验收意见，不会扣费或自动生成，后续仍需确认剩余报价。</p>
        <p v-if="error" class="error" role="alert">{{ error }}</p>
      </template>
      <template #footer><button type="button" class="btn" :disabled="busy" @click="close">返回查看</button><button v-if="selected && needsDecision(selected) && task.status === 'PARTIAL'" type="button" class="btn primary" :disabled="busy || !video" @click="accept">{{ busy ? '保存决定中…' : '接受当前片段' }}</button></template>
    </ModalDialog>
  </section>
</template>
<style scoped>
.reviews { font-size: 13px; border: 1px solid var(--border); border-radius: 10px; padding: 12px 14px; }summary { cursor: pointer; font-weight: 600; }
.review-row { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; padding-top: 10px; }.review-row .muted { flex: 1; min-width: 140px; }.link-btn { font-size: 12px; }
.summary-count { margin-left: 8px; color: var(--text-2); font-weight: 400; }.review-controls, .pagination { display: flex; align-items: center; gap: 12px; margin-top: 12px; }.pagination { justify-content: flex-end; }.empty { margin: 12px 0 0; }
video { display: block; width: 100%; max-height: 320px; background: var(--surface-muted); border-radius: 10px; }.checks { list-style: none; padding: 0; margin: 16px 0; }.checks li { border-top: 1px solid var(--border); padding: 10px 0; }.checks p { margin: 6px 0 0; white-space: pre-wrap; overflow-wrap: anywhere; line-height: 1.7; color: var(--text-2); }.error { color: var(--danger); }
</style>
