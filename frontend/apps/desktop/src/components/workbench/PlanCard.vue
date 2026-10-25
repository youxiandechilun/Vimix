<script setup lang="ts">
import VIcon from "@/components/common/VIcon.vue";
import type { PlanSummary } from "@/types/content";
import { duration } from "@/utils/format";

/** 方案附件卡：查看／编辑由用户主动打开；已确认版本显示“已确认”，防止重复启动。 */
defineProps<{ plan: PlanSummary; latest: boolean }>();
const emit = defineEmits<{ open: []; confirm: [] }>();
</script>

<template>
  <div class="plan card">
    <VIcon name="file" :size="26" />
    <div class="grow">
      <div class="title">{{ plan.outputKind === 'POSTER' ? '海报设计' : plan.outputKind === 'PRODUCT_IMAGE' ? '商品宣传图设计' : `文案与分镜 · ${plan.shotCount} 个镜头` }} <span class="muted v">v{{ plan.versionNo }}</span>
        <span v-if="plan.isDev" class="tag dev">开发模拟</span></div>
      <div class="muted sub">{{ plan.outputKind === 'POSTER' || plan.outputKind === 'PRODUCT_IMAGE' ? plan.title : `包含文案、分镜和拍摄建议 · 总时长 ${duration(plan.totalDurationMs)}` }}</div>
    </div>
    <div class="plan-actions">
      <button type="button" class="link-btn" @click="emit('open')">查看方案 <VIcon name="arrow-right" :size="16" /></button>
      <span v-if="plan.status === 'CONFIRMED'" class="confirmed"><VIcon name="check-circle" :size="18" />已确认</span>
      <span v-else-if="plan.status === 'SUPERSEDED' || !latest" class="tag gray">已有新版本</span>
      <button v-else type="button" class="btn primary lg" @click="emit('confirm')"><VIcon name="play-fill" :size="16" />确认并生成</button>
    </div>
  </div>
</template>

<style scoped>
.plan { display: flex; align-items: center; gap: 16px; padding: 16px 20px; border-radius: 12px; box-shadow: none; max-width: 730px; }
.title { font-weight: 700; font-size: 16px; display: flex; align-items: center; gap: 8px; }
.v { font-weight: 500; font-size: 13px; }
.sub { font-size: 14px; margin-top: 4px; }
.plan-actions { display: flex; align-items: center; gap: 16px; flex: none; }
.confirmed { display: inline-flex; align-items: center; gap: 6px; height: 44px; padding: 0 16px; border-radius: 10px; background: var(--primary-soft); color: var(--primary-text); font-weight: 600; }
@container conversation (max-width: 640px) {
  .plan { display: grid; grid-template-columns: 26px minmax(0, 1fr); gap: 12px; padding: 12px; }
  .title { flex-wrap: wrap; gap: 4px 8px; font-size: 15px; line-height: 1.6; }
  .sub { font-size: 13px; line-height: 1.6; }
  .plan-actions { grid-column: 1 / -1; flex-wrap: wrap; justify-content: space-between; gap: 12px; }
  .plan-actions .btn { padding-inline: 12px; }
}
</style>
