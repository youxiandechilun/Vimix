<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from "vue";
import VIcon from "@/components/common/VIcon.vue";
import PlanTimeline from "./PlanTimeline.vue";
import { workbenchApi } from "@/api/modules";
import { getToken } from "@/api/http";
import type { PlanDetail, PlanSummary, TaskView } from "@/types/content";
import { duration } from "@/utils/format";
import { videoAspectLabel } from "@/utils/plan-timeline";

/** 方案附件卡：查看／编辑由用户主动打开；已确认版本显示“已确认”，防止重复启动。 */
const props = defineProps<{ plan: PlanSummary; latest: boolean; generationTask?: TaskView | null }>();
const emit = defineEmits<{ open: []; confirm: []; viewTask: [taskId: number] }>();
const imageDesign = computed(() => ["IMAGE", "POSTER", "PRODUCT_IMAGE"].includes(props.plan.outputKind ?? ""));
const detail = ref<PlanDetail | null>(null);
const loading = ref(false);
const failed = ref(false);
let controller: AbortController | null = null;
watch(() => [props.plan.id, props.latest, props.plan.outputKind], async () => {
  controller?.abort(); detail.value = null; failed.value = false; loading.value = false;
  if (!props.latest || imageDesign.value) return;
  const request = new AbortController(); controller = request;
  const token = getToken(); loading.value = true;
  try {
    const value = await workbenchApi.plan(props.plan.id, request.signal);
    if (!request.signal.aborted && token === getToken()) detail.value = value;
  } catch { if (!request.signal.aborted && token === getToken()) failed.value = true; }
  finally { if (controller === request) loading.value = false; }
}, { immediate: true });
onBeforeUnmount(() => controller?.abort());
</script>

<template>
  <div class="plan card">
    <div class="plan-heading">
    <VIcon name="file" :size="26" />
    <div class="grow">
      <div class="title">{{ plan.outputKind === 'IMAGE' ? `图片方案 · ${plan.shotCount} 张` : plan.outputKind === 'POSTER' ? '海报设计' : plan.outputKind === 'PRODUCT_IMAGE' ? '商品宣传图设计' : `文案与分镜 · ${plan.shotCount} 个镜头` }} <span class="muted v">v{{ plan.versionNo }}</span>
        <span v-if="plan.isDev" class="tag dev">开发模拟</span></div>
      <div class="muted sub">{{ imageDesign ? plan.title : `${videoAspectLabel(plan.aspectRatio)} · 总时长 ${duration(plan.totalDurationMs)} · ${plan.title}` }}</div>
    </div>
    </div>
    <PlanTimeline v-if="detail" :shots="detail.shots" />
    <p v-else-if="loading" class="muted preview-note" role="status">正在读取分段方案…</p>
    <p v-else-if="failed" class="muted preview-note">分镜预览暂不可用，可打开完整方案查看。</p>
    <p v-if="!imageDesign && plan.status === 'DRAFT' && latest" class="muted preview-note">先核对各段画面、口播和画幅，也可以继续对话修改。确认费用后才开始生成。</p>
    <div class="plan-actions">
      <button type="button" class="btn" @click="emit('open')">{{ imageDesign ? '查看方案' : plan.status === 'CONFIRMED' ? '查看原方案' : '查看并编辑方案' }} <VIcon name="arrow-right" :size="16" /></button>
      <button v-if="!imageDesign && generationTask" type="button" class="btn soft" @click="emit('viewTask', generationTask.continuationTaskId ?? generationTask.id)">查看原任务与结果</button>
      <span v-else-if="plan.status === 'CONFIRMED'" class="confirmed"><VIcon name="check-circle" :size="18" />已确认</span>
      <span v-else-if="plan.status === 'SUPERSEDED' || !latest" class="tag gray">已有新版本</span>
      <button v-else type="button" class="btn primary lg" @click="emit('confirm')"><VIcon name="play-fill" :size="16" />{{ ['IMAGE', 'POSTER', 'PRODUCT_IMAGE'].includes(plan.outputKind ?? '') ? '确认并生成图片' : '生成完整视频' }}</button>
    </div>
  </div>
</template>

<style scoped>
.plan { display: flex; flex-direction: column; gap: 12px; padding: 16px 20px; border-radius: 12px; box-shadow: none; max-width: 730px; width: 100%; }
.plan-heading { display: flex; align-items: center; gap: 14px; min-width: 0; }.plan-heading > svg { flex: none; }.plan-heading .grow { min-width: 0; }
.title { font-weight: 700; font-size: 16px; display: flex; align-items: center; gap: 8px; }
.v { font-weight: 500; font-size: 13px; }
.sub { font-size: 14px; margin-top: 4px; }
.plan-actions { display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap; }
.preview-note { font-size: 12px; line-height: 1.6; margin: 0; }
.confirmed { display: inline-flex; align-items: center; gap: 6px; height: 44px; padding: 0 16px; border-radius: 10px; background: var(--primary-soft); color: var(--primary-text); font-weight: 600; }
@container conversation (max-width: 640px) {
  .plan { padding: 12px; }
  .title { flex-wrap: wrap; gap: 4px 8px; font-size: 15px; line-height: 1.6; }
  .sub { font-size: 13px; line-height: 1.6; }
  .plan-actions { grid-column: 1 / -1; flex-wrap: wrap; justify-content: space-between; gap: 12px; }
  .plan-actions .btn { padding-inline: 12px; }
}
</style>
